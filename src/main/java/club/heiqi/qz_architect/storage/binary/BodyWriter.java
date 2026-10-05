package club.heiqi.qz_architect.storage.binary;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.storage.ContentWriteSession;

/** 只驻留当前页。记录和页目录追加到临时索引，结束时流式拼入本体。 */
public final class BodyWriter implements ContentWriteSession {
    public static final int MAGIC = 0x515a5342;
    public static final int PAGE_SIZE = 8;
    public static final int HEADER_SIZE = 64;
    public static final int RECORD_INDEX_SIZE = 12;
    public static final int PAGE_INDEX_SIZE = 36;
    private final Path body, recordsPath, pagesPath;
    private final RandomAccessFile out, records, pages;
    private final long sx, sy, sz;
    private long recordCount, pageCount;
    private boolean finished, closed;
    public BodyWriter(Path directory, long sx, long sy, long sz) throws IOException {
        this.sx = sx; this.sy = sy; this.sz = sz;
        body = directory.resolve("body"); recordsPath = directory.resolve("records.idx"); pagesPath = directory.resolve("pages.idx");
        RandomAccessFile bodyFile = null, recordFile = null, pageFile = null;
        try {
            bodyFile = new RandomAccessFile(body.toFile(), "rw");
            recordFile = new RandomAccessFile(recordsPath.toFile(), "rw");
            pageFile = new RandomAccessFile(pagesPath.toFile(), "rw");
            bodyFile.setLength(0); recordFile.setLength(0); pageFile.setLength(0); bodyFile.seek(HEADER_SIZE);
        } catch (IOException | RuntimeException failure) {
            // Windows 不能删除仍打开的临时文件；构造失败时会话尚未交出，必须在此释放。
            for (RandomAccessFile file : new RandomAccessFile[] { bodyFile, recordFile, pageFile }) {
                if (file != null) try { file.close(); } catch (IOException close) { failure.addSuppressed(close); }
            }
            throw failure;
        }
        out = bodyFile; records = recordFile; pages = pageFile;
    }
    private void writable() { if (finished || closed) throw new IllegalStateException("写入会话已经结束"); }
    @Override public void append(ContentRecord record) throws IOException {
        writable();
        if (record.ref.id != recordCount) throw new IllegalArgumentException("记录编号必须按分配顺序追加");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(bytes);
        writeRef(data, record.ref); ValueCodec.writeText(data, record.contract); ValueCodec.write(data, record.value);
        long offset = out.getFilePointer(); int length = frame(bytes.toByteArray());
        records.writeLong(offset); records.writeInt(length); recordCount = Math.incrementExact(recordCount);
    }
    public static void writeRef(java.io.DataOutput out, RecordRef ref) throws IOException {
        ValueCodec.writeText(out, ref.partition); out.writeLong(ref.id);
    }
    @Override public void appendPage(long x, long y, long z, RecordRef[] cells) throws IOException {
        writable();
        int expected = cellCount(x, y, z, sx, sy, sz);
        if (cells.length != expected) throw new IllegalArgumentException("空间页格位数错误");
        Map<RecordRef, Integer> palette = new LinkedHashMap<>();
        for (RecordRef ref : cells) if (!palette.containsKey(ref)) palette.put(ref, palette.size());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream data = new DataOutputStream(bytes);
        data.writeInt(palette.size());
        for (RecordRef ref : palette.keySet()) writeRef(data, ref);
        // 固定顺序为 x、y、z，z 最快；单一页省略逐格编号。
        if (palette.size() != 1) for (RecordRef ref : cells) data.writeShort(palette.get(ref));
        long offset = out.getFilePointer(); int length = frame(bytes.toByteArray());
        pages.writeLong(x); pages.writeLong(y); pages.writeLong(z); pages.writeLong(offset); pages.writeInt(length);
        pageCount = Math.incrementExact(pageCount);
    }
    public static int cellCount(long x, long y, long z, long sx, long sy, long sz) {
        if (x < 0 || y < 0 || z < 0 || x > (sx - 1) / PAGE_SIZE || y > (sy - 1) / PAGE_SIZE || z > (sz - 1) / PAGE_SIZE)
            throw new IllegalArgumentException("空间页越界");
        return (int) (Math.min(PAGE_SIZE, sx - x * PAGE_SIZE) * Math.min(PAGE_SIZE, sy - y * PAGE_SIZE)
            * Math.min(PAGE_SIZE, sz - z * PAGE_SIZE));
    }
    private int frame(byte[] raw) throws IOException {
        if (raw.length > ValueCodec.MAX_BYTES) throw new IOException("记录超过单片段限额");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(); Deflater deflater = new Deflater();
        try (DeflaterOutputStream compressed = new DeflaterOutputStream(buffer, deflater)) { compressed.write(raw); }
        finally { deflater.end(); }
        byte[] packed = buffer.toByteArray(); boolean useCompressed = packed.length < raw.length;
        byte[] data = useCompressed ? packed : raw;
        out.writeInt(raw.length); out.writeInt(data.length); out.writeByte(useCompressed ? 1 : 0); out.write(data);
        return 9 + data.length;
    }
    private void copy(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] bytes = new byte[64 * 1024]; int n;
            while ((n = in.read(bytes)) != -1) out.write(bytes, 0, n);
        }
    }
    @Override public Path finish() throws IOException {
        writable(); records.close(); pages.close();
        long recordIndex = out.getFilePointer(); copy(recordsPath);
        long pageIndex = out.getFilePointer(); copy(pagesPath);
        out.seek(0); out.writeInt(MAGIC); out.writeInt(PAGE_SIZE);
        out.writeLong(sx); out.writeLong(sy); out.writeLong(sz);
        out.writeLong(recordCount); out.writeLong(recordIndex); out.writeLong(pageCount); out.writeLong(pageIndex);
        out.getFD().sync(); finished = true; close(); return body;
    }
    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        try { out.close(); } finally { try { records.close(); } finally { pages.close(); } }
    }
}
