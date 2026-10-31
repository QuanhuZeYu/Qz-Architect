package club.heiqi.qz_architect.storage.binary;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Path;

/**
 * 稀疏归属链顺序落盘；内存保留固定桶头，关闭时批量写出。
 * 固定桶筛选候选，分类记录表达位置和归属；写入会话独占索引。
 */
final class SpillSpatialIndex implements Closeable {

    static final int BUCKETS = 4096, ROW_SIZE = 40;
    final Path headsPath, rowsPath;
    private final RandomAccessFile heads, rows;
    private final ByteBuffer headValues = ByteBuffer.allocate(BUCKETS * Long.BYTES);
    private final ByteBuffer rowBuffer = ByteBuffer.allocate(ROW_SIZE * 1024);
    private boolean closed;
    long count;

    SpillSpatialIndex(Path directory, String name) throws IOException {
        headsPath = directory.resolve(name + "-heads.idx");
        rowsPath = directory.resolve(name + "-rows.idx");
        RandomAccessFile h = null, r = null;
        try {
            h = new RandomAccessFile(headsPath.toFile(), "rw");
            r = new RandomAccessFile(rowsPath.toFile(), "rw");
            h.setLength(0);
            h.setLength(BUCKETS * 8L);
            r.setLength(0);
        } catch (IOException | RuntimeException failure) {
            if (h != null) try {
                h.close();
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
            if (r != null) try {
                r.close();
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
            throw failure;
        }
        heads = h;
        rows = r;
    }

    static int bucket(long x, long y, long z) {
        int hash = Long.hashCode(x);
        hash = 31 * hash + Long.hashCode(y);
        hash = 31 * hash + Long.hashCode(z);
        hash ^= hash >>> 16;
        return hash & (BUCKETS - 1);
    }

    void add(long x, long y, long z, long id) throws IOException {
        if (closed) throw new IOException("稀疏索引已经关闭");
        long nextCount = Math.incrementExact(count);
        if (rowBuffer.remaining() < ROW_SIZE) flushRows();
        int bucket = bucket(x, y, z) * Long.BYTES;
        // 保持大端 x/y/z/前链/记录编号，桶头仍是从 1 开始的行号。
        rowBuffer.putLong(x)
            .putLong(y)
            .putLong(z)
            .putLong(headValues.getLong(bucket))
            .putLong(id);
        headValues.putLong(bucket, nextCount);
        count = nextCount;
    }

    private void flushRows() throws IOException {
        if (rowBuffer.position() == 0) return;
        long start = count - rowBuffer.position() / ROW_SIZE;
        rows.seek(Math.multiplyExact(start, ROW_SIZE));
        rows.write(rowBuffer.array(), 0, rowBuffer.position());
        rowBuffer.clear();
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        IOException failure = null;
        // finish 在关闭成功后才复制索引；取消和失败关闭也释放全部文件句柄。
        try {
            flushRows();
            heads.seek(0);
            heads.write(headValues.array());
        } catch (IOException e) {
            failure = e;
        }
        for (RandomAccessFile file : new RandomAccessFile[] { heads, rows }) try {
            file.close();
        } catch (IOException e) {
            if (failure == null) failure = e;
            else failure.addSuppressed(e);
        }
        if (failure != null) throw failure;
    }
}
