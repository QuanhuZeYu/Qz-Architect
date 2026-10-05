package club.heiqi.qz_architect.storage.binary;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.storage.png.BodyByteSource;

/** 目录驻留磁盘；空间查询二分定位页，解压单片段。一个 reader 由单个读取者使用。 */
public final class BodyReader implements ContentReader {
    private final BodyByteSource source;
    private final long sx, sy, sz, recordCount, recordIndex, pageCount, pageIndex;
    private final Map<Long, ContentRecord> cache = new LinkedHashMap<Long, ContentRecord>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, ContentRecord> entry) { return size() > 256; }
    };
    public BodyReader(BodyByteSource source) throws IOException {
        this.source = source;
        DataInputStream in = input(0, BodyWriter.HEADER_SIZE);
        if (in.readInt() != BodyWriter.MAGIC || in.readInt() != BodyWriter.PAGE_SIZE) throw new IOException("不支持的本体布局");
        sx = in.readLong(); sy = in.readLong(); sz = in.readLong();
        recordCount = in.readLong(); recordIndex = in.readLong(); pageCount = in.readLong(); pageIndex = in.readLong();
        if (sx <= 0 || sy <= 0 || sz <= 0 || recordCount < 0 || pageCount <= 0 || recordIndex < BodyWriter.HEADER_SIZE)
            throw new IOException("非法本体描述");
        try {
            if (Math.addExact(recordIndex, Math.multiplyExact(recordCount, BodyWriter.RECORD_INDEX_SIZE)) != pageIndex
                || Math.addExact(pageIndex, Math.multiplyExact(pageCount, BodyWriter.PAGE_INDEX_SIZE)) != source.length())
                throw new IOException("本体目录长度错误");
        } catch (ArithmeticException e) { throw new IOException("本体目录溢出", e); }
    }
    @Override public long sizeX() { return sx; }
    @Override public long sizeY() { return sy; }
    @Override public long sizeZ() { return sz; }
    public long recordCount() { return recordCount; }
    public long pageCount() { return pageCount; }
    private DataInputStream input(long offset, int length) throws IOException {
        if (offset < 0 || length < 0 || offset > source.length() - length) throw new IOException("本体读取越界");
        byte[] bytes = new byte[length]; source.readFully(offset, bytes, 0, length);
        return new DataInputStream(new ByteArrayInputStream(bytes));
    }
    private DataInputStream frame(long offset, int length) throws IOException {
        if (length < 9 || length > ValueCodec.MAX_BYTES + 9 || offset < BodyWriter.HEADER_SIZE || offset > recordIndex - length)
            throw new IOException("非法片段边界");
        DataInputStream in = input(offset, length);
        int rawLength = in.readInt(), storedLength = in.readInt(), encoding = in.readUnsignedByte();
        if (rawLength < 0 || rawLength > ValueCodec.MAX_BYTES || storedLength != length - 9) throw new IOException("非法片段长度");
        byte[] stored = new byte[storedLength]; in.readFully(stored);
        if (encoding == 0) {
            if (rawLength != storedLength) throw new IOException("原始片段长度错误");
            return new DataInputStream(new ByteArrayInputStream(stored));
        }
        if (encoding != 1) throw new IOException("未知压缩编码");
        byte[] raw = new byte[rawLength]; Inflater inflater = new Inflater();
        try {
            inflater.setInput(stored); int done = 0;
            while (done < raw.length) {
                int n = inflater.inflate(raw, done, raw.length - done);
                if (n == 0) break;
                done += n;
            }
            // 多取一字节才能确认声明长度后没有额外解压内容。
            byte[] extra = new byte[1]; int more = inflater.inflate(extra);
            if (done != rawLength || more != 0 || !inflater.finished() || inflater.getRemaining() != 0)
                throw new IOException("DEFLATE 长度或结尾错误");
        } catch (DataFormatException e) { throw new IOException("损坏的 DEFLATE 片段", e); }
        finally { inflater.end(); }
        return new DataInputStream(new ByteArrayInputStream(raw));
    }
    private static RecordRef readRef(DataInputStream in) throws IOException {
        try { return new RecordRef(ValueCodec.readText(in), in.readLong()); }
        catch (IllegalArgumentException e) { throw new IOException("非法记录引用", e); }
    }
    private ContentRecord record(long id) throws IOException {
        if (id < 0 || id >= recordCount) throw new IOException("悬空记录引用：" + id);
        ContentRecord found = cache.get(id); if (found != null) return found;
        DataInputStream index = input(recordIndex + id * BodyWriter.RECORD_INDEX_SIZE, BodyWriter.RECORD_INDEX_SIZE);
        DataInputStream data = frame(index.readLong(), index.readInt());
        RecordRef ref = readRef(data); String contract = ValueCodec.readText(data);
        try { found = new ContentRecord(ref, contract, ValueCodec.read(data)); }
        catch (IllegalArgumentException e) { throw new IOException("非法内容记录", e); }
        if (ref.id != id || data.available() != 0) throw new IOException("记录索引或正文结尾错误");
        if (found.ref.partition.equals(ContentRecord.ENTRY)) cache.put(id, found);
        return found;
    }
    private Page page(long ordinal) throws IOException {
        DataInputStream index = input(pageIndex + ordinal * BodyWriter.PAGE_INDEX_SIZE, BodyWriter.PAGE_INDEX_SIZE);
        return new Page(index.readLong(), index.readLong(), index.readLong(), index.readLong(), index.readInt());
    }
    private RecordRef[] cells(Page page) throws IOException {
        final int count;
        try { count = BodyWriter.cellCount(page.x, page.y, page.z, sx, sy, sz); }
        catch (IllegalArgumentException e) { throw new IOException("非法页坐标", e); }
        DataInputStream data = frame(page.offset, page.length);
        int paletteSize = data.readInt();
        if (paletteSize <= 0 || paletteSize > count) throw new IOException("非法页内条目表");
        RecordRef[] palette = new RecordRef[paletteSize];
        for (int i = 0; i < paletteSize; i++) {
            palette[i] = readRef(data);
            if (!record(palette[i].id).ref.equals(palette[i])) throw new IOException("引用目标分区不匹配");
        }
        RecordRef[] cells = new RecordRef[count];
        for (int i = 0; i < count; i++) {
            int local = paletteSize == 1 ? 0 : data.readUnsignedShort();
            if (local >= paletteSize) throw new IOException("页内编号越界");
            cells[i] = palette[local];
        }
        if (data.available() != 0) throw new IOException("页正文有多余字节");
        return cells;
    }
    private Page find(long x, long y, long z) throws IOException {
        long low = 0, high = pageCount - 1;
        while (low <= high) {
            long middle = low + (high - low) / 2; Page page = page(middle);
            int compare = Long.compare(page.x, x);
            if (compare == 0) compare = Long.compare(page.y, y);
            if (compare == 0) compare = Long.compare(page.z, z);
            if (compare == 0) return page;
            if (compare < 0) low = middle + 1; else high = middle - 1;
        }
        throw new IOException("空间目录缺页");
    }
    @Override public void readCells(long minX, long minY, long minZ, long maxX, long maxY, long maxZ, CellConsumer receiver) throws IOException {
        if (minX < 0 || minY < 0 || minZ < 0 || maxX >= sx || maxY >= sy || maxZ >= sz || maxX < minX || maxY < minY || maxZ < minZ)
            throw new IllegalArgumentException("查询范围越界");
        for (long px = minX / BodyWriter.PAGE_SIZE; px <= maxX / BodyWriter.PAGE_SIZE; px++)
            for (long py = minY / BodyWriter.PAGE_SIZE; py <= maxY / BodyWriter.PAGE_SIZE; py++)
                for (long pz = minZ / BodyWriter.PAGE_SIZE; pz <= maxZ / BodyWriter.PAGE_SIZE; pz++) {
                    Page page = find(px, py, pz); RecordRef[] cells = cells(page); int index = 0;
                    long bx = px * BodyWriter.PAGE_SIZE, by = py * BodyWriter.PAGE_SIZE, bz = pz * BodyWriter.PAGE_SIZE;
                    for (long x = bx; x < bx + Math.min(BodyWriter.PAGE_SIZE, sx - bx); x++)
                        for (long y = by; y < by + Math.min(BodyWriter.PAGE_SIZE, sy - by); y++)
                            for (long z = bz; z < bz + Math.min(BodyWriter.PAGE_SIZE, sz - bz); z++) {
                                RecordRef ref = cells[index++];
                                if (x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ)
                                    receiver.accept(x, y, z, record(ref.id));
                            }
                }
    }
    /** 入库时完整检查目录、页覆盖与引用；未知契约仅检查共同结构。 */
    public void validate() throws IOException {
        for (long id = 0; id < recordCount; id++) record(id);
        long x = 0, y = 0, z = 0;
        for (long ordinal = 0; ordinal < pageCount; ordinal++) {
            Page page = page(ordinal);
            if (page.x != x || page.y != y || page.z != z) throw new IOException("空间页顺序或覆盖错误");
            cells(page);
            if (z < (sz - 1) / BodyWriter.PAGE_SIZE) z++;
            else { z = 0; if (y < (sy - 1) / BodyWriter.PAGE_SIZE) y++; else { y = 0; x++; } }
        }
        if (x != (sx - 1) / BodyWriter.PAGE_SIZE + 1 || y != 0 || z != 0) throw new IOException("空间目录未覆盖范围");
    }
    @Override public void close() throws IOException { cache.clear(); source.close(); }
    private static final class Page {
        final long x, y, z, offset; final int length;
        Page(long x, long y, long z, long offset, int length) { this.x=x; this.y=y; this.z=z; this.offset=offset; this.length=length; }
    }
}
