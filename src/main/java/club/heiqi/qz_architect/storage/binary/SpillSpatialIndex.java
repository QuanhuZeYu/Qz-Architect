package club.heiqi.qz_architect.storage.binary;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/** 稀疏归属桶头与链都在磁盘，查询比较完整坐标；不随记录数增长 heap。
 * 固定桶仅筛选候选，业务位置和归属仍由分类记录表达。 */
final class SpillSpatialIndex implements Closeable {
    static final int BUCKETS = 4096, ROW_SIZE = 40;
    final Path headsPath, rowsPath;
    private final RandomAccessFile heads, rows;
    long count;
    SpillSpatialIndex(Path directory, String name) throws IOException {
        headsPath = directory.resolve(name + "-heads.idx"); rowsPath = directory.resolve(name + "-rows.idx");
        RandomAccessFile h = null, r = null;
        try {
            h = new RandomAccessFile(headsPath.toFile(), "rw"); r = new RandomAccessFile(rowsPath.toFile(), "rw");
            h.setLength(0); h.setLength(BUCKETS * 8L); r.setLength(0);
        } catch (IOException | RuntimeException failure) {
            if (h != null) try { h.close(); } catch (IOException e) { failure.addSuppressed(e); }
            if (r != null) try { r.close(); } catch (IOException e) { failure.addSuppressed(e); }
            throw failure;
        }
        heads = h; rows = r;
    }
    static int bucket(long x, long y, long z) {
        int hash = Long.hashCode(x); hash = 31 * hash + Long.hashCode(y); hash = 31 * hash + Long.hashCode(z);
        hash ^= hash >>> 16; return hash & (BUCKETS - 1);
    }
    void add(long x, long y, long z, long id) throws IOException {
        long bucket = bucket(x, y, z) * 8L; heads.seek(bucket); long previous = heads.readLong();
        rows.seek(count * ROW_SIZE); rows.writeLong(x); rows.writeLong(y); rows.writeLong(z);
        rows.writeLong(previous); rows.writeLong(id); count = Math.incrementExact(count);
        heads.seek(bucket); heads.writeLong(count);
    }
    @Override public void close() throws IOException { try { heads.close(); } finally { rows.close(); } }
}
