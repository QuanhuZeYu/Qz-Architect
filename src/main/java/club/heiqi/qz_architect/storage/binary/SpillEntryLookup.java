package club.heiqi.qz_architect.storage.binary;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;

/**
 * 写入会话私有的磁盘候选表，桶头与候选正文落盘。
 * 摘要筛选候选，完整身份和带类型值确认相等；同桶候选线性扫描。
 */
final class SpillEntryLookup implements Closeable {

    private static final int BUCKETS = 65536;
    private final RandomAccessFile heads, candidates;
    private final ByteBuffer metadata = ByteBuffer.allocate(Long.BYTES * 2 + 32);

    SpillEntryLookup(Path directory) throws IOException {
        RandomAccessFile h = null, c = null;
        try {
            h = new RandomAccessFile(
                directory.resolve("entry-heads.tmp")
                    .toFile(),
                "rw");
            c = new RandomAccessFile(
                directory.resolve("entry-candidates.tmp")
                    .toFile(),
                "rw");
            h.setLength(0);
            h.setLength(BUCKETS * 8L);
            c.setLength(0);
        } catch (IOException | RuntimeException failure) {
            if (h != null) try {
                h.close();
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
            if (c != null) try {
                c.close();
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
            throw failure;
        }
        heads = h;
        candidates = c;
    }

    private static byte[] digest(String identity, SemanticValue value) throws IOException {
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        OutputStream sink = new OutputStream() {

            @Override
            public void write(int value) {}

            @Override
            public void write(byte[] bytes, int offset, int length) {}
        };
        DataOutputStream out = new DataOutputStream(new DigestOutputStream(sink, hash));
        ValueCodec.writeText(out, identity);
        ValueCodec.write(out, value);
        return hash.digest();
    }

    private static long bucket(byte[] digest) {
        return (((digest[0] & 255) << 8) | (digest[1] & 255)) * 8L;
    }

    RecordRef find(String identity, SemanticValue value) throws IOException {
        byte[] wanted = digest(identity, value), found = new byte[wanted.length];
        heads.seek(bucket(wanted));
        heads.readFully(metadata.array(), 0, Long.BYTES);
        long link = metadata.getLong(0);
        while (link != 0) {
            candidates.seek(link - 1);
            candidates.readFully(metadata.array());
            metadata.clear();
            long next = metadata.getLong();
            metadata.get(found);
            long id = metadata.getLong();
            if (Arrays.equals(wanted, found)) {
                String candidateIdentity = ValueCodec.readText(candidates);
                SemanticValue candidateValue = ValueCodec.read(candidates);
                if (identity.equals(candidateIdentity) && value.equals(candidateValue))
                    return new RecordRef(ContentRecord.ENTRY, id);
            }
            link = next;
        }
        return null;
    }

    void append(ContentRecord record) throws IOException {
        byte[] hash = digest(record.contract, record.value);
        long bucket = bucket(hash);
        heads.seek(bucket);
        heads.readFully(metadata.array(), 0, Long.BYTES);
        long previous = metadata.getLong(0);
        long offset = candidates.length();
        // 候选正文先打包，再整段写入文件，合并数值字段的系统调用。
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(bytes);
        data.writeLong(previous);
        data.write(hash);
        data.writeLong(record.ref.id);
        ValueCodec.writeText(data, record.contract);
        ValueCodec.write(data, record.value);
        candidates.seek(offset);
        candidates.write(bytes.toByteArray());
        metadata.putLong(0, offset + 1);
        heads.seek(bucket);
        heads.write(metadata.array(), 0, Long.BYTES);
    }

    @Override
    public void close() throws IOException {
        try {
            heads.close();
        } finally {
            candidates.close();
        }
    }
}
