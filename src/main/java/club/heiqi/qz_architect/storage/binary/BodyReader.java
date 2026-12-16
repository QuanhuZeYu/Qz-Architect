package club.heiqi.qz_architect.storage.binary;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.storage.png.BodyByteSource;

/** 目录驻留磁盘；按坐标定位页，访问时校验并解压单片段。一个 reader 由单个读取者使用。 */
public final class BodyReader implements ContentReader {

    private final BodyByteSource source;
    private final int cacheLimit;
    private final java.util.function.BooleanSupplier active;
    private final int headerSize;
    private final long sx, sy, sz, recordCount, recordIndex, pageCount, pageIndex;
    private final long attachmentCount, attachmentHeads, attachmentRows, entityCount, entityHeads, entityRows,
        entityBucketSize;
    // 正文缓存独立占用固定额度，大条目不缓存；批次归还快照后不会残留任意大的 ENTRY。
    private static final long CACHE_BYTES = 2L * 1024 * 1024;
    private long cachedBytes;
    private final Map<Long, ContentRecord> cache = new LinkedHashMap<Long, ContentRecord>(256, 0.75f, true);
    private final Map<Long, Long> cacheWeights = new java.util.HashMap<>();

    private void cache(long id, ContentRecord record) {
        if (cacheLimit == 0 || !record.ref.partition.equals(ContentRecord.ENTRY)) return;
        long bytes = Math.addExact(128L + 2L * record.contract.length(), record.value.memoryBytes());
        if (bytes > CACHE_BYTES) return;
        while (!cache.isEmpty() && (cache.size() >= cacheLimit || bytes > CACHE_BYTES - cachedBytes)) {
            Long oldest = cache.keySet()
                .iterator()
                .next();
            cache.remove(oldest);
            cachedBytes -= cacheWeights.remove(oldest);
        }
        cache.put(id, record);
        cacheWeights.put(id, bytes);
        cachedBytes += bytes;
    }

