package club.heiqi.qz_architect.core.capture;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.storage.ContentWriteSession;

/** 作业后台串行组装内容，结合有界缓存与磁盘候选复用条目；来源实例资料独立保存。 */
public final class ContentAssembler {

    private final ContentWriteSession writer;
    private long nextId;
    private RecordRef[] page;
    private int pageCursor;
    private long pageX, pageY, pageZ;
    private volatile long pageReferenceBytes;

    public long pageReferenceBytes() {
        return pageReferenceBytes;
    }

    // 磁盘索引负责精确去重；缓存同时限制条数与字节，大语义值在快照归还后不继续驻留。
    private static final long CACHE_BYTES = 2L * 1024 * 1024;
    private final Map<Key, RecordRef> entries = new LinkedHashMap<Key, RecordRef>(256, 0.75f, true);
    private long cachedBytes;

    public ContentAssembler(ContentWriteSession writer) {
        this.writer = writer;
    }

    private void remember(Key key, RecordRef ref) {
        long bytes = key.bytes();
        if (bytes > CACHE_BYTES) return;
        while (!entries.isEmpty() && (entries.size() >= 256 || bytes > CACHE_BYTES - cachedBytes)) {
            java.util.Iterator<Key> oldest = entries.keySet().iterator();
            cachedBytes -= oldest.next().bytes();
            oldest.remove();
        }
        entries.put(key, ref);
        cachedBytes += bytes;
    }

    public RecordRef content(String identity, SemanticValue properties) throws IOException {
        Key key = new Key(identity, properties);
        RecordRef existing = entries.get(key);
        if (existing != null) return existing;
        existing = writer.findEntry(identity, properties);
        if (existing != null) {
            remember(key, existing);
            return existing;
        }
        RecordRef ref = new RecordRef(ContentRecord.ENTRY, nextId);
        nextId = Math.incrementExact(nextId);
        writer.append(new ContentRecord(ref, identity, properties));
        remember(key, ref);
        return ref;
    }

    public RecordRef source(String sourceType, SemanticValue value) throws IOException {
        RecordRef ref = new RecordRef(ContentRecord.SOURCE, nextId);
        nextId = Math.incrementExact(nextId);
        writer.append(new ContentRecord(ref, sourceType, value));
        return ref;
    }

    /** 组合关联由适配器声明，成员范围以实际捕获的部分为准。 */
    public RecordRef compositePart(String contract, String key, int maxParts, long x, long y, long z, String role,
        RecordRef content) throws IOException {
        RecordRef ref = writer.findComposite(contract, key);
        if (ref == null) {
            ref = new RecordRef(ContentRecord.COMPOSITE, nextId);
            nextId = Math.incrementExact(nextId);
            writer.beginComposite(contract, key, ref, maxParts);
        }
        writer.appendCompositePart(
            ref,
            SemanticValue.properties(
                SemanticValue.property("x", SemanticValue.longValue(x)),
                SemanticValue.property("y", SemanticValue.longValue(y)),
                SemanticValue.property("z", SemanticValue.longValue(z)),
                SemanticValue.property("role", SemanticValue.text(role)),
                SemanticValue.property("content", club.heiqi.qz_architect.core.content.RecordRefs.value(content))));
        return ref;
    }

    /** 附加资料归属实际格位，库存与未解释来源随格位独立保存。 */
    public RecordRef attachment(long x, long y, long z, String contract, SemanticValue data) throws IOException {
        RecordRef ref = new RecordRef(ContentRecord.ANNEX, nextId);
        nextId = Math.incrementExact(nextId);
        writer.appendAttachment(
            x,
            y,
            z,
            new ContentRecord(
                ref,
                contract,
                SemanticValue.properties(
                    SemanticValue.property("x", SemanticValue.longValue(x)),
                    SemanticValue.property("y", SemanticValue.longValue(y)),
                    SemanticValue.property("z", SemanticValue.longValue(z)),
                    SemanticValue.property("data", data))));
        return ref;
    }

    /**
     * 调用方先完成选区筛选，解析按采集序号接续；重复 UUID 返回 null。
     * 骑乘关联作为来源原始资料保存，当前实体记录按独立实体解释。
     */
    public RecordRef entity(java.util.UUID source, long sequence, double x, double y, double z, float yaw, float pitch,
        String contract, SemanticValue data) throws IOException {
        if (!writer.acceptEntity(source)) return null;
        RecordRef ref = new RecordRef(ContentRecord.ENTITY, nextId);
        nextId = Math.incrementExact(nextId);
        writer.appendEntity(
            x,
            y,
            z,
            new ContentRecord(
                ref,
                contract,
                SemanticValue.properties(
                    SemanticValue.property("x", SemanticValue.doubleBits(Double.doubleToRawLongBits(x))),
                    SemanticValue.property("y", SemanticValue.doubleBits(Double.doubleToRawLongBits(y))),
                    SemanticValue.property("z", SemanticValue.doubleBits(Double.doubleToRawLongBits(z))),
                    SemanticValue.property("yaw", SemanticValue.floatBits(Float.floatToRawIntBits(yaw))),
                    SemanticValue.property("pitch", SemanticValue.floatBits(Float.floatToRawIntBits(pitch))),
                    SemanticValue.property("source_uuid", SemanticValue.text(source.toString())),
                    SemanticValue.property("sequence", SemanticValue.longValue(sequence)),
                    SemanticValue.property("data", data))));
        return ref;
    }

    public void page(long x, long y, long z, RecordRef[] cells) throws IOException {
        writer.appendPage(x, y, z, cells);
    }

    /** 每作业仅驻留当前页引用；采集按短段推进，原始快照在各段处理后释放。 */
    public void pagePart(long x, long y, long z, int offset, int total, RecordRef[] refs) throws IOException {
        if (page == null) {
            if (offset != 0) throw new IllegalStateException("页首段缺失");
            page = new RecordRef[total];
            pageCursor = 0;
            pageX = x;
            pageY = y;
            pageZ = z;
            pageReferenceBytes = 32L + total * 32L;
        }
        if (x != pageX || y != pageY
            || z != pageZ
            || offset != pageCursor
            || total != page.length
            || refs.length > total - offset) throw new IllegalStateException("页内采集段顺序错误");
        System.arraycopy(refs, 0, page, offset, refs.length);
        pageCursor += refs.length;
        if (pageCursor == total) {
            writer.appendPage(x, y, z, page);
            page = null;
            pageReferenceBytes = 0;
        }
    }

    public void finish() {
        if (page != null) throw new IllegalStateException("尚有未完成空间页");
        entries.clear();
        cachedBytes = 0;
    }

    public void discard() {
        entries.clear();
        cachedBytes = 0;
        page = null;
        pageReferenceBytes = 0;
    }

    private static final class Key {

        final String identity;
        final SemanticValue properties;

        Key(String identity, SemanticValue properties) {
            this.identity = identity;
            this.properties = properties;
        }

        long bytes() {
            return Math.addExact(192L + identity.length() * 2L, properties.memoryBytes());
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key key = (Key) other;
            return identity.equals(key.identity) && properties.equals(key.properties);
        }

        @Override
        public int hashCode() {
            return Objects.hash(identity, properties);
        }
    }
}
