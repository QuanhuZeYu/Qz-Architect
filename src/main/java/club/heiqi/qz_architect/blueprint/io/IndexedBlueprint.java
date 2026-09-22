package club.heiqi.qz_architect.blueprint.io;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.placement.PagedRecordStore;

/**
 * BUILD 的只读定义租约。先线性校验全部输入，再按分页索引随机取值，不从头回扫。
 *
 * <p>只保存定义偏移，不保存世界 before-image/WAL，不提供重启恢复。内联 QZBP 仍驻内存，
 * PagedRecordStore 的页目录也随页数增长；有界的是索引驻留页和解码 cell 缓存，不能宣称整体恒定。
 * 每次 advance 至多解析一个 cell；单 cell、页溢出和回读不可抢占，调用方须在共享 deadline 内调度。</p>
 *
 * <p>主线程串行使用。retain 为独立消费者提供独立可关闭租约，最后一份关闭才删除自有临时文件。
 * 校验/回读失败使共享来源永久失败并立即释放索引，不能把坏档当作空 cell。</p>
 */
public final class IndexedBlueprint implements CellSource, AutoCloseable {

    private final Definition definition;
    private boolean closed;

    public IndexedBlueprint(byte[] qzbp, BlueprintDecodePolicy policy) throws IOException {
        definition = new Definition(qzbp, policy);
    }

    private IndexedBlueprint(Definition definition) {
        this.definition = definition;
        definition.leases++;
    }

    public IndexedBlueprint retain() {
        requireOpen();
        return new IndexedBlueprint(definition);
    }

    @Override
    public BlueprintHeader getHeader() {
        return definition.header;
    }

    @Override
    public long getCellCount() {
        return getHeader().getCellCount();
    }

    public boolean isReady() {
        requireOpen();
        return definition.ready;
    }

    /** 调用方每次开始前检查既有预算；只有最后一个 cell 和 EOF 都通过才发布 ready。 */
    public void advance() throws IOException {
        requireOpen();
        definition.requireHealthy();
        if (definition.ready) return;
        try {
            int offset = definition.bytes.length - definition.input.available();
            definition.reader.readNext();
            int length = definition.bytes.length - definition.input.available() - offset;
            definition.index.add(new int[] { offset, length });
            if (definition.index.size() == getCellCount()) {
                definition.reader.complete();
                definition.ready = true;
                definition.reader = null;
                definition.input = null;
            }
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            definition.fail(failure);
            throw failure;
        }
    }

    @Override
    public CubicCell getCell(long cellIndex) throws IOException {
        requireOpen();
        definition.requireHealthy();
        if (!definition.ready) throw new IllegalStateException("QZBP definition is not validated");
        if (cellIndex < 0 || cellIndex >= getCellCount()) throw new IndexOutOfBoundsException("Cell " + cellIndex);
        try {
            CubicCell cached = definition.cells.get(Long.valueOf(cellIndex));
            if (cached != null) return cached;
            int[] location = definition.index.get(cellIndex);
            CubicCell cell = QzbpBinaryCodec.readIndexedCell(new ByteArrayInputStream(
                definition.bytes, location[0], location[1]), definition.policy, getHeader(), cellIndex);
            // 先淘汰后加入，缓存常驻至多两格；局部解码期间另有当前一格。
            if (definition.cells.size() == 2) {
                definition.cells.remove(definition.cells.keySet().iterator().next());
            }
            definition.cells.put(Long.valueOf(cellIndex), cell);
            return cell;
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            definition.fail(failure);
            throw failure;
        }
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            definition.leases--;
        }
        // 租约计数仅扣一次；最后一份释放失败时，同一租约仍可重试清理。
        if (definition.leases == 0) definition.release();
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("QZBP definition lease is closed");
    }

    private static final class Definition {

        private byte[] bytes;
        private final BlueprintDecodePolicy policy;
        private final BlueprintHeader header;
        private ByteArrayInputStream input;
        private QzbpBinaryCodec.CellReader reader;
        private final PagedRecordStore<int[]> index;
        private final Map<Long, CubicCell> cells = new LinkedHashMap<Long, CubicCell>(3, 0.75F, true);
        private int leases = 1;
        private boolean ready;
        private Throwable failure;

        private Definition(byte[] qzbp, BlueprintDecodePolicy policy) throws IOException {
            // 自有字节快照保证完整性屏障后的随机访问不受调用者修改影响。
            bytes = Objects.requireNonNull(qzbp, "qzbp").clone();
            this.policy = Objects.requireNonNull(policy, "policy");
            input = new ByteArrayInputStream(bytes);
            reader = new QzbpBinaryCodec.CellReader(input, policy);
            header = reader.getHeader();
            index = new PagedRecordStore<int[]>(256, 2, new IndexPages(), new PagedRecordStore.Codec<int[]>() {
                @Override
                public byte[] encode(int[] location) {
                    return ByteBuffer.allocate(8).putInt(location[0]).putInt(location[1]).array();
                }

                @Override
                public int[] decode(byte[] data) throws IOException {
                    if (data.length != 8) throw new IOException("Invalid definition index record");
                    ByteBuffer buffer = ByteBuffer.wrap(data);
                    return new int[] { buffer.getInt(), buffer.getInt() };
                }
            });
        }

        private void requireHealthy() throws IOException {
            if (failure != null) throw new IOException("QZBP definition source failed", failure);
        }

        private void fail(Throwable cause) {
            failure = cause;
            ready = false;
            try {
                release();
            } catch (IOException cleanup) {
                cause.addSuppressed(cleanup);
            }
        }

        private void release() throws IOException {
            cells.clear();
            bytes = null;
            reader = null;
            input = null;
            index.close();
        }
    }

    /** 只在首个索引页溢出时建文件；从不扫描或清扫临时目录中的其他文件。 */
    private static final class IndexPages implements PagedRecordStore.PageSink {

        private TemporaryFileLease lease;
        private RandomAccessFile file;

        @Override
        public long append(long pageIndex, byte[] page) throws IOException {
            if (file == null) {
                if (lease == null) lease = TemporaryFileLease.create(
                    java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")));
                file = new RandomAccessFile(lease.path().toFile(), "rw");
            }
            long offset = file.length();
            file.seek(offset);
            file.writeInt(page.length);
            file.write(page);
            return offset;
        }

        @Override
        public byte[] read(long pageIndex, long offset) throws IOException {
            if (file == null) throw new IOException("Definition index is unavailable");
            file.seek(offset);
            int length = file.readInt();
            // 每页固定256条，每条4字节长度及8字节记录，不接受损坏的分配长度。
            if (length < 256 * 4 || length > 256 * 12) throw new IOException("Invalid definition index page");
            byte[] page = new byte[length];
            file.readFully(page);
            return page;
        }

        @Override
        public void close() throws IOException {
            if (file != null) {
                file.close();
                file = null;
            }
            if (lease != null) {
                lease.close();
                lease = null;
            }
        }
    }
}
