package club.heiqi.qz_architect.blueprint.io;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.io.BufferedInputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
 * <p><b>三个所有者分离（§6.7）</b>：{@link IndexBuilder} 顺序建索引（完成即释放流与解析器）、
 * {@link PositionalCells} 只读定位读取（冻结字节＋索引查询，共享 seek 句柄串行化）、
 * {@link CellCache} 缓存（唯一可变读路径，LRU-2）。构建期由单一构建者驱动 {@link #advance()}；
 * ready 之后 {@link #getCell(long)} 线程安全，可由 IO 域／worker 并发读取——这是异步预取的
 * 挂载前提，「不许把旧主线程对象直接交给线程池」到此具备分离依据。</p>
 *
 * <p>只保存定义偏移，不保存世界 before-image/WAL，不提供重启恢复。内联 QZBP 仍驻内存，
 * PagedRecordStore 的页目录也随页数增长；有界的是索引驻留页和解码 cell 缓存，不能宣称整体恒定。
 * 每次 advance 至多解析一个 cell；单 cell、页溢出和回读不可抢占，调用方须在共享 deadline 内调度。</p>
 *
 * <p>retain 为独立消费者提供独立可关闭租约，最后一份关闭才删除自有临时文件。
 * 校验/回读失败使共享来源永久失败并立即释放索引，不能把坏档当作空 cell。</p>
 */
public final class IndexedBlueprint implements CellSource, AutoCloseable {

    private final Definition definition;
    private boolean closed;

    public IndexedBlueprint(byte[] qzbp, BlueprintDecodePolicy policy) throws IOException {
        definition = new Definition(new ArchiveBytes(qzbp), policy);
    }

    /** 文件由调用方保持只读且存活至最后一份租约关闭；本类只关闭句柄，不删除输入文件。
     * prefix 用于捕获分片分开存放的 QZBP header；完整档案传空前缀。 */
    public IndexedBlueprint(Path file, byte[] prefix, BlueprintDecodePolicy policy) throws IOException {
        definition = new Definition(new ArchiveBytes(file, prefix), policy);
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
            definition.builder.acceptNext(getCellCount());
            if (definition.builder.isComplete()) {
                definition.publishReady();
            }
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            definition.fail(failure);
            throw failure;
        }
    }

    /** ready 后线程安全：缓存是唯一可变读路径，索引 seek 句柄在其内串行化；失败仍使共享来源永久失败。 */
    @Override
    public CubicCell getCell(long cellIndex) throws IOException {
        requireOpen();
        definition.requireHealthy();
        if (!definition.ready) throw new IllegalStateException("QZBP definition is not validated");
        if (cellIndex < 0 || cellIndex >= getCellCount()) throw new IndexOutOfBoundsException("Cell " + cellIndex);
        try {
            return definition.cache.load(cellIndex, definition.cells);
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

        private final BlueprintDecodePolicy policy;
        private final BlueprintHeader header;
        private final PagedRecordStore<long[]> index;
        private final IndexBuilder builder;
        private final PositionalCells cells;
        private final CellCache cache = new CellCache();
        private final ArchiveBytes archive;
        private int leases = 1;
        private volatile boolean ready;
        private volatile Throwable failure;

        private Definition(ArchiveBytes archive, BlueprintDecodePolicy policy) throws IOException {
            this.archive = archive;
            this.policy = policy;
            PagedRecordStore<long[]> allocated = null;
            try {
                allocated = new PagedRecordStore<long[]>(256, 2, new IndexPages(), new PagedRecordStore.Codec<long[]>() {
                @Override
                public byte[] encode(long[] location) {
                    return ByteBuffer.allocate(16).putLong(location[0]).putLong(location[1]).array();
                }

                @Override
                public long[] decode(byte[] data) throws IOException {
                    if (data.length != 16) throw new IOException("Invalid definition index record");
                    ByteBuffer buffer = ByteBuffer.wrap(data);
                    return new long[] { buffer.getLong(), buffer.getLong() };
                }
                });
                index = allocated;
                builder = new IndexBuilder(archive, Objects.requireNonNull(policy, "policy"), index);
                header = builder.header();
                cells = new PositionalCells(archive, this.policy, header, index);
            } catch (IOException | RuntimeException | Error failure) {
                try { archive.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                if (allocated != null) {
                    try { allocated.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                }
                throw failure;
            }
        }

        /** 构建完成：发布 ready 并释放流与解析器；冻结读取器与缓存继续服务并发读取。 */
        private void publishReady() {
            builder.releaseStreams();
            ready = true;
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
            cache.clear();
            builder.releaseStreams();
            IOException failure = null;
            try { archive.close(); } catch (IOException cleanup) { failure = cleanup; }
            try { index.close(); } catch (IOException cleanup) {
                if (failure == null) failure = cleanup; else failure.addSuppressed(cleanup);
            }
            if (failure != null) throw failure;
        }
    }

    /** 索引构建所有者：顺序流解析并登记定位记录；完成后流与解析器立即释放，只留冻结索引。 */
    private static final class IndexBuilder {

        private final PagedRecordStore<long[]> index;
        private CountingInput input;
        private QzbpBinaryCodec.CellReader reader;
        private boolean complete;

        private IndexBuilder(ArchiveBytes archive, BlueprintDecodePolicy policy, PagedRecordStore<long[]> index)
            throws IOException {
            this.index = index;
            this.input = new CountingInput(new BufferedInputStream(archive.open(0, archive.length)));
            this.reader = new QzbpBinaryCodec.CellReader(input, policy);
        }

        private BlueprintHeader header() {
            return reader.getHeader();
        }

        /** 解析并登记下一个 cell 的定位记录（一次一个，调用方带预算调度）。 */
        private void acceptNext(long cellCount) throws IOException {
            if (complete) throw new IllegalStateException("Index construction is complete");
            long offset = input.position;
            reader.readNext();
            long length = input.position - offset;
            index.add(new long[] { offset, length });
            if (index.size() == cellCount) {
                reader.complete();
                complete = true;
                releaseStreams();
            }
        }

        private boolean isComplete() {
            return complete;
        }

        private void releaseStreams() {
            reader = null;
            input = null;
        }
    }

    /**
     * 只读定位读取所有者：冻结字节＋索引查询的内存切片解码，读取线程安全。
     * 共享 seek 句柄（索引页文件）在查询时串行化（§6.5「共享 seek 句柄由单一所有者串行操作
     * 或使用独立定位读取」）；解码是纯函数（独立流），不共享可变状态。
     */
    private static final class PositionalCells {

        private final ArchiveBytes archive;
        private final BlueprintDecodePolicy policy;
        private final BlueprintHeader header;
        private final PagedRecordStore<long[]> index;

        private PositionalCells(ArchiveBytes archive, BlueprintDecodePolicy policy, BlueprintHeader header,
            PagedRecordStore<long[]> index) {
            this.archive = archive;
            this.policy = policy;
            this.header = header;
            this.index = index;
        }

        private CubicCell readAt(long cellIndex) throws IOException {
            long[] location;
            synchronized (index) {
                location = index.get(cellIndex);
            }
            try (InputStream input = new BufferedInputStream(archive.open(location[0], location[1]))) {
                return QzbpBinaryCodec.readIndexedCell(input, policy, header, cellIndex);
            }
        }
    }

    /** 缓存所有者：LRU-2 cell 缓存的唯一可变读写点；未命中时委托只读定位读取，先淘汰后加入。 */
    private static final class CellCache {

        private final Map<Long, CubicCell> cells = new LinkedHashMap<Long, CubicCell>(3, 0.75F, true);

        private synchronized CubicCell load(long cellIndex, PositionalCells reader) throws IOException {
            CubicCell cached = cells.get(Long.valueOf(cellIndex));
            if (cached != null) return cached;
            CubicCell cell = reader.readAt(cellIndex);
            // 先淘汰后加入，缓存常驻至多两格；局部解码期间另有当前一格。
            if (cells.size() == 2) {
                cells.remove(cells.keySet().iterator().next());
            }
            cells.put(Long.valueOf(cellIndex), cell);
            return cell;
        }

        private synchronized void clear() {
            cells.clear();
        }
    }

    /** 顺序解码计数不受底层预读影响，文件偏移保留 long 域。 */
    private static final class CountingInput extends FilterInputStream {
        private long position;
        private CountingInput(InputStream input) { super(input); }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) position++;
            return value;
        }
        @Override public int read(byte[] data, int offset, int length) throws IOException {
            int count = in.read(data, offset, length);
            if (count > 0) position += count;
            return count;
        }
        @Override public long skip(long count) throws IOException {
            long skipped = in.skip(count);
            position += skipped;
            return skipped;
        }
    }

    /** 内联输入自有快照；捕获文件由上层独占保持不变，定位流不改变共享文件指针。 */
    private static final class ArchiveBytes implements AutoCloseable {
        private byte[] bytes;
        private final byte[] prefix;
        private FileChannel file;
        private final long length;
        private ArchiveBytes(byte[] bytes) {
            this.bytes = Objects.requireNonNull(bytes, "bytes").clone();
            this.prefix = new byte[0];
            this.length = bytes.length;
        }
        private ArchiveBytes(Path path, byte[] prefix) throws IOException {
            this.prefix = Objects.requireNonNull(prefix, "prefix").clone();
            file = FileChannel.open(path, StandardOpenOption.READ);
            try { length = Math.addExact(file.size(), this.prefix.length); }
            catch (IOException | RuntimeException failure) {
                try { file.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }
        private InputStream open(long offset, long count) throws IOException {
            if (offset < 0 || count < 0 || offset > length || count > length - offset) {
                throw new IOException("Invalid QZBP indexed range");
            }
            if (bytes != null) return new ByteArrayInputStream(bytes, Math.toIntExact(offset), Math.toIntExact(count));
            if (file == null) throw new IOException("QZBP archive is closed");
            final FileChannel channel = file;
            return new InputStream() {
                private long position = offset;
                private long remaining = count;
                @Override public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
                }
                @Override public int read(byte[] target, int start, int size) throws IOException {
                    Objects.requireNonNull(target, "target");
                    if (start < 0 || size < 0 || start > target.length - size) throw new IndexOutOfBoundsException();
                    if (size == 0) return 0;
                    if (remaining == 0) return -1;
                    int requested = (int) Math.min(remaining, size);
                    int read;
                    if (position < prefix.length) {
                        read = (int) Math.min(requested, prefix.length - position);
                        System.arraycopy(prefix, (int) position, target, start, read);
                    } else {
                        read = channel.read(ByteBuffer.wrap(target, start, requested), position - prefix.length);
                        if (read < 0) throw new java.io.EOFException("QZBP archive was truncated");
                        if (read == 0) throw new IOException("QZBP archive read made no progress");
                    }
                    position += read;
                    remaining -= read;
                    return read;
                }
            };
        }
        @Override public void close() throws IOException {
            bytes = null;
            if (file != null) { file.close(); file = null; }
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
            // 每页固定256条，每条4字节长度及16字节记录，不接受损坏的分配长度。
            if (length < 256 * 4 || length > 256 * 20) throw new IOException("Invalid definition index page");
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
