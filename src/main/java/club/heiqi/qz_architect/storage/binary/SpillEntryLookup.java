package club.heiqi.qz_architect.storage.binary;

import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 写入会话私有的磁盘候选表；固定桶头也在磁盘，不随条目数增长 heap。
 * 摘要仅筛选候选，最终解码完整身份和带类型值确认相等，不复用来源实例资料。
 * 首个增量采用固定桶链，极端同桶会线性扫描；分批排序/合并索引留后续，正式本体格式不受影响。 */
final class SpillEntryLookup implements Closeable {
    private static final int BUCKETS = 65536;
    private final RandomAccessFile heads, candidates;
    SpillEntryLookup(Path directory) throws IOException {
        RandomAccessFile h = null, c = null;
        try {
            h = new RandomAccessFile(directory.resolve("entry-heads.tmp").toFile(), "rw");
            c = new RandomAccessFile(directory.resolve("entry-candidates.tmp").toFile(), "rw");
            h.setLength(0); h.setLength(BUCKETS * 8L); c.setLength(0);
        } catch (IOException | RuntimeException failure) {
            if (h != null) try { h.close(); } catch (IOException e) { failure.addSuppressed(e); }
            if (c != null) try { c.close(); } catch (IOException e) { failure.addSuppressed(e); }
            throw failure;
        }
        heads = h; candidates = c;
    }
    private static byte[] digest(String identity, SemanticValue value) throws IOException {
        MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        OutputStream sink = new OutputStream() {
            @Override public void write(int value) {}
            @Override public void write(byte[] bytes, int offset, int length) {}
        };
        DataOutputStream out = new DataOutputStream(new DigestOutputStream(sink, hash));
        ValueCodec.writeText(out, identity); ValueCodec.write(out, value); return hash.digest();
    }
    private static long bucket(byte[] digest) { return (((digest[0] & 255) << 8) | (digest[1] & 255)) * 8L; }
    RecordRef find(String identity, SemanticValue value) throws IOException {
        byte[] wanted = digest(identity, value), found = new byte[wanted.length];
        heads.seek(bucket(wanted)); long link = heads.readLong();
        while (link != 0) {
            candidates.seek(link - 1); long next = candidates.readLong(); candidates.readFully(found); long id = candidates.readLong();
            if (Arrays.equals(wanted, found)) {
                String candidateIdentity = ValueCodec.readText(candidates); SemanticValue candidateValue = ValueCodec.read(candidates);
                if (identity.equals(candidateIdentity) && value.equals(candidateValue)) return new RecordRef(ContentRecord.ENTRY, id);
            }
            link = next;
        }
        return null;
    }
    void append(ContentRecord record) throws IOException {
        byte[] hash = digest(record.contract, record.value); long bucket = bucket(hash);
        heads.seek(bucket); long previous = heads.readLong(); long offset = candidates.length(); candidates.seek(offset);
        candidates.writeLong(previous); candidates.write(hash); candidates.writeLong(record.ref.id);
        ValueCodec.writeText(candidates, record.contract); ValueCodec.write(candidates, record.value);
        heads.seek(bucket); heads.writeLong(offset + 1);
    }
    @Override public void close() throws IOException { try { heads.close(); } finally { candidates.close(); } }
}
