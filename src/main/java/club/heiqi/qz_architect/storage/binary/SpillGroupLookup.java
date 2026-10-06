package club.heiqi.qz_architect.storage.binary;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 适配器提供明确组合 key；格位先引用稳定对象，实际组成逐批落盘，收尾仅驻留一个组合。
 * 不读取世界或解释 metadata，不补出 key 暗示但未实际采集的组成。 */
final class SpillGroupLookup implements Closeable {
    private static final int BUCKETS = 4096;
    private final RandomAccessFile heads, groups, ids, parts;
    SpillGroupLookup(Path directory) throws IOException {
        RandomAccessFile[] files = new RandomAccessFile[4];
        try {
            String[] names = { "group-heads.tmp", "groups.tmp", "group-ids.tmp", "group-parts.tmp" };
            for (int i = 0; i < files.length; i++) { files[i] = new RandomAccessFile(directory.resolve(names[i]).toFile(), "rw"); files[i].setLength(0); }
            files[0].setLength(BUCKETS * 8L);
        } catch (IOException | RuntimeException failure) {
            for (RandomAccessFile file : files) if (file != null) try { file.close(); } catch (IOException e) { failure.addSuppressed(e); }
            throw failure;
        }
        heads=files[0]; groups=files[1]; ids=files[2]; parts=files[3];
    }
    private static long bucket(String contract, String key) { return ((31 * contract.hashCode() + key.hashCode()) & (BUCKETS - 1)) * 8L; }
    RecordRef find(String contract, String key) throws IOException {
        heads.seek(bucket(contract, key)); long link = heads.readLong();
        while (link != 0) {
            groups.seek(link - 1); long next = groups.readLong(); groups.readLong(); groups.readInt(); groups.readInt(); long id = groups.readLong();
            String c = ValueCodec.readText(groups), k = ValueCodec.readText(groups);
            if (contract.equals(c) && key.equals(k)) return new RecordRef(ContentRecord.COMPOSITE, id);
            link = next;
        }
        return null;
    }
    void begin(String contract, String key, RecordRef ref, int maxParts) throws IOException {
        if (maxParts <= 0 || maxParts > 64) throw new IllegalArgumentException("组合必须声明有界实际组成数量");
        long bucket = bucket(contract, key); heads.seek(bucket); long previous = heads.readLong(); long offset = groups.length();
        groups.seek(offset); groups.writeLong(previous); groups.writeLong(0); groups.writeInt(0); groups.writeInt(maxParts);
        groups.writeLong(ref.id); ValueCodec.writeText(groups, contract); ValueCodec.writeText(groups, key);
        heads.seek(bucket); heads.writeLong(offset + 1);
        ids.seek(Math.multiplyExact(ref.id, 8L)); ids.writeLong(offset + 1);
    }
    void part(RecordRef ref, SemanticValue value) throws IOException {
        long idOffset = Math.multiplyExact(ref.id, 8L);
        if (!ref.partition.equals(ContentRecord.COMPOSITE) || idOffset > ids.length() - 8) throw new IOException("组合引用不存在");
        ids.seek(idOffset); long link = ids.readLong(); if (link == 0) throw new IOException("组合引用不存在");
        groups.seek(link - 1 + 8); long previous = groups.readLong(); int count = groups.readInt(), maximum = groups.readInt();
        if (count >= maximum) throw new IOException("实际组成超过专用适配声明数量");
        long offset = parts.length(); parts.seek(offset); parts.writeLong(previous); ValueCodec.write(parts, value);
        groups.seek(link - 1 + 8); groups.writeLong(offset + 1); groups.writeInt(count + 1);
    }
    interface Consumer { void accept(ContentRecord record) throws IOException; }
    void finish(Consumer receiver) throws IOException {
        long cursor = 0;
        while (cursor < groups.length()) {
            groups.seek(cursor); groups.readLong(); long part = groups.readLong(); int count = groups.readInt(); groups.readInt(); long id = groups.readLong();
            String contract = ValueCodec.readText(groups); ValueCodec.readText(groups); cursor = groups.getFilePointer();
            ArrayList<SemanticValue> values = new ArrayList<>();
            while (part != 0) { parts.seek(part - 1); part = parts.readLong(); values.add(ValueCodec.read(parts)); }
            if (count == 0 || values.size() != count) throw new IOException("组合实际组成未齐备");
            Collections.reverse(values);
            receiver.accept(new ContentRecord(new RecordRef(ContentRecord.COMPOSITE, id), contract,
                SemanticValue.properties(SemanticValue.property("parts", SemanticValue.list(values)))));
        }
    }
    @Override public void close() throws IOException {
        IOException failure = null;
        for (RandomAccessFile file : new RandomAccessFile[] { heads, groups, ids, parts }) try { file.close(); }
        catch (IOException e) { if (failure == null) failure=e; else failure.addSuppressed(e); }
        if (failure != null) throw failure;
    }
}
