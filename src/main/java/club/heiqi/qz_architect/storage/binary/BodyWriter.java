package club.heiqi.qz_architect.storage.binary;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.storage.ContentWriteSession;

/** 只驻留当前页及固定大小索引缓冲。记录和页目录写入临时索引，结束时流式拼入本体。 */
public final class BodyWriter implements ContentWriteSession {

    public static final int LEGACY_MAGIC = 0x515a5342;
    public static final int MAGIC = 0x515a5343;
    public static final int PAGE_SIZE = 8;
    public static final int HEADER_SIZE = 128;
    public static final int SPATIAL_BUCKETS = SpillSpatialIndex.BUCKETS;
    public static final int SPATIAL_ROW_SIZE = SpillSpatialIndex.ROW_SIZE;
    public static final int ENTITY_BUCKET_SIZE = 16;
    public static final int RECORD_INDEX_SIZE = 12;
    public static final int PAGE_INDEX_SIZE = 36;
    private final Path body, recordsPath, pagesPath;
    private final RandomAccessFile out, records, pages;
    private final SpillEntryLookup entries;
    private final SpillGroupLookup groups;
    private final SpillUuidSet entityUuids;
    private final SpillSpatialIndex attachments, entities;
    private final long sx, sy, sz;
    private final Deflater deflater;
    private final ByteBuffer metadata = ByteBuffer.allocate(PAGE_INDEX_SIZE);
    private final ByteBuffer recordIndexes = ByteBuffer.allocate(RECORD_INDEX_SIZE * 4096);
    private long recordIndexStart, recordCount, pageCount;
    private boolean finished, closed;

    public BodyWriter(Path directory, long sx, long sy, long sz) throws IOException {
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
        body = directory.resolve("body");
        recordsPath = directory.resolve("records.idx");
        pagesPath = directory.resolve("pages.idx");
        RandomAccessFile bodyFile = null, recordFile = null, pageFile = null;
        SpillEntryLookup entryLookup = null;
        SpillGroupLookup groupLookup = null;
        SpillUuidSet uuidSet = null;
        SpillSpatialIndex attachmentIndex = null, entityIndex = null;
        try {
            bodyFile = new RandomAccessFile(body.toFile(), "rw");
            recordFile = new RandomAccessFile(recordsPath.toFile(), "rw");
            pageFile = new RandomAccessFile(pagesPath.toFile(), "rw");
            bodyFile.setLength(0);
            recordFile.setLength(0);
            pageFile.setLength(0);
            bodyFile.seek(HEADER_SIZE);
            entryLookup = new SpillEntryLookup(directory);
            groupLookup = new SpillGroupLookup(directory);
            uuidSet = new SpillUuidSet(directory);
            attachmentIndex = new SpillSpatialIndex(directory, "attachment");
            entityIndex = new SpillSpatialIndex(directory, "entity");
        } catch (IOException | RuntimeException failure) {
            // 构造失败时先关闭已创建的文件，再删除临时资料，满足 Windows 文件释放顺序。
            for (RandomAccessFile file : new RandomAccessFile[] { bodyFile, recordFile, pageFile }) {
                if (file != null) try {
                    file.close();
                } catch (IOException close) {
                    failure.addSuppressed(close);
                }
            }
            if (entryLookup != null) try {
                entryLookup.close();
            } catch (IOException close) {
                failure.addSuppressed(close);
            }
            for (java.io.Closeable resource : new java.io.Closeable[] { groupLookup, uuidSet, attachmentIndex,
                entityIndex }) if (resource != null) try {
                    resource.close();
                } catch (IOException close) {
                    failure.addSuppressed(close);
                }
            throw failure;
        }
        out = bodyFile;
        records = recordFile;
        pages = pageFile;
        entries = entryLookup;
        groups = groupLookup;
        entityUuids = uuidSet;
        attachments = attachmentIndex;
        entities = entityIndex;
        deflater = new Deflater();
    }

    private void writable() {
        if (finished || closed) throw new IllegalStateException("写入会话已经结束");
    }

    @Override
    public RecordRef findEntry(String identity, club.heiqi.qz_architect.core.content.SemanticValue properties)
        throws IOException {
        writable();
        return entries.find(identity, properties);
    }

