package club.heiqi.qz_architect.core.capture;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.storage.ContentWriteSession;

/** 本作业后台顺序调用。首轮有界缓存未命中可重复条目，任务2再接磁盘候选去重。 */
public final class ContentAssembler {
    private final ContentWriteSession writer;
    private long nextId;
    private final Map<Key, RecordRef> entries = new LinkedHashMap<Key, RecordRef>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Key, RecordRef> entry) { return size() > 256; }
    };
    public ContentAssembler(ContentWriteSession writer) { this.writer = writer; }
    public RecordRef content(String identity, SemanticValue properties) throws IOException {
        Key key = new Key(identity, properties); RecordRef existing = entries.get(key);
        if (existing != null) return existing;
        RecordRef ref = new RecordRef(ContentRecord.ENTRY, nextId); nextId = Math.incrementExact(nextId);
        writer.append(new ContentRecord(ref, identity, properties)); entries.put(key, ref); return ref;
    }
    public RecordRef source(String sourceType, SemanticValue value) throws IOException {
        RecordRef ref = new RecordRef(ContentRecord.SOURCE, nextId); nextId = Math.incrementExact(nextId);
        writer.append(new ContentRecord(ref, sourceType, value)); return ref;
    }
    public void page(long x, long y, long z, RecordRef[] cells) throws IOException { writer.appendPage(x, y, z, cells); }
    public void finish() { entries.clear(); }
    private static final class Key {
        final String identity; final SemanticValue properties;
        Key(String identity, SemanticValue properties) { this.identity = identity; this.properties = properties; }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key key = (Key) other; return identity.equals(key.identity) && properties.equals(key.properties);
        }
        @Override public int hashCode() { return Objects.hash(identity, properties); }
    }
}
