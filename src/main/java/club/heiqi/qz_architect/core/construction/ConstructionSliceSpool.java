package club.heiqi.qz_architect.core.construction;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单后台持有的临时分层清单：正文按追加链组织，磁盘保存每层链头，层头缓存受固定容量约束。
 * 层内按追加链逆序消费；索引采用磁盘稀疏基数树，仅分配实际触达的目录节点。
 * 编码正文的额度由调用方预留；本类另有固定缓冲和两个至多单片段的读写工作区。
 */
public final class ConstructionSliceSpool implements AutoCloseable {

    private final Path dataPath, indexPath;
    private final long slices;
    private final int maxRecord, headLimit;
    private final byte[][] readBuffers = { new byte[65536], new byte[65536] };
    private final long[] readStarts = { -1, -1 };
    private final int[] readLengths = new int[2];
    private int replaceBuffer;
    private final Runnable check;
    private final Map<Long, Long> heads = new LinkedHashMap<>();
    private final byte[] headBytes = new byte[8], header = new byte[12];
    private DataOutputStream output;
    private RandomAccessFile index, input;
    private long position, layer, next, pendingNext;
    private int pendingLength;
    private boolean sealed, forward, selected, live;
    private final byte[] emptyNode = new byte[256 * 8];
    private final Map<Long, byte[]> directoryCache = new LinkedHashMap<Long, byte[]>(256, 0.75f, true) {

        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, byte[]> entry) {
            return size() > 256;
        }
    };

    private byte[] directoryNode(long at) throws IOException {
        byte[] bytes = directoryCache.get(at);
        if (bytes == null) {
            bytes = new byte[emptyNode.length];
            index.seek(at);
            index.readFully(bytes);
            directoryCache.put(at, bytes);
        }
        return bytes;
    }

    public ConstructionSliceSpool(Path dataPath, Path indexPath, long slices, int maxRecord, Runnable check)
        throws IOException {
        this(dataPath, indexPath, slices, maxRecord, 128, check);
    }

    /** 单元格位头按较大额度缓存以合并目录 I/O，其它清单使用默认额度。 */
    public ConstructionSliceSpool(Path dataPath, Path indexPath, long slices, int maxRecord, int headLimit,
        Runnable check) throws IOException {
        if (slices <= 0 || headLimit <= 0 || headLimit > 4096) throw new IOException("分层索引尺寸非法");
        this.headLimit = headLimit;
        this.dataPath = dataPath;
        this.indexPath = indexPath;
        this.slices = slices;
        this.maxRecord = maxRecord;
        this.check = check;
        // 构造失败时关闭已打开句柄，文件删除由作业统一负责。
        try {
            index = new RandomAccessFile(indexPath.toFile(), "rw");
            index.setLength(0);
            index.write(emptyNode);
            output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(dataPath)));
        } catch (IOException | RuntimeException error) {
            try {
                close();
            } catch (IOException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    public void append(long slice, byte[] payload) throws IOException {
        check.run();
        if (sealed || slice < 0 || slice >= slices || payload.length <= 0 || payload.length > maxRecord)
            throw new IOException("分层写入参数非法");
        Long head = heads.get(slice);
        if (head == null) {
            if (heads.size() == headLimit) {
                Map.Entry<Long, Long> eldest = heads.entrySet()
                    .iterator()
                    .next();
                writeHead(eldest.getKey(), eldest.getValue());
                heads.remove(eldest.getKey());
            }
            head = readHead(slice);
        }
        output.writeLong(head);
        output.writeInt(payload.length);
        output.write(payload);
        heads.put(slice, Math.addExact(position, 1));
        position = Math.addExact(position, Math.addExact(12L, payload.length));
    }

    private static long longAt(byte[] bytes, int offset) {
        long value = 0;
        for (int i = 0; i < 8; i++) value = (value << 8) | (bytes[offset + i] & 255L);
        return value;
    }

    private static int intAt(byte[] bytes, int offset) {
        int value = 0;
        for (int i = 0; i < 4; i++) value = (value << 8) | (bytes[offset + i] & 255);
        return value;
    }

    /** 64 位层号至多经过八个固定大小节点，不随声明层总数预写空目录。 */
    private long headPosition(long slice, boolean create) throws IOException {
        long node = 0;
        for (int shift = 56; shift > 0; shift -= 8) {
            check.run();
            int offset = (int) (((slice >>> shift) & 255L) * 8);
            long slot = node + offset;
            byte[] parent = directoryNode(node);
            long child = longAt(parent, offset);
            if (child == 0) {
                if (!create) return -1;
                long at = index.length();
                index.seek(at);
                index.write(emptyNode);
                index.seek(slot);
                index.writeLong(at + 1);
                child = at + 1;
                java.nio.ByteBuffer.wrap(parent)
                    .putLong(offset, child);
                directoryCache.put(at, emptyNode.clone());
            }
            node = child - 1;
        }
        return node + (slice & 255L) * 8;
    }

    private long readHead(long slice) throws IOException {
        long at = headPosition(slice, false);
        if (at < 0) return 0;
        long node = at - at % emptyNode.length;
        return longAt(directoryNode(node), (int) (at - node));
    }

    private void writeHead(long slice, long head) throws IOException {
        long at = headPosition(slice, true), node = at - at % emptyNode.length;
        java.nio.ByteBuffer.wrap(directoryNode(node))
            .putLong((int) (at - node), head);
        index.seek(at);
        index.writeLong(head);
    }

    public void flush() throws IOException {
        flush(Long.MAX_VALUE);
    }

    public boolean flush(long deadline) throws IOException {
        if (sealed) return true;
        boolean attempted = false;
        while (!heads.isEmpty()) {
            if (attempted && System.nanoTime() >= deadline) return false;
            attempted = true;
            check.run();
            Map.Entry<Long, Long> entry = heads.entrySet()
                .iterator()
                .next();
            writeHead(entry.getKey(), entry.getValue());
            heads.remove(entry.getKey());
        }
        output.flush();
        readStarts[0] = -1;
        readStarts[1] = -1;
        return true;
    }

    /** 已完成的附件桶不可再追加其格位；其它桶仍可继续写入。 */
    public void selectLive(long slice) throws IOException {
        check.run();
        if (sealed || slice < 0 || slice >= slices) throw new IOException("分层选择参数非法");
        flush();
        openInput();
        next = readHead(slice);
        pendingLength = 0;
        selected = true;
        live = true;
    }

    public void seal() throws IOException {
        seal(false);
    }

    /** 已按业务顺序追加的流直接顺序消费。 */
    public void seal(boolean forward) throws IOException {
        if (sealed) return;
        for (Map.Entry<Long, Long> entry : heads.entrySet()) {
            check.run();
            writeHead(entry.getKey(), entry.getValue());
        }
        heads.clear();
        output.close();
        output = null;
        index.close();
        index = null;
        sealed = true;
        this.forward = forward;
        if (forward) {
            layer = slices;
            next = position == 0 ? 0 : 1;
        }
    }

    /** 封口后由同一后台按坐标选取分组，消费范围限定为所选组。 */
    public void select(long slice) throws IOException {
        check.run();
        if (!sealed || forward || slice < 0 || slice >= slices) throw new IOException("分层选择参数非法");
        openInput();
        next = readHead(slice);
        pendingLength = 0;
        selected = true;
    }

    private void openInput() throws IOException {
        if (input == null) {
            input = new RandomAccessFile(dataPath.toFile(), "r");
            if (index == null) index = new RandomAccessFile(indexPath.toFile(), "r");
            if (input.length() != position) throw new IOException("分层正文长度变化");
        }
    }

    /** 预览下一条长度并保留正文游标，调用方取得足够额度后调用 read；-1 表示耗尽。 */
    public int nextLength() throws IOException {
        check.run();
        if (!sealed && !live) throw new IOException("分层清单尚未封口");
        openInput();
        if (pendingLength != 0) return pendingLength;
        while (next == 0) {
            if (selected || layer == slices) return -1;
            check.run();
            next = readHead(layer++);
        }
        if (next < 1 || next - 1 > position - 12) throw new IOException("分层链指针越界");
        readData(next - 1, header);
        pendingNext = longAt(header, 0);
        pendingLength = intAt(header, 8);
        if (pendingNext < 0 || (pendingNext != 0 && pendingNext >= next)
            || pendingLength <= 0
            || pendingLength > maxRecord
            || pendingLength > position - (next - 1) - 12) throw new IOException("分层清单损坏");
        if (forward) {
            long end = Math.addExact(next - 1, 12L + pendingLength);
            pendingNext = end == position ? 0 : end + 1;
        }
        return pendingLength;
    }

    public byte[] read() throws IOException {
        if (nextLength() < 0) throw new IOException("分层清单已耗尽");
        byte[] payload = new byte[pendingLength];
        readData(next - 1 + 12, payload);
        next = pendingNext;
        pendingLength = 0;
        return payload;
    }

    /** 沿既有固定读缓存校验并消费正文，拒绝条目时无需分配整条payload。 */
    public void skip() throws IOException {
        if (nextLength() < 0) throw new IOException("分层清单已耗尽");
        readData(next - 1 + 12, null, pendingLength);
        next = pendingNext;
        pendingLength = 0;
    }

    /** 返回正文前四字节供调用方核对分片位置，其余正文沿固定读缓存消费。 */
    public int skipWithIntPrefix() throws IOException {
        if (nextLength() < Integer.BYTES) throw new IOException("分层正文缺少整数前缀");
        long at = next - 1 + 12;
        readData(at, header, Integer.BYTES);
        int prefix = intAt(header, 0);
        readData(at + Integer.BYTES, null, pendingLength - Integer.BYTES);
        next = pendingNext;
        pendingLength = 0;
        return prefix;
    }

    /** 封口正文不可变；两块固定缓冲消除逐记录头/正文的底层读取。 */
    private void readData(long at, byte[] target) throws IOException {
        readData(at, target, target.length);
    }

    /** target为空时只触达并校验底层数据，保持读取、取消与截断错误边界一致。 */
    private void readData(long at, byte[] target, int requested) throws IOException {
        int copied = 0;
        while (copied < requested) {
            check.run();
            long start = at - at % 65536;
            int slot = -1;
            for (int i = 0; i < 2; i++) if (readStarts[i] == start) {
                slot = i;
                break;
            }
            if (slot < 0) {
                slot = replaceBuffer;
                replaceBuffer = 1 - replaceBuffer;
                int length = (int) Math.min(65536, position - start);
                if (length <= 0) throw new IOException("分层读取越界");
                readStarts[slot] = -1;
                input.seek(start);
                input.readFully(readBuffers[slot], 0, length);
                readStarts[slot] = start;
                readLengths[slot] = length;
            }
            int offset = (int) (at - start), length = Math.min(requested - copied, readLengths[slot] - offset);
            if (length <= 0) throw new IOException("分层读取越界");
            if (target != null) System.arraycopy(readBuffers[slot], offset, target, copied, length);
            at += length;
            copied += length;
        }
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        if (output != null) try {
            output.close();
        } catch (IOException error) {
            failure = error;
        } finally {
            output = null;
        }
        if (index != null) try {
            index.close();
        } catch (IOException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        } finally {
            index = null;
        }
        if (input != null) try {
            input.close();
        } catch (IOException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        } finally {
            input = null;
        }
        heads.clear();
        directoryCache.clear();
        if (failure != null) throw failure;
    }
}