    @Override
    public void append(ContentRecord record) throws IOException {
        writable();
        if (record.ref.id > recordCount) throw new IllegalArgumentException("记录编号必须按分配顺序追加或回填已预留组合");
        if (record.ref.id < recordCount) {
            flushRecordIndexes();
            records.seek(record.ref.id * RECORD_INDEX_SIZE);
            records.readFully(metadata.array(), 0, RECORD_INDEX_SIZE);
            if (!record.ref.partition.equals(ContentRecord.COMPOSITE) || metadata.getLong(0) != 0)
                throw new IllegalArgumentException("记录只能回填尚未完成的组合槽");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(bytes);
        writeRef(data, record.ref);
        ValueCodec.writeText(data, record.contract);
        ValueCodec.write(data, record.value);
        long offset = out.getFilePointer();
        int length = frame(bytes.toByteArray());
        writeRecordIndex(record.ref.id, offset, length);
        if (record.ref.id == recordCount) recordCount = Math.incrementExact(recordCount);
        if (record.ref.partition.equals(ContentRecord.ENTRY)) entries.append(record);
    }

    @Override
    public RecordRef findComposite(String contract, String key) throws IOException {
        writable();
        return groups.find(contract, key);
    }

    @Override
    public void beginComposite(String contract, String key, RecordRef ref, int maxParts) throws IOException {
        writable();
        if (!ref.partition.equals(ContentRecord.COMPOSITE) || ref.id != recordCount
            || groups.find(contract, key) != null) throw new IllegalArgumentException("组合预留编号或key重复");
        groups.begin(contract, key, ref, maxParts);
        writeRecordIndex(recordCount, 0, 0);
        recordCount = Math.incrementExact(recordCount);
    }

    @Override
    public void appendCompositePart(RecordRef ref, club.heiqi.qz_architect.core.content.SemanticValue part)
        throws IOException {
        writable();
        groups.part(ref, part);
    }

    @Override
    public void appendAttachment(long x, long y, long z, ContentRecord record) throws IOException {
        writable();
        if (x < 0 || y < 0
            || z < 0
            || x >= sx
            || y >= sy
            || z >= sz
            || !record.ref.partition.equals(ContentRecord.ANNEX)) throw new IllegalArgumentException("附加记录归属越界或分区错误");
        append(record);
        attachments.add(x, y, z, record.ref.id);
    }

    @Override
    public boolean acceptEntity(java.util.UUID source) throws IOException {
        writable();
        return entityUuids.add(source);
    }

    @Override
    public void appendEntity(double x, double y, double z, ContentRecord record) throws IOException {
        writable();
        if (!Double.isFinite(x) || !Double.isFinite(y)
            || !Double.isFinite(z)
            || x < 0
            || y < 0
            || z < 0
            || x >= sx
            || y >= sy
            || z >= sz
            || !record.ref.partition.equals(ContentRecord.ENTITY)) throw new IllegalArgumentException("实体位置越界或分区错误");
        append(record);
        entities.add(
            (long) Math.floor(x / ENTITY_BUCKET_SIZE),
            (long) Math.floor(y / ENTITY_BUCKET_SIZE),
            (long) Math.floor(z / ENTITY_BUCKET_SIZE),
            record.ref.id);
    }

    public static void writeRef(java.io.DataOutput out, RecordRef ref) throws IOException {
        ValueCodec.writeText(out, ref.partition);
        out.writeLong(ref.id);
    }

    @Override
    public void appendPage(long x, long y, long z, RecordRef[] cells) throws IOException {
        writable();
        int expected = cellCount(x, y, z, sx, sy, sz);
        if (cells.length != expected) throw new IllegalArgumentException("空间页格位数错误");
        Map<RecordRef, Integer> palette = new LinkedHashMap<>();
        for (RecordRef ref : cells) if (!palette.containsKey(ref)) palette.put(ref, palette.size());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(bytes);
        data.writeInt(palette.size());
        for (RecordRef ref : palette.keySet()) writeRef(data, ref);
        // 固定顺序为 x、y、z，z 最快；单一页省略逐格编号。
        if (palette.size() != 1) for (RecordRef ref : cells) data.writeShort(palette.get(ref));
        long offset = out.getFilePointer();
        int length = frame(bytes.toByteArray());
        metadata.clear();
        metadata.putLong(x)
            .putLong(y)
            .putLong(z)
            .putLong(offset)
            .putInt(length);
        // 采集单元与存储页各自组织；目录按坐标落槽，读取仍沿既有 x/y/z 顺序定位。
        long ny = (sy - 1) / PAGE_SIZE + 1, nz = (sz - 1) / PAGE_SIZE + 1;
        long ordinal = Math.addExact(Math.multiplyExact(Math.addExact(Math.multiplyExact(x, ny), y), nz), z);
        pages.seek(Math.multiplyExact(ordinal, PAGE_INDEX_SIZE));
        pages.write(metadata.array(), 0, PAGE_INDEX_SIZE);
        pageCount = Math.incrementExact(pageCount);
    }

    public static int cellCount(long x, long y, long z, long sx, long sy, long sz) {
        if (x < 0 || y < 0 || z < 0 || x > (sx - 1) / PAGE_SIZE || y > (sy - 1) / PAGE_SIZE || z > (sz - 1) / PAGE_SIZE)
            throw new IllegalArgumentException("空间页越界");
        return (int) (Math.min(PAGE_SIZE, sx - x * PAGE_SIZE) * Math.min(PAGE_SIZE, sy - y * PAGE_SIZE)
            * Math.min(PAGE_SIZE, sz - z * PAGE_SIZE));
    }

    // RandomAccessFile 的数值写入会拆成逐字节系统调用；热路径先打包，再整段写入。
    private void writeRecordIndex(long id, long offset, int length) throws IOException {
        if (id == recordCount) {
            if (recordIndexes.remaining() < RECORD_INDEX_SIZE) flushRecordIndexes();
            if (recordIndexes.position() == 0) recordIndexStart = id;
            recordIndexes.putLong(offset)
                .putInt(length);
        } else {
            // 组合槽回填前先排空顺序缓冲，确保随机写与顺序目录一致。
            records.seek(id * RECORD_INDEX_SIZE);
            metadata.clear();
            metadata.putLong(offset)
                .putInt(length);
            records.write(metadata.array(), 0, RECORD_INDEX_SIZE);
        }
    }

    private void flushRecordIndexes() throws IOException {
        if (recordIndexes.position() == 0) return;
        records.seek(recordIndexStart * RECORD_INDEX_SIZE);
        records.write(recordIndexes.array(), 0, recordIndexes.position());
        recordIndexes.clear();
    }

    private long validatedRecords;

    private boolean validateRecordIndexes(long deadline, java.util.function.BooleanSupplier active) throws IOException {
        ByteBuffer indexes = recordIndexes.duplicate();
        boolean attempted = false;
        while (validatedRecords < recordCount) {
            if (!active.getAsBoolean() || Thread.currentThread()
                .isInterrupted() || (attempted && System.nanoTime() >= deadline)) return false;
            attempted = true;
            int count = (int) Math.min(recordCount - validatedRecords, recordIndexes.capacity() / RECORD_INDEX_SIZE);
            records.seek(validatedRecords * RECORD_INDEX_SIZE);
            records.readFully(recordIndexes.array(), 0, count * RECORD_INDEX_SIZE);
            indexes.clear();
            indexes.limit(count * RECORD_INDEX_SIZE);
            for (int i = 0; i < count; i++) {
                long offset = indexes.getLong();
                int length = indexes.getInt();
                if (offset == 0 || length <= 0) throw new IOException("记录预留槽尚未完成：" + (validatedRecords + i));
            }
            validatedRecords += count;
        }
        recordIndexes.clear();
        return true;
    }

    private int frame(byte[] raw) throws IOException {
        if (raw.length > ValueCodec.MAX_BYTES) throw new IOException("记录超过单片段限额");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        // 每个片段仍是独立 zlib 流；压缩器由写会话拥有，reset 后复用，close 时释放原生资源。
        deflater.reset();
        try (DeflaterOutputStream compressed = new DeflaterOutputStream(buffer, deflater)) {
            compressed.write(raw);
        }
        byte[] packed = buffer.toByteArray();
        boolean useCompressed = packed.length < raw.length;
        byte[] data = useCompressed ? packed : raw;
        BodyFrameHeader header = new BodyFrameHeader(raw.length, data.length, useCompressed ? 1 : 0);
        metadata.clear();
        metadata.putInt(header.rawLength)
            .putInt(header.storedLength)
            .put((byte) header.encoding);
        out.write(metadata.array(), 0, BodyFrameHeader.BYTES);
        out.write(data);
        return header.frameLength();
    }

    private int finishPhase;
    private long finishRevision, copiedBytes;

    @Override
    public long finishRevision() {
        return finishRevision + validatedRecords + groups.finishedGroups();
    }

    @Override
    public String finishProgress() {
        return "组合=" + groups.finishedGroups()
            + "，目录="
            + validatedRecords
            + "/"
            + recordCount
            + "，复制bytes="
            + copiedBytes
            + "，步骤="
            + finishPhase;
    }

    private InputStream copying;
    private final byte[] copyBuffer = new byte[64 * 1024];
    private final long[] directoryOffsets = new long[6];

    /** 组合、目录校验、索引复制各自保留游标；最终头回填与 sync 是单次提交边界。 */
    @Override
    public Path finish(long deadline, java.util.function.BooleanSupplier active) throws IOException {
        if (finished) return body;
        writable();
        boolean attempted = false;
        while (active.getAsBoolean() && !Thread.currentThread()
            .isInterrupted() && (!attempted || System.nanoTime() < deadline)) {
            attempted = true;
            if (finishPhase == 0) {
                if (!groups.finish(this::append, deadline, active)) return null;
                flushRecordIndexes();
                finishPhase = 1;
            } else if (finishPhase == 1) {
                if (!validateRecordIndexes(deadline, active)) return null;
                records.close();
                pages.close();
                attachments.close();
                entities.close();
                finishPhase = 2;
            } else if (finishPhase < 8) {
                int slot = finishPhase - 2;
                if (copying == null) {
                    directoryOffsets[slot] = out.getFilePointer();
                    Path[] paths = { recordsPath, pagesPath, attachments.headsPath, attachments.rowsPath,
                        entities.headsPath, entities.rowsPath };
                    copying = Files.newInputStream(paths[slot]);
                }
                int count = copying.read(copyBuffer);
                if (count < 0) {
                    copying.close();
                    copying = null;
                    finishPhase++;
                } else {
                    out.write(copyBuffer, 0, count);
                    copiedBytes += count;
                    finishRevision++;
                }
            } else {
                out.seek(0);
                out.writeInt(MAGIC);
                out.writeInt(PAGE_SIZE);
                out.writeLong(sx);
                out.writeLong(sy);
                out.writeLong(sz);
                out.writeLong(recordCount);
                out.writeLong(directoryOffsets[0]);
                out.writeLong(pageCount);
                out.writeLong(directoryOffsets[1]);
                out.writeLong(attachments.count);
                out.writeLong(directoryOffsets[2]);
                out.writeLong(directoryOffsets[3]);
                out.writeLong(entities.count);
                out.writeLong(directoryOffsets[4]);
                out.writeLong(directoryOffsets[5]);
                out.writeLong(ENTITY_BUCKET_SIZE);
                out.writeLong(SPATIAL_BUCKETS);
                out.getFD()
                    .sync();
                finished = true;
                close();
                return body;
            }
        }
        return null;
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        deflater.end();
        IOException failure = null;
        if (finishPhase < 2) try {
            flushRecordIndexes();
        } catch (IOException e) {
            failure = e;
        }
        if (copying != null) try {
            copying.close();
        } catch (IOException e) {
            if (failure == null) failure = e;
            else failure.addSuppressed(e);
        } finally {
            copying = null;
        }
        for (java.io.Closeable resource : new java.io.Closeable[] { out, records, pages, entries, groups, entityUuids,
            attachments, entities }) try {
                resource.close();
            } catch (IOException e) {
                if (failure == null) failure = e;
                else failure.addSuppressed(e);
            }
        if (failure != null) throw failure;
    }
}