    // 相邻预览局部及 halo 复用已校验的页引用；语义正文使用独立缓存。
    private final Map<String, RecordRef[]> decodedPages = new LinkedHashMap<String, RecordRef[]>(32, 0.75f, true) {

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, RecordRef[]> entry) {
            return size() > 32;
        }
    };

    public BodyReader(BodyByteSource source) throws IOException {
        this(source, 256, () -> true);
    }

    /** 全内容后台处理可关闭语义正文缓存，并在每次索引/片段读取前检查用途是否失效。 */
    public BodyReader(BodyByteSource source, int cacheLimit, java.util.function.BooleanSupplier active)
        throws IOException {
        if (cacheLimit < 0 || cacheLimit > 256) throw new IllegalArgumentException("内容缓存数量无效");
        this.source = source;
        this.cacheLimit = cacheLimit;
        this.active = java.util.Objects.requireNonNull(active);
        DataInputStream layout = input(0, 8);
        int magic = layout.readInt();
        if ((magic != BodyWriter.MAGIC && magic != BodyWriter.LEGACY_MAGIC) || layout.readInt() != BodyWriter.PAGE_SIZE)
            throw new IOException("不支持的本体布局");
        headerSize = magic == BodyWriter.LEGACY_MAGIC ? 64 : BodyWriter.HEADER_SIZE;
        DataInputStream in = input(8, headerSize - 8);
        sx = in.readLong();
        sy = in.readLong();
        sz = in.readLong();
        recordCount = in.readLong();
        recordIndex = in.readLong();
        pageCount = in.readLong();
        pageIndex = in.readLong();
        if (headerSize == 64) {
            // 64 字节头的卡片保留原正文与身份，附件和实体索引视为空。
            attachmentCount = 0;
            entityCount = 0;
            entityBucketSize = BodyWriter.ENTITY_BUCKET_SIZE;
            attachmentHeads = source.length();
            attachmentRows = source.length();
            entityHeads = source.length();
            entityRows = source.length();
        } else {
            attachmentCount = in.readLong();
            attachmentHeads = in.readLong();
            attachmentRows = in.readLong();
            entityCount = in.readLong();
            entityHeads = in.readLong();
            entityRows = in.readLong();
            entityBucketSize = in.readLong();
            if (attachmentCount < 0 || entityCount < 0
                || entityBucketSize <= 0
                || in.readLong() != BodyWriter.SPATIAL_BUCKETS) throw new IOException("非法稀疏索引描述");
        }
        if (sx <= 0 || sy <= 0 || sz <= 0 || recordCount < 0 || pageCount <= 0 || recordIndex < headerSize)
            throw new IOException("非法本体描述");
        try {
            long expectedPages = Math.multiplyExact(
                Math.multiplyExact((sx - 1) / BodyWriter.PAGE_SIZE + 1, (sy - 1) / BodyWriter.PAGE_SIZE + 1),
                (sz - 1) / BodyWriter.PAGE_SIZE + 1);
            if (pageCount != expectedPages) throw new IOException("空间目录未覆盖范围");
            if (Math.addExact(recordIndex, Math.multiplyExact(recordCount, BodyWriter.RECORD_INDEX_SIZE)) != pageIndex
                || Math.addExact(pageIndex, Math.multiplyExact(pageCount, BodyWriter.PAGE_INDEX_SIZE))
                    != attachmentHeads
                || (headerSize != 64
                    && (Math.addExact(attachmentHeads, BodyWriter.SPATIAL_BUCKETS * 8L) != attachmentRows
                        || Math
                            .addExact(attachmentRows, Math.multiplyExact(attachmentCount, BodyWriter.SPATIAL_ROW_SIZE))
                            != entityHeads
                        || Math.addExact(entityHeads, BodyWriter.SPATIAL_BUCKETS * 8L) != entityRows
                        || Math.addExact(entityRows, Math.multiplyExact(entityCount, BodyWriter.SPATIAL_ROW_SIZE))
                            != source.length())))
                throw new IOException("本体目录长度错误");
        } catch (ArithmeticException e) {
            throw new IOException("本体目录溢出", e);
        }
    }

    @Override
    public long sizeX() {
        return sx;
    }

    @Override
    public long sizeY() {
        return sy;
    }

    @Override
    public long sizeZ() {
        return sz;
    }

    public long recordCount() {
        return recordCount;
    }

    public long pageCount() {
        return pageCount;
    }

    public long attachmentCount() {
        return attachmentCount;
    }

    public long entityCount() {
        return entityCount;
    }

    /** 按索引行读取单条附件，正文在消费阶段核对实际位置与分区。 */
    public ContentRecord attachment(long ordinal) throws IOException {
        if (ordinal < 0 || ordinal >= attachmentCount) throw new IOException("附件序号越界：" + ordinal);
        return spatialRecord(spatialRow(attachmentRows, attachmentCount, ordinal), ContentRecord.ANNEX);
    }

    /** 按存储行逐条读取实体，供调用方有界推进并独立处理损坏记录。 */
    public RecordRef entityReference(long ordinal) throws IOException {
        if (ordinal < 0 || ordinal >= entityCount) throw new IOException("实体序号越界：" + ordinal);
        return new RecordRef(ContentRecord.ENTITY, spatialRow(entityRows, entityCount, ordinal).id);
    }

    /** 引用准入后核对顺序索引与已解码正文，保留 entity(ordinal) 的来源完整性合同。 */
    public void validateEntityReference(long ordinal, ContentRecord content) throws IOException {
        SpatialRow row = spatialRow(entityRows, entityCount, ordinal);
        if (!ContentRecord.ENTITY.equals(content.ref.partition) || content.ref.id != row.id)
            throw new IOException("实体索引与记录身份不一致");
        validateEntityBucket(row, entityPosition(content.value));
    }

    public ContentRecord entity(long ordinal) throws IOException {
        if (ordinal < 0 || ordinal >= entityCount) throw new IOException("实体序号越界：" + ordinal);
        return spatialRecord(spatialRow(entityRows, entityCount, ordinal), ContentRecord.ENTITY);
    }

    private void checkActive() throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread()
            .isInterrupted()) throw new IOException("内容读取用途已结束");
    }

    private void checkRead(long offset, int length) throws IOException {
        checkActive();
        if (offset < 0 || length < 0 || offset > source.length() - length) throw new IOException("本体读取越界");
    }

    private void readFully(long offset, byte[] bytes, int length) throws IOException {
        checkRead(offset, length);
        source.readFully(offset, bytes, 0, length);
    }

    private DataInputStream input(long offset, int length) throws IOException {
        checkRead(offset, length);
        byte[] bytes = new byte[length];
        source.readFully(offset, bytes, 0, length);
        return new DataInputStream(new ByteArrayInputStream(bytes));
    }

    private BodyFrameHeader frameHeader(long offset, int length) throws IOException {
        if (length < BodyFrameHeader.BYTES || length > ValueCodec.MAX_BYTES + BodyFrameHeader.BYTES
            || offset < headerSize
            || offset > recordIndex - length) throw new IOException("非法片段边界");
        return BodyFrameHeader.read(input(offset, BodyFrameHeader.BYTES), length);
    }

    private DataInputStream frame(long offset, int length) throws IOException {
        BodyFrameHeader header = frameHeader(offset, length);
        byte[] stored = new byte[header.storedLength];
        source.readFully(offset + BodyFrameHeader.BYTES, stored, 0, stored.length);
        if (header.encoding == 0) return new DataInputStream(new ByteArrayInputStream(stored));
        byte[] raw = new byte[header.rawLength];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(stored);
            int done = 0;
            while (done < raw.length) {
                int n = inflater.inflate(raw, done, raw.length - done);
                if (n == 0) break;
                done += n;
            }
            // 额外尝试解压一字节，核对声明长度与流结尾。
            byte[] extra = new byte[1];
            int more = inflater.inflate(extra);
            if (done != header.rawLength || more != 0 || !inflater.finished() || inflater.getRemaining() != 0)
                throw new IOException("DEFLATE 长度或结尾错误");
        } catch (DataFormatException e) {
            throw new IOException("损坏的 DEFLATE 片段", e);
        } finally {
            inflater.end();
        }
        return new DataInputStream(new ByteArrayInputStream(raw));
    }

    private static RecordRef readRef(DataInputStream in) throws IOException {
        try {
            return new RecordRef(ValueCodec.readText(in), in.readLong());
        } catch (IllegalArgumentException e) {
            throw new IOException("非法记录引用", e);
        }
    }

    // 正式值扫描完成后才缓存元信息；小契约复用同次校验，来源分类不再二次解压整帧。
    private static final long METADATA_BYTES = 1024L * 1024;
    private long metadataBytes;
    private final Map<Long, RecordMetadata> memoryEstimates = new LinkedHashMap<>(256, .75f, true);

    private static final class RecordMetadata {

        final long bytes, weight;
        final String partition, contract;
        final boolean validatedPosition;
        final long x, y, z;

        RecordMetadata(long bytes, String partition, String contract, ValueCodec.MemorySize value) {
            this.bytes = bytes;
            this.partition = partition;
            this.contract = contract;
            validatedPosition = value.hasPosition();
            x = value.x;
            y = value.y;
            z = value.z;
            weight = 224L + 2L * ((partition == null ? 0 : partition.length())
                + (contract == null ? 0 : contract.length()));
        }
    }

    private void metadata(long id, RecordMetadata value) {
        while (!memoryEstimates.isEmpty() && (memoryEstimates.size() >= 4096
            || value.weight > METADATA_BYTES - metadataBytes)) {
            Long oldest = memoryEstimates.keySet().iterator().next();
            metadataBytes -= memoryEstimates.remove(oldest).weight;
        }
        memoryEstimates.put(id, value);
        metadataBytes += value.weight;
    }

    /** 先用固定小缓冲扫描正式值编码，再准入正文；包含保留树、构造临时及压缩/原始缓冲。 */
    @Override
    public long recordMemoryBytes(RecordRef ref) throws IOException {
        return recordMetadata(ref, null).bytes;
    }

    /** 只在本用途能消费校验结果时验证附件短文本；其他读取仍只扫描计费。 */
    public long attachmentMemoryBytes(RecordRef ref, java.util.function.Predicate<String> validate) throws IOException {
        return recordMetadata(ref, validate).bytes;
    }

    private RecordMetadata recordMetadata(RecordRef ref, java.util.function.Predicate<String> validate)
        throws IOException {
        return recordMetadata(ref.id, ref.partition, validate);
    }

    private RecordMetadata recordMetadata(long id, String expectedPartition, java.util.function.Predicate<String> validate)
        throws IOException {
        if (id < 0 || id >= recordCount) throw new IOException("悬空记录引用");
        RecordMetadata estimated = memoryEstimates.get(id);
        if (estimated != null) {
            if (expectedPartition != null && estimated.partition != null && !expectedPartition.equals(estimated.partition))
                throw new IOException("引用目标身份不匹配");
            return estimated;
        }
        DataInputStream index = input(recordIndex + id * BodyWriter.RECORD_INDEX_SIZE, BodyWriter.RECORD_INDEX_SIZE);
        long offset = index.readLong();
        int length = index.readInt();
        BodyFrameHeader header = frameHeader(offset, length);
        FrameBytes packed = new FrameBytes(offset + BodyFrameHeader.BYTES, header.storedLength);
        Inflater inflater = header.encoding == 0 ? null : new Inflater();
        try {
            java.io.InputStream decoded = inflater == null ? packed
                : new java.util.zip.InflaterInputStream(packed, inflater, 8192);
            RawBytes raw = new RawBytes(decoded, header.rawLength);
            DataInputStream data = new DataInputStream(new java.io.BufferedInputStream(raw, 8192));
            ValueCodec.TextScan partition = ValueCodec.scanText(data, 256);
            if (data.readLong() != id) throw new IOException("记录索引身份不符");
            ValueCodec.TextScan contract = ValueCodec.scanText(data, 256);
            if (expectedPartition != null && partition.text != null && !expectedPartition.equals(partition.text))
                throw new IOException("引用目标身份不匹配");
            boolean verify = validate != null && contract.text != null && ContentRecord.ANNEX.equals(partition.text)
                && validate.test(contract.text);
            ValueCodec.MemorySize value = ValueCodec.scanMemory(data, verify);
            if (data.read() != -1 || raw.remaining != 0
                || packed.remaining != 0
                || (inflater != null && (!inflater.finished() || inflater.getRemaining() != 0)))
                throw new IOException("记录编码长度或结尾错误");
            long texts = Math.addExact(partition.bytes, contract.bytes);
            long bytes = Math.addExact(1024L + 2L * texts, Math.addExact(value.retainedBytes, value.temporaryBytes));
            bytes = Math.addExact(bytes, Math.addExact((long) header.rawLength + header.storedLength, 3L * texts));
            RecordMetadata result = new RecordMetadata(bytes, partition.text, contract.text, value);
            metadata(id, result);
            return result;
        } finally {
            if (inflater != null) inflater.end();
        }
    }

    private final class FrameBytes extends java.io.InputStream {

        private long position;
        private int remaining;

        FrameBytes(long position, int length) {
            this.position = position;
            remaining = length;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining == 0) return -1;
            checkActive();
            int count = Math.min(remaining, length);
            source.readFully(position, bytes, offset, count);
            position += count;
            remaining -= count;
            return count;
        }
    }

    private static final class RawBytes extends java.io.InputStream {

        private final java.io.InputStream input;
        private int remaining;

        RawBytes(java.io.InputStream input, int length) {
            this.input = input;
            remaining = length;
        }

        @Override
        public int read() throws IOException {
            if (remaining == 0) {
                if (input.read() != -1) throw new IOException("DEFLATE 超过声明长度");
                return -1;
            }
            int value = input.read();
            if (value < 0) throw new java.io.EOFException("片段短于声明长度");
            remaining--;
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining == 0) return read();
            int count = input.read(bytes, offset, Math.min(length, remaining));
            if (count < 0) throw new java.io.EOFException("片段短于声明长度");
            remaining -= count;
            return count;
        }
    }

    /** 只读取记录身份供来源附件分类，避免为备份资料构造完整语义树；调用者先预留 recordMemoryBytes。 */
    public String recordContract(RecordRef ref) throws IOException {
        long id = ref.id;
        if (id < 0 || id >= recordCount) throw new IOException("悬空记录引用：" + id);
        RecordMetadata verified = memoryEstimates.get(id);
        if (verified != null && verified.partition != null && verified.contract != null) {
            if (!ref.partition.equals(verified.partition)) throw new IOException("引用目标身份不匹配");
            if (!verified.contract.contains(":")) throw new IOException("契约缺少命名空间");
            return verified.contract;
        }
        // 大文本不常驻元信息缓存，沿原有、已准入的正式正文路径读取。
        DataInputStream index = input(recordIndex + id * BodyWriter.RECORD_INDEX_SIZE, BodyWriter.RECORD_INDEX_SIZE);
        DataInputStream data = frame(index.readLong(), index.readInt());
        if (!ref.equals(readRef(data))) throw new IOException("引用目标身份不匹配");
        String contract = ValueCodec.readText(data);
        if (!contract.contains(":")) throw new IOException("契约缺少命名空间");
        return contract;
    }

    /** 分类在正文准入前执行；冷记录只流式读取身份头，命中后由调用方估算并准入实际正文。 */
    public boolean recordHasContract(RecordRef ref, String expected) throws IOException {
        long id = ref.id;
        if (id < 0 || id >= recordCount) throw new IOException("悬空记录引用：" + id);
        RecordMetadata verified = memoryEstimates.get(id);
        if (verified != null && verified.partition != null && verified.contract != null) {
            if (!ref.partition.equals(verified.partition)) throw new IOException("引用目标身份不匹配");
            return expected.equals(verified.contract);
        }
        DataInputStream index = input(recordIndex + id * BodyWriter.RECORD_INDEX_SIZE, BodyWriter.RECORD_INDEX_SIZE);
        long offset = index.readLong();
        BodyFrameHeader header = frameHeader(offset, index.readInt());
        FrameBytes packed = new FrameBytes(offset + BodyFrameHeader.BYTES, header.storedLength);
        Inflater inflater = header.encoding == 0 ? null : new Inflater();
        try {
            java.io.InputStream decoded = inflater == null ? packed
                : new java.util.zip.InflaterInputStream(packed, inflater, 8192);
            DataInputStream data = new DataInputStream(new java.io.BufferedInputStream(
                new RawBytes(decoded, header.rawLength), 8192));
            if (!ValueCodec.textEquals(data, ref.partition) || data.readLong() != id)
                throw new IOException("引用目标身份不匹配");
            return ValueCodec.textEquals(data, expected);
        } finally {
            if (inflater != null) inflater.end();
        }
    }

    /** 先按原编号复制记录，再复制空间页。只允许改动普通内容，已有组合引用和附属索引仍指向原编号。 */
    public void copyRecord(long ordinal, BodyWriter writer, java.util.function.UnaryOperator<ContentRecord> rewrite)
        throws IOException {
        ContentRecord value = record(ordinal);
        switch (value.ref.partition) {
            case ContentRecord.ENTRY:
                ContentRecord replaced = rewrite.apply(value);
                if (!value.ref.equals(replaced.ref)) throw new IOException("换材不能改变记录编号或分区");
                writer.append(replaced);
                break;
            case ContentRecord.ANNEX:
                long[] cell = position(value.value);
                writer.appendAttachment(cell[0], cell[1], cell[2], value);
                break;
            case ContentRecord.ENTITY:
                double[] point = entityPosition(value.value);
                writer.appendEntity(point[0], point[1], point[2], value);
                break;
            default:
                writer.append(value);
        }
    }

    public void copyPage(long ordinal, BodyWriter writer) throws IOException {
        Page page = page(ordinal);
        writer.appendPage(page.x, page.y, page.z, cells(page, true));
    }

    private ContentRecord record(long id) throws IOException {
        if (id < 0 || id >= recordCount) throw new IOException("悬空记录引用：" + id);
        ContentRecord found = cache.get(id);
        if (found != null) return found;
        DataInputStream index = input(recordIndex + id * BodyWriter.RECORD_INDEX_SIZE, BodyWriter.RECORD_INDEX_SIZE);
        DataInputStream data = frame(index.readLong(), index.readInt());
        RecordRef ref = readRef(data);
        String contract = ValueCodec.readText(data);
        try {
            found = new ContentRecord(ref, contract, ValueCodec.read(data));
        } catch (IllegalArgumentException e) {
            throw new IOException("非法内容记录", e);
        }
        if (ref.id != id || data.available() != 0) throw new IOException("记录索引或正文结尾错误");
        if (ref.partition.equals(ContentRecord.ANNEX)) position(found.value);
        if (ref.partition.equals(ContentRecord.ENTITY)) entityPosition(found.value);
        cache(id, found);
        return found;
    }

    /** 仅核对正式帧与引用表；组成、递归和当前格位归属由共同语义游标负责。 */
    @Override
    public ContentRecord record(RecordRef ref) throws IOException {
        ContentRecord found = record(ref.id);
        if (!found.ref.equals(ref)) throw new IOException("引用目标分区不匹配");
        return found;
    }

    public ContentRecord recordForBudget(RecordRef ref) throws IOException {
        return record(ref);
    }

    @Override
    public void readAttachments(long x, long y, long z, RecordConsumer receiver) throws IOException {
        attachments(x, y, z).advance(Long.MAX_VALUE, receiver);
    }

    /** 桶头只在创建游标时读取，后续按访问行数有界推进。 */
    public AttachmentCursor attachments(long x, long y, long z) throws IOException {
        if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) throw new IllegalArgumentException("附加资料查询越界");
        long link = attachmentCount == 0 ? 0
            : input(attachmentHeads + SpillSpatialIndex.bucket(x, y, z) * 8L, 8).readLong();
        return new AttachmentCursor(x, y, z, link);
    }

    public final class AttachmentCursor {

        private final long x, y, z;
        private long link;

        private AttachmentCursor(long x, long y, long z, long link) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.link = link;
        }

        /** 只推进索引与记录引用，正文解码前可据此预留工作集；桶链和坐标沿用同一验证。 */
        public boolean advanceReferences(long maxVisitedRows, AttachmentScanConsumer receiver) throws IOException {
            if (maxVisitedRows < 0) throw new IllegalArgumentException("附加资料访问上限不能为负");
            java.util.Objects.requireNonNull(receiver);
            for (long visited = 0; link != 0 && visited < maxVisitedRows; visited++) {
                SpatialRow row = spatialRow(attachmentRows, attachmentCount, link - 1);
                if (SpillSpatialIndex.bucket(row.x, row.y, row.z) != SpillSpatialIndex.bucket(x, y, z))
                    throw new IOException("附加索引桶归属错误");
                link = row.next;
                if (row.x == x && row.y == y && row.z == z) receiver.accept(row.x, row.y, row.z, row.id);
            }
            return link == 0;
        }

        /** 返回是否已读完桶链；所有访问行均计入本次额度。 */
        public boolean advance(long maxVisitedRows, ContentReader.RecordConsumer receiver) throws IOException {
            if (maxVisitedRows < 0) throw new IllegalArgumentException("附加资料访问上限不能为负");
            for (long visited = 0; link != 0 && visited < maxVisitedRows; visited++) {
                SpatialRow row = spatialRow(attachmentRows, attachmentCount, link - 1);
                if (SpillSpatialIndex.bucket(row.x, row.y, row.z) != SpillSpatialIndex.bucket(x, y, z))
                    throw new IOException("附加索引桶归属错误");
                // 已验证的链接先推进，正文或接收方失败后可继续读取后续行。
                link = row.next;
                if (row.x == x && row.y == y && row.z == z) receiver.accept(spatialRecord(row, ContentRecord.ANNEX));
            }
            return link == 0;
        }
    }

    public interface AttachmentIndexConsumer {

        void accept(long x, long y, long z, long ordinal) throws IOException;
    }

    /** 顺序扫描交付记录编号，调用方据此直接读取正文。 */
    public interface AttachmentScanConsumer {

        void accept(long x, long y, long z, long recordId) throws IOException;
    }

    public AttachmentScanCursor scanAttachments() {
        return new AttachmentScanCursor();
    }

    /**
     * 按物理行逆序同时推进所有桶，单格的交付顺序与 attachmentBucket 完全一致。
     * 适用于有界批量整理，避免每个桶都从头到尾随机换入同一组 PNG 段。
     * 所有链验证结束前不能发布整理结果；任一读取或接收错误均须放弃本次整理。
     */
    public final class AttachmentChainScan {

        private final ByteBuffer links = ByteBuffer.allocate(BodyWriter.SPATIAL_BUCKETS * Long.BYTES);
        private final ByteBuffer rows = ByteBuffer.allocate(1024 * BodyWriter.SPATIAL_ROW_SIZE);
        private long remaining = attachmentCount;
        private int buffered;

        private AttachmentChainScan() throws IOException {
            if (remaining > 0) readFully(attachmentHeads, links.array(), links.capacity());
        }

        public boolean advance(long maximumRows, AttachmentScanConsumer receiver) throws IOException {
            if (maximumRows < 0) throw new IllegalArgumentException("附件索引访问上限不能为负");
            for (long visited = 0; remaining > 0 && visited < maximumRows; visited++) {
                checkActive();
                if (buffered == 0) {
                    int count = (int) Math.min(remaining, rows.capacity() / BodyWriter.SPATIAL_ROW_SIZE);
                    long start = attachmentRows + (remaining - count) * BodyWriter.SPATIAL_ROW_SIZE;
                    readFully(start, rows.array(), count * BodyWriter.SPATIAL_ROW_SIZE);
                    buffered = count;
                }
                rows.position(--buffered * BodyWriter.SPATIAL_ROW_SIZE);
                SpatialRow row = spatialRow(rows, remaining - 1, true);
                int bucket = SpillSpatialIndex.bucket(row.x, row.y, row.z) * Long.BYTES;
                if (links.getLong(bucket) != remaining) throw new IOException("附件索引行与桶链不符：" + remaining);
                links.putLong(bucket, row.next);
                remaining--;
                receiver.accept(row.x, row.y, row.z, row.id);
            }
            if (remaining != 0) return false;
            for (int i = 0; i < links.capacity(); i += Long.BYTES) {
                if (links.getLong(i) != 0) throw new IOException("附件索引有未消费的桶链");
            }
            return true;
        }
    }

    public AttachmentChainScan scanAttachmentChains() throws IOException {
        return new AttachmentChainScan();
    }

    public ContentRecord attachmentRecord(long id, long x, long y, long z) throws IOException {
        ContentRecord content = record(new RecordRef(ContentRecord.ANNEX, id));
        long[] at = position(content.value);
        if (at[0] != x || at[1] != y || at[2] != z) throw new IOException("附件索引坐标与正文归属不符");
        return content;
    }

    /** 只复用正式报价已完整校验的值和归属；不完整的扫描仍交回 attachmentRecord。 */
    public boolean validatedAttachment(RecordRef ref, long x, long y, long z) throws IOException {
        checkActive();
        RecordMetadata verified = recordMetadata(ref, null);
        if (!ContentRecord.ANNEX.equals(verified.partition) || verified.contract == null
            || !verified.contract.contains(":") || !verified.validatedPosition) return false;
        if (verified.x < 0 || verified.y < 0 || verified.z < 0
            || verified.x >= sx || verified.y >= sy || verified.z >= sz)
            throw new IOException("分类归属位置越界");
        if (verified.x != x || verified.y != y || verified.z != z)
            throw new IOException("附件索引坐标与正文归属不符");
        return true;
    }

    /** 同一桶只由拥有者懒整理一次；调用方可在第一个所需桶完成后交付局部结果。 */
    public int attachmentBucket(long x, long y, long z) {
        return SpillSpatialIndex.bucket(x, y, z);
    }

    public AttachmentBucketCursor attachmentBucket(int bucket) throws IOException {
        if (bucket < 0 || bucket >= BodyWriter.SPATIAL_BUCKETS) throw new IllegalArgumentException("附件桶越界");
        return new AttachmentBucketCursor(bucket);
    }

    public final class AttachmentBucketCursor {

        private final int bucket;
        private long link;

        private AttachmentBucketCursor(int bucket) throws IOException {
            this.bucket = bucket;
            link = attachmentCount == 0 ? 0 : input(attachmentHeads + bucket * 8L, 8).readLong();
        }

        public boolean advance(long maximumRows, AttachmentScanConsumer receiver) throws IOException {
            if (maximumRows < 0) throw new IllegalArgumentException("附件桶访问上限不能为负");
            for (long visited = 0; link != 0 && visited < maximumRows; visited++) {
                checkActive();
                long ordinal = link - 1;
                SpatialRow row;
                try {
                    row = spatialRow(attachmentRows, attachmentCount, ordinal);
                } catch (IOException error) {
                    link = 0;
                    throw error;
                }
                link = row.next;
                if (SpillSpatialIndex.bucket(row.x, row.y, row.z) != bucket) throw new IOException("附件索引行属于其他桶");
                receiver.accept(row.x, row.y, row.z, row.id);
            }
            return link == 0;
        }
    }

    /** 按物理行顺序枚举附件索引；专用行缓冲与 PNG 段缓存独立。 */
    public final class AttachmentScanCursor {

        private static final int BLOCK_ROWS = 1024;
        private final ByteBuffer buffer = ByteBuffer.allocate(BLOCK_ROWS * BodyWriter.SPATIAL_ROW_SIZE);
        private long ordinal;

        private AttachmentScanCursor() {
            buffer.limit(0);
        }

        /** 已消费的物理行数，包含校验失败行及读取失败后跳过的逻辑块。 */
        public long position() {
            return ordinal;
        }

        /**
         * 一次至多校验 maxVisitedRows 行；预读固定逻辑块，尾块按剩余行裁切。
         * 源读取失败跳至当前逻辑块末，单行校验失败跳过该行，均抛 IOException；额度统计已尝试校验的行。
         * 回调前推进位置；接收方异常原样传出，再次调用从后续行继续。
         * 返回 true 表示扫完；取消沿 reader/source 的 active 与线程中断检查传播。
         */
        public boolean advance(long maxVisitedRows, AttachmentScanConsumer receiver) throws IOException {
            if (maxVisitedRows < 0) throw new IllegalArgumentException("附加索引访问上限不能为负");
            java.util.Objects.requireNonNull(receiver);
            for (long visited = 0; ordinal < attachmentCount && visited < maxVisitedRows; visited++) {
                checkActive();
                if (!buffer.hasRemaining()) loadBlock();
                // 校验和回调前先推进当前行，失败后从后续行继续。
                long current = ordinal++;
                SpatialRow row = spatialRow(buffer, current, true);
                receiver.accept(row.x, row.y, row.z, row.id);
            }
            return ordinal == attachmentCount;
        }

        private void loadBlock() throws IOException {
            long start = ordinal - ordinal % BLOCK_ROWS;
            int rows = (int) Math.min(BLOCK_ROWS, attachmentCount - start);
            int length = rows * BodyWriter.SPATIAL_ROW_SIZE;
            buffer.clear();
            buffer.limit(0);
            try {
                readFully(attachmentRows + start * BodyWriter.SPATIAL_ROW_SIZE, buffer.array(), length);
            } catch (IOException failure) {
                // 优先传出取消，索引位置保留在本次读取起点。
                checkActive();
                ordinal = start + rows;
                throw new IOException("附件索引批读取失败：[" + start + "," + ordinal + ")", failure);
            }
            buffer.limit(length);
            buffer.position((int) (ordinal - start) * BodyWriter.SPATIAL_ROW_SIZE);
        }
    }

    /** 闭区间单元只枚举附件索引，正文由 attachment(ordinal) 按需读取。 */
    public AttachmentRegionCursor attachments(long minX, long minY, long minZ, long maxX, long maxY, long maxZ)
        throws IOException {
        if (minX < 0 || minY < 0
            || minZ < 0
            || maxX >= sx
            || maxY >= sy
            || maxZ >= sz
            || maxX < minX
            || maxY < minY
            || maxZ < minZ) throw new IllegalArgumentException("附加资料查询范围越界");
        try {
            long cells = Math.multiplyExact(Math.multiplyExact(maxX - minX + 1, maxY - minY + 1), maxZ - minZ + 1);
            if (cells > 4096) throw new IllegalArgumentException("附加资料查询超过单元体积上限");
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("附加资料查询体积溢出", e);
        }
        return new AttachmentRegionCursor(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public final class AttachmentRegionCursor {

        private final long minX, minY, minZ, maxX, maxY, maxZ;
        private final boolean[] needed = new boolean[BodyWriter.SPATIAL_BUCKETS];
        private int bucket;
        private boolean headLoaded;
        private long link;

        private AttachmentRegionCursor(long minX, long minY, long minZ, long maxX, long maxY, long maxZ) {
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            for (long x = minX; x <= maxX; x++) for (long y = minY; y <= maxY; y++)
                for (long z = minZ; z <= maxZ; z++) needed[SpillSpatialIndex.bucket(x, y, z)] = true;
            if (attachmentCount == 0) bucket = needed.length;
        }

        /** 额度统计访问的桶头与全部索引行；正文由命中回调按需读取。 */
        public boolean advance(long maxVisitedRows, AttachmentIndexConsumer receiver) throws IOException {
            if (maxVisitedRows < 0) throw new IllegalArgumentException("附加索引访问上限不能为负");
            long visited = 0;
            while (bucket < needed.length) {
                if (!needed[bucket]) {
                    bucket++;
                    continue;
                }
                if (!headLoaded) {
                    if (visited >= maxVisitedRows) return false;
                    visited++;
                    link = input(attachmentHeads + bucket * 8L, 8).readLong();
                    if (link < 0 || link > attachmentCount) throw new IOException("附加索引桶引用越界");
                    headLoaded = true;
                }
                if (link == 0) {
                    skipBucket();
                    continue;
                }
                if (visited >= maxVisitedRows) return false;
                visited++;
                long ordinal = link - 1;
                SpatialRow row = spatialRow(attachmentRows, attachmentCount, ordinal);
                if (SpillSpatialIndex.bucket(row.x, row.y, row.z) != bucket) throw new IOException("附加索引桶归属错误");
                // 索引先推进，接收方失败后再次 advance 从后续行继续。
                link = row.next;
                if (row.x >= minX && row.x <= maxX && row.y >= minY && row.y <= maxY && row.z >= minZ && row.z <= maxZ)
                    receiver.accept(row.x, row.y, row.z, ordinal);
            }
            return true;
        }

        /** 局部索引损坏时放弃当前桶的余链，下一次推进继续后续必要桶。 */
        public void skipBucket() {
            if (bucket < needed.length) bucket++;
            headLoaded = false;
            link = 0;
        }
    }

    @Override
    public void readEntities(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
        RecordConsumer receiver) throws IOException {
        readEntitiesUntil(minX, minY, minZ, maxX, maxY, maxZ, Long.MAX_VALUE, Long.MAX_VALUE, record -> {
            receiver.accept(record);
            return true;
        });
    }

    @Override
    public boolean readEntitiesUntil(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
        long maxResults, long maxVisitedRows, EntityConsumer receiver) throws IOException {
        if (maxResults < 0 || maxVisitedRows < 0) throw new IllegalArgumentException("实体查询上限不能为负");
        if (maxResults == 0 || maxVisitedRows == 0) return false;
        EntityRegionCursor cursor = (EntityRegionCursor) entityReferences(minX, minY, minZ, maxX, maxY, maxZ);
        long[] accepted = { 0 };
        boolean[] continuing = { true };
        while (cursor.visited < maxVisitedRows) {
            boolean complete = cursor.advance(1, Long.MAX_VALUE, reference -> {
                accepted[0]++;
                continuing[0] = receiver.accept(record(reference.ref)) && accepted[0] < maxResults;
            });
            if (!continuing[0]) return false;
            if (complete) return true;
        }
        return false;
    }

    @Override
    public EntityCursor entityReferences(double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ) {
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
            || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)
            || minX < 0 || minY < 0 || minZ < 0 || maxX > sx || maxY > sy || maxZ > sz
            || minX >= maxX || minY >= maxY || minZ >= maxZ)
            throw new IllegalArgumentException("实体查询半开范围越界或为空");
        return new EntityRegionCursor(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** 桶链、当前候选和精确位置扫描独立推进；正文由持有额度的消费者按引用读取。 */
    private final class EntityRegionCursor implements EntityCursor {

        private final double minX, minY, minZ, maxX, maxY, maxZ;
        private final long bx0, by0, bz0, bx1, by1, bz1;
        private long x, y, z, link, visited;
        private boolean loaded, complete;
        private SpatialRow pending;
        private EntityPositionScan positionScan;

        private EntityRegionCursor(double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ) {
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.maxX = maxX; this.maxY = maxY; this.maxZ = maxZ;
            bx0 = entityBucketCoordinate(minX);
            by0 = entityBucketCoordinate(minY);
            bz0 = entityBucketCoordinate(minZ);
            bx1 = entityBucketCoordinate(Math.nextDown(maxX));
            by1 = entityBucketCoordinate(Math.nextDown(maxY));
            bz1 = entityBucketCoordinate(Math.nextDown(maxZ));
            x = bx0; y = by0; z = bz0;
            complete = entityCount == 0;
        }

        @Override
        public long retainedBytes() { return 384L + (positionScan == null ? 0 : ContentReader.ENTITY_METADATA_BYTES); }

        @Override
        public long workspaceBytes() { return positionScan == null ? ContentReader.ENTITY_METADATA_BYTES : 0; }

        @Override
        public boolean advance(long maximum, long deadline, EntityReferenceConsumer receiver) throws IOException {
            if (maximum < 0) throw new IllegalArgumentException("实体索引访问上限不能为负");
            java.util.Objects.requireNonNull(receiver);
            long remaining = maximum;
            while (!complete && System.nanoTime() < deadline) {
                if (pending != null) {
                    RecordRef ref = new RecordRef(ContentRecord.ENTITY, pending.id);
                    if (positionScan == null) positionScan = new EntityPositionScan(ref);
                    if (!positionScan.advance(deadline)) return false;
                    double[] point = positionScan.position;
                    positionScan.close();
                    positionScan = null;
                    validateEntityBucket(pending, point);
                    pending = null;
                    if (point[0] >= minX && point[0] < maxX && point[1] >= minY && point[1] < maxY
                        && point[2] >= minZ && point[2] < maxZ)
                        receiver.accept(new EntityReference(ref, point[0], point[1], point[2]));
                    if (remaining == 0) return false;
                } else if (!loaded) {
                    if (remaining == 0) return false;
                    remaining--; visited++;
                    link = input(entityHeads + SpillSpatialIndex.bucket(x, y, z) * 8L, 8).readLong();
                    if (link < 0 || link > entityCount) throw new IOException("实体索引桶引用越界");
                    loaded = true;
                } else if (link == 0) {
                    loaded = false;
                    if (z < bz1) z++;
                    else if (y < by1) { y++; z = bz0; }
                    else if (x < bx1) { x++; y = by0; z = bz0; }
                    else complete = true;
                } else {
                    if (remaining == 0) return false;
                    remaining--; visited++;
                    SpatialRow row = spatialRow(entityRows, entityCount, link - 1);
                    if (SpillSpatialIndex.bucket(row.x, row.y, row.z) != SpillSpatialIndex.bucket(x, y, z))
                        throw new IOException("实体索引桶归属错误");
                    link = row.next;
                    if (row.x == x && row.y == y && row.z == z) pending = row;
                }
            }
            return complete;
        }

        @Override
        public void close() {
            if (positionScan != null) positionScan.close();
            positionScan = null;
            pending = null;
            complete = true;
        }
    }
    /**
     * 位置精筛独立保留压缩流和遍历位置；每次跳过至多8KiB，期间只保存深度栈和三个坐标。
     * 候选命中后，正式正文的完整编码校验、内存报价和解码继续走原有 recordMemoryBytes/record。
     */
    private final class EntityPositionScan implements AutoCloseable {

        private final FrameBytes packed;
        private final Inflater inflater;
        private final DataInputStream data;
        private final RecordRef ref;
        private final double[] position = new double[3];
        private final int[] remaining = new int[65];
        private final boolean[] properties = new boolean[65];
        private int stage, rootRemaining, axis, found, skip, depth = -1, treeMode;

        private EntityPositionScan(RecordRef ref) throws IOException {
            this.ref = ref;
            if (ref.id < 0 || ref.id >= recordCount) throw new IOException("悬空实体记录引用");
            DataInputStream index = input(recordIndex + ref.id * BodyWriter.RECORD_INDEX_SIZE, BodyWriter.RECORD_INDEX_SIZE);
            long offset = index.readLong();
            BodyFrameHeader header = frameHeader(offset, index.readInt());
            packed = new FrameBytes(offset + BodyFrameHeader.BYTES, header.storedLength);
            inflater = header.encoding == 0 ? null : new Inflater();
            java.io.InputStream decoded = inflater == null ? packed
                : new java.util.zip.InflaterInputStream(packed, inflater, 8192);
            data = new DataInputStream(new java.io.BufferedInputStream(new RawBytes(decoded, header.rawLength), 8192));
        }

        private int length() throws IOException {
            int value = data.readInt();
            if (value < 0 || value > ValueCodec.MAX_BYTES) throw new IOException("非法值长度：" + value);
            return value;
        }

        private boolean advance(long deadline) throws IOException {
            try {
                while (System.nanoTime() < deadline) {
                    checkActive();
                    if (skip != 0) {
                        int count = data.skipBytes(Math.min(8192, skip));
                        if (count == 0) { data.readByte(); count = 1; }
                        skip -= count;
                    } else if (stage == 0) {
                        if (!ValueCodec.textEquals(data, ref.partition) || data.readLong() != ref.id)
                            throw new IOException("实体引用目标身份不匹配");
                        skip = length();
                        stage = 1;
                    } else if (stage == 1) {
                        if (data.readUnsignedByte() != club.heiqi.qz_architect.core.content.SemanticValue.Type.PROPERTIES.ordinal())
                            throw new IOException("实体记录需要属性结构");
                        rootRemaining = length();
                        stage = 2;
                    } else if (stage == 2) {
                        if (rootRemaining == 0) throw new IOException("实体位置属性缺失");
                        int bytes = length();
                        axis = -1;
                        if (bytes == 1) {
                            int key = data.readUnsignedByte();
                            axis = key == 'x' ? 0 : key == 'y' ? 1 : key == 'z' ? 2 : -1;
                        } else skip = bytes;
                        stage = 3;
                    } else if (stage == 3) {
                        if (axis >= 0) {
                            if ((found & 1 << axis) != 0
                                || data.readUnsignedByte() != club.heiqi.qz_architect.core.content.SemanticValue.Type.DOUBLE.ordinal())
                                throw new IOException("实体位置属性重复或类型错误");
                            position[axis] = Double.longBitsToDouble(data.readLong());
                            found |= 1 << axis;
                            rootRemaining--;
                            stage = 2;
                            if (found == 7) {
                                validatePosition(position);
                                return true;
                            }
                        } else { treeMode = 0; stage = 4; }
                    } else if (advanceTree()) { rootRemaining--; stage = 2; }
                }
                return false;
            } catch (IOException | RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        // mode: 0读取值标签，1跳过属性名，2调度下一子值；跳过正文时保存此位置而不重读记录。
        private boolean advanceTree() throws IOException {
            if (treeMode == 1) {
                skip = length();
                treeMode = 0;
            } else if (treeMode == 2) {
                if (depth < 0) return true;
                if (remaining[depth] == 0) depth--;
                else { remaining[depth]--; treeMode = properties[depth] ? 1 : 0; }
            } else {
                int tag = data.readUnsignedByte();
                club.heiqi.qz_architect.core.content.SemanticValue.Type[] types = POSITION_TYPES;
                if (tag >= types.length) throw new IOException("未知值标签：" + tag);
                treeMode = 2;
                switch (types[tag]) {
                    case NULL: break;
                    case BOOLEAN:
                    case BYTE: skip = 1; break;
                    case SHORT: skip = 2; break;
                    case INT:
                    case FLOAT: skip = 4; break;
                    case LONG:
                    case DOUBLE: skip = 8; break;
                    case TEXT:
                    case BYTES: skip = length(); break;
                    case LIST:
                    case PROPERTIES:
                        if (depth == remaining.length - 1) throw new IOException("语义嵌套过深");
                        depth++;
                        remaining[depth] = length();
                        properties[depth] = types[tag] == club.heiqi.qz_architect.core.content.SemanticValue.Type.PROPERTIES;
                        break;
                    default: throw new IOException("未知值类型");
                }
            }
            return false;
        }

        @Override
        public void close() { if (inflater != null) inflater.end(); }
    }

    private static final club.heiqi.qz_architect.core.content.SemanticValue.Type[] POSITION_TYPES =
        club.heiqi.qz_architect.core.content.SemanticValue.Type.values();

    private void validatePosition(double[] position) throws IOException {
        if (!Double.isFinite(position[0]) || !Double.isFinite(position[1]) || !Double.isFinite(position[2])
            || position[0] < 0 || position[1] < 0 || position[2] < 0
            || position[0] >= sx || position[1] >= sy || position[2] >= sz)
            throw new IOException("实体记录位置越界");
    }

    /** 导入不可信正文时遍历全部目录；逐记录先报价再解码，不建立全图引用表。 */
    public void verifyStructure(long maxRecordBytes) throws IOException {
        long attachments = 0;
        long entities = 0;
        for (long id = 0; id < recordCount; id++) {
            if (recordMetadata(id, null, null).bytes > maxRecordBytes) throw new IOException("单条内容超过导入额度");
            ContentRecord content = record(id);
            if (ContentRecord.ANNEX.equals(content.ref.partition)) attachments++;
            if (ContentRecord.ENTITY.equals(content.ref.partition)) entities++;
        }
        decodedPages.clear();
        for (long ordinal = 0; ordinal < pageCount; ordinal++) {
            cells(page(ordinal), true);
            decodedPages.clear();
        }
        if (headerSize != 64) {
            if (attachments != attachmentCount || entities != entityCount) {
                throw new IOException("稀疏索引行数与正文记录数不符");
            }
            verifySpatial(attachmentHeads, attachmentRows, attachmentCount, ContentRecord.ANNEX);
            verifySpatial(entityHeads, entityRows, entityCount, ContentRecord.ENTITY);
        }
    }

    private void verifySpatial(long heads, long rows, long count, String partition) throws IOException {
        ByteBuffer links = ByteBuffer.allocate(BodyWriter.SPATIAL_BUCKETS * Long.BYTES);
        readFully(heads, links.array(), links.capacity());
        // 写入按分区依次追加。行数相等、引用严格单调且分区匹配，便能逐一覆盖正文而无需全图去重表。
        long upper = recordCount;
        for (long ordinal = count - 1; ordinal >= 0; ordinal--) {
            SpatialRow row = spatialRow(rows, count, ordinal);
            if (row.id >= upper) throw new IOException("稀疏索引记录重复或乱序");
            upper = row.id;
            int bucket = SpillSpatialIndex.bucket(row.x, row.y, row.z) * Long.BYTES;
            if (links.getLong(bucket) != ordinal + 1) throw new IOException("稀疏索引行与桶链不符");
            links.putLong(bucket, row.next);
            spatialRecord(row, partition);
        }
        while (links.hasRemaining()) {
            if (links.getLong() != 0) throw new IOException("稀疏索引有未消费的桶链");
        }
    }

    /** 按存储行顺序枚举附加项和实体，每条记录交付一次。 */
    public void readExtras(RecordConsumer receiver) throws IOException {
        readExtraRows(attachmentRows, attachmentCount, ContentRecord.ANNEX, receiver);
        readExtraRows(entityRows, entityCount, ContentRecord.ENTITY, receiver);
    }

    private void readExtraRows(long rows, long count, String partition, RecordConsumer receiver) throws IOException {
        for (long ordinal = 0; ordinal < count; ordinal++)
            receiver.accept(spatialRecord(spatialRow(rows, count, ordinal), partition));
    }

    private SpatialRow spatialRow(long rows, long count, long ordinal) throws IOException {
        if (ordinal < 0 || ordinal >= count) throw new IOException("稀疏索引行越界");
        byte[] bytes = new byte[BodyWriter.SPATIAL_ROW_SIZE];
        readFully(rows + ordinal * BodyWriter.SPATIAL_ROW_SIZE, bytes, bytes.length);
        return spatialRow(ByteBuffer.wrap(bytes), ordinal, rows == attachmentRows);
    }

    private SpatialRow spatialRow(ByteBuffer data, long ordinal, boolean attachment) throws IOException {
        SpatialRow row = new SpatialRow(data.getLong(), data.getLong(), data.getLong(), data.getLong(), data.getLong());
        // next 是从 1 开始的行号，最多等于当前从 0 开始的 ordinal，即只指向之前行。
        if (row.next < 0 || row.next > ordinal) throw new IOException("稀疏桶链不收敛：" + ordinal);
        // 实体按桶坐标校验，附件按蓝图格位坐标校验。
        if (attachment) {
            if (row.x < 0 || row.y < 0 || row.z < 0 || row.x >= sx || row.y >= sy || row.z >= sz)
                throw new IOException("附件索引坐标越界：" + ordinal);
            if (row.id < 0 || row.id >= recordCount) throw new IOException("稀疏索引记录引用越界：" + ordinal);
        }
        return row;
    }

    /** 只解析命中行的记录，并将索引坐标与正文中的实际归属对照。 */
    private ContentRecord spatialRecord(SpatialRow row, String partition) throws IOException {
        if (row.id < 0 || row.id >= recordCount) throw new IOException("稀疏索引记录引用越界");
        ContentRecord content = record(new RecordRef(partition, row.id));
        if (partition.equals(ContentRecord.ANNEX)) {
            long[] p = position(content.value);
            if (p[0] != row.x || p[1] != row.y || p[2] != row.z) throw new IOException("附加索引与记录归属不一致");
        } else {
            validateEntityBucket(row, entityPosition(content.value));
        }
        return content;
    }

    private long entityBucketCoordinate(double coordinate) {
        return (long) Math.floor(coordinate / entityBucketSize);
    }

    private void validateEntityBucket(SpatialRow row, double[] position) throws IOException {
        if (entityBucketCoordinate(position[0]) != row.x || entityBucketCoordinate(position[1]) != row.y
            || entityBucketCoordinate(position[2]) != row.z) throw new IOException("实体索引与实际位置不一致");
    }

    private Page page(long ordinal) throws IOException {
        if (ordinal < 0 || ordinal >= pageCount) throw new IOException("空间页序号越界");
        DataInputStream index = input(pageIndex + ordinal * BodyWriter.PAGE_INDEX_SIZE, BodyWriter.PAGE_INDEX_SIZE);
        Page page = new Page(index.readLong(), index.readLong(), index.readLong(), index.readLong(), index.readInt());
        long ny = (sy - 1) / BodyWriter.PAGE_SIZE + 1, nz = (sz - 1) / BodyWriter.PAGE_SIZE + 1;
        if (page.x != ordinal / nz / ny || page.y != ordinal / nz % ny || page.z != ordinal % nz)
            throw new IOException("空间页顺序或覆盖错误");
        return page;
    }

    private RecordRef[] cells(Page page) throws IOException {
        return cells(page, false);
    }

    private RecordRef[] cells(Page page, boolean verifyReferences) throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread()
            .isInterrupted()) throw new IOException("内容读取用途已结束");
        String key = page.x + ":" + page.y + ":" + page.z + ":" + page.offset + ":" + page.length;
        RecordRef[] found = decodedPages.get(key);
        if (found != null) return found;
        final int count;
        try {
            count = BodyWriter.cellCount(page.x, page.y, page.z, sx, sy, sz);
        } catch (IllegalArgumentException error) {
            throw new IOException("非法页坐标", error);
        }
        DataInputStream data = frame(page.offset, page.length);
        int paletteSize = data.readInt();
        if (paletteSize <= 0 || paletteSize > count) throw new IOException("非法页内条目表");
        RecordRef[] palette = new RecordRef[paletteSize];
        for (int i = 0; i < paletteSize; i++) {
            palette[i] = readRef(data);
            if (palette[i].id >= recordCount) throw new IOException("悬空页内引用");
            if (verifyReferences) recordContract(palette[i]);
        }
        RecordRef[] cells = new RecordRef[count];
        for (int i = 0; i < count; i++) {
            int local = paletteSize == 1 ? 0 : data.readUnsignedShort();
            if (local >= paletteSize) throw new IOException("页内编号越界");
            cells[i] = palette[local];
        }
        if (data.available() != 0) throw new IOException("页正文有多余字节");
        decodedPages.put(key, cells);
        return cells;
    }

    @Override
    public RecordRef cellReference(long x, long y, long z) throws IOException {
        final RecordRef[] ref = { null };
        readCellRefs(x, y, z, x, y, z, (cx, cy, cz, value) -> ref[0] = value);
        if (ref[0] == null) throw new IOException("单格查询没有空间引用");
        return ref[0];
    }

    private Page find(long x, long y, long z) throws IOException {
        long ny = (sy - 1) / BodyWriter.PAGE_SIZE + 1, nz = (sz - 1) / BodyWriter.PAGE_SIZE + 1;
        // 构造时核对尺寸与页数，查询时独立读取目标页。
        return page((x * ny + y) * nz + z);
    }

    public interface CellRefConsumer {

        void accept(long x, long y, long z, RecordRef ref) throws IOException;
    }

    /** 候选枚举只解页引用；记录正文及组合归属由实际记录读取核对。 */
    public void readCellRefs(long minX, long minY, long minZ, long maxX, long maxY, long maxZ, CellRefConsumer receiver)
        throws IOException {
        if (minX < 0 || minY < 0
            || minZ < 0
            || maxX >= sx
            || maxY >= sy
            || maxZ >= sz
            || maxX < minX
            || maxY < minY
            || maxZ < minZ) throw new IllegalArgumentException("查询范围越界");
        for (long px = minX / BodyWriter.PAGE_SIZE; px <= maxX / BodyWriter.PAGE_SIZE; px++)
            for (long py = minY / BodyWriter.PAGE_SIZE; py <= maxY / BodyWriter.PAGE_SIZE; py++)
                for (long pz = minZ / BodyWriter.PAGE_SIZE; pz <= maxZ / BodyWriter.PAGE_SIZE; pz++) {
                    Page page = find(px, py, pz);
                    RecordRef[] refs = cells(page, false);
                    long bx = px * BodyWriter.PAGE_SIZE, by = py * BodyWriter.PAGE_SIZE, bz = pz * BodyWriter.PAGE_SIZE;
                    int ny = (int) Math.min(BodyWriter.PAGE_SIZE, sy - by),
                        nz = (int) Math.min(BodyWriter.PAGE_SIZE, sz - bz);
                    for (long x = Math.max(minX, bx); x <= Math.min(maxX, bx + BodyWriter.PAGE_SIZE - 1); x++)
                        for (long y = Math.max(minY, by); y <= Math.min(maxY, by + ny - 1); y++)
                            for (long z = Math.max(minZ, bz); z <= Math.min(maxZ, bz + nz - 1); z++) {
                                int index = (int) (((x - bx) * ny + y - by) * nz + z - bz);
                                receiver.accept(x, y, z, refs[index]);
                            }
                }
    }

    @Override
    public void readCells(long minX, long minY, long minZ, long maxX, long maxY, long maxZ, CellConsumer receiver)
        throws IOException {
        if (minX < 0 || minY < 0
            || minZ < 0
            || maxX >= sx
            || maxY >= sy
            || maxZ >= sz
            || maxX < minX
            || maxY < minY
            || maxZ < minZ) throw new IllegalArgumentException("查询范围越界");
        for (long px = minX / BodyWriter.PAGE_SIZE; px <= maxX / BodyWriter.PAGE_SIZE; px++)
            for (long py = minY / BodyWriter.PAGE_SIZE; py <= maxY / BodyWriter.PAGE_SIZE; py++)
                for (long pz = minZ / BodyWriter.PAGE_SIZE; pz <= maxZ / BodyWriter.PAGE_SIZE; pz++) {
                    Page page = find(px, py, pz);
                    RecordRef[] cells = cells(page);
                    long bx = px * BodyWriter.PAGE_SIZE, by = py * BodyWriter.PAGE_SIZE, bz = pz * BodyWriter.PAGE_SIZE;
                    int ny = (int) Math.min(BodyWriter.PAGE_SIZE, sy - by),
                        nz = (int) Math.min(BodyWriter.PAGE_SIZE, sz - bz);
                    for (long x = Math.max(minX, bx); x <= Math.min(maxX, bx + BodyWriter.PAGE_SIZE - 1); x++)
                        for (long y = Math.max(minY, by); y <= Math.min(maxY, by + ny - 1); y++)
                            for (long z = Math.max(minZ, bz); z <= Math.min(maxZ, bz + nz - 1); z++) {
                                int index = (int) (((x - bx) * ny + y - by) * nz + z - bz);
                                receiver.accept(x, y, z, record(cells[index]));
                            }
                }
    }

    private static club.heiqi.qz_architect.core.content.SemanticValue field(
        club.heiqi.qz_architect.core.content.SemanticValue value, String name,
        club.heiqi.qz_architect.core.content.SemanticValue.Type type) throws IOException {
        if (value.type != club.heiqi.qz_architect.core.content.SemanticValue.Type.PROPERTIES)
            throw new IOException("分类记录需要属性结构");
        club.heiqi.qz_architect.core.content.SemanticValue found = value.propertyValues()
            .get(name);
        if (found == null || found.type != type) throw new IOException("分类记录属性类型错误：" + name);
        return found;
    }

    private long[] position(club.heiqi.qz_architect.core.content.SemanticValue value) throws IOException {
        club.heiqi.qz_architect.core.content.SemanticValue.Type type = club.heiqi.qz_architect.core.content.SemanticValue.Type.LONG;
        long x = field(value, "x", type).bits(), y = field(value, "y", type).bits(), z = field(value, "z", type).bits();
        if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) throw new IOException("分类归属位置越界");
        return new long[] { x, y, z };
    }

    private double[] entityPosition(club.heiqi.qz_architect.core.content.SemanticValue value) throws IOException {
        club.heiqi.qz_architect.core.content.SemanticValue.Type type = club.heiqi.qz_architect.core.content.SemanticValue.Type.DOUBLE;
        double x = Double.longBitsToDouble(field(value, "x", type).bits()),
            y = Double.longBitsToDouble(field(value, "y", type).bits()),
            z = Double.longBitsToDouble(field(value, "z", type).bits());
        if (!Double.isFinite(x) || !Double.isFinite(y)
            || !Double.isFinite(z)
            || x < 0
            || y < 0
            || z < 0
            || x >= sx
            || y >= sy
            || z >= sz) throw new IOException("实体记录位置越界");
        field(value, "yaw", club.heiqi.qz_architect.core.content.SemanticValue.Type.FLOAT);
        field(value, "pitch", club.heiqi.qz_architect.core.content.SemanticValue.Type.FLOAT);
        field(value, "sequence", club.heiqi.qz_architect.core.content.SemanticValue.Type.LONG);
        try {
            java.util.UUID.fromString(
                field(value, "source_uuid", club.heiqi.qz_architect.core.content.SemanticValue.Type.TEXT).text());
        } catch (IllegalArgumentException e) {
            throw new IOException("实体来源UUID错误", e);
        }
        return new double[] { x, y, z };
    }

    @Override
    public void close() throws IOException {
        decodedPages.clear();
        cache.clear();
        cacheWeights.clear();
        memoryEstimates.clear();
        metadataBytes = 0;
        cachedBytes = 0;
        source.close();
    }

    private static final class SpatialRow {

        final long x, y, z, next, id;

        SpatialRow(long x, long y, long z, long next, long id) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.next = next;
            this.id = id;
        }
    }

    private static final class Page {

        final long x, y, z, offset;
        final int length;

        Page(long x, long y, long z, long offset, int length) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.offset = offset;
            this.length = length;
        }
    }
}
