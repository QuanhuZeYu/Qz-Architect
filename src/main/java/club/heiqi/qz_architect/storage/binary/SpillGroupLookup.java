package club.heiqi.qz_architect.storage.binary;

import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;

/**
 * 适配器提供明确组合 key；格位先引用稳定对象，实际组成逐批落盘，收尾仅驻留一个组合。
 * key 由适配器解释，组合成员来自实际采集的格位。
 */
final class SpillGroupLookup implements Closeable {

    private static final int BUCKETS = 4096;
    private final RandomAccessFile heads, groups, ids, parts;

    SpillGroupLookup(Path directory) throws IOException {
        RandomAccessFile[] files = new RandomAccessFile[4];
        try {
            String[] names = { "group-heads.tmp", "groups.tmp", "group-ids.tmp", "group-parts.tmp" };
            for (int i = 0; i < files.length; i++) {
                files[i] = new RandomAccessFile(
                    directory.resolve(names[i])
                        .toFile(),
                    "rw");
                files[i].setLength(0);
            }
            files[0].setLength(BUCKETS * 8L);
        } catch (IOException | RuntimeException failure) {
            for (RandomAccessFile file : files) if (file != null) try {
                file.close();
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
            throw failure;
        }
        heads = files[0];
        groups = files[1];
        ids = files[2];
        parts = files[3];
    }

    private static long bucket(String contract, String key) {
        return ((31 * contract.hashCode() + key.hashCode()) & (BUCKETS - 1)) * 8L;
    }

    RecordRef find(String contract, String key) throws IOException {
        heads.seek(bucket(contract, key));
        long link = heads.readLong();
        while (link != 0) {
            groups.seek(link - 1);
            long next = groups.readLong();
            groups.readLong();
            groups.readInt();
            groups.readInt();
            long id = groups.readLong();
            groups.readLong();
            String c = ValueCodec.readText(groups), k = ValueCodec.readText(groups);
            if (contract.equals(c) && key.equals(k)) return new RecordRef(ContentRecord.COMPOSITE, id);
            link = next;
        }
        return null;
    }

    void begin(String contract, String key, RecordRef ref, int maxParts) throws IOException {
        if (maxParts <= 0) throw new IllegalArgumentException("组合必须声明正数实际组成上限");
        long bucket = bucket(contract, key);
        heads.seek(bucket);
        long previous = heads.readLong();
        long offset = groups.length();
        groups.seek(offset);
        groups.writeLong(previous);
        groups.writeLong(0);
        groups.writeInt(0);
        groups.writeInt(maxParts);
        groups.writeLong(ref.id);
        groups.writeLong(compositeHeaderBytes(ref, contract));
        ValueCodec.writeText(groups, contract);
        ValueCodec.writeText(groups, key);
        heads.seek(bucket);
        heads.writeLong(offset + 1);
        ids.seek(Math.multiplyExact(ref.id, 8L));
        ids.writeLong(offset + 1);
    }

    void part(RecordRef ref, SemanticValue value) throws IOException {
        long idOffset = Math.multiplyExact(ref.id, 8L);
        if (!ref.partition.equals(ContentRecord.COMPOSITE) || idOffset > ids.length() - 8)
            throw new IOException("组合引用不存在");
        ids.seek(idOffset);
        long link = ids.readLong();
        if (link == 0) throw new IOException("组合引用不存在");
        groups.seek(link - 1 + 8);
        long previous = groups.readLong();
        int count = groups.readInt(), maximum = groups.readInt();
        if (count >= maximum) throw new IOException("实际组成超过专用适配声明数量");
        groups.readLong();
        long encoded = groups.readLong();
        LimitedSize size = new LimitedSize(ValueCodec.MAX_BYTES - encoded);
        ValueCodec.write(new DataOutputStream(size), value);
        long offset = parts.length();
        parts.seek(offset);
        parts.writeLong(previous);
        ValueCodec.write(parts, value);
        groups.seek(link - 1 + 8);
        groups.writeLong(offset + 1);
        groups.writeInt(count + 1);
        groups.seek(link - 1 + 32);
        groups.writeLong(Math.addExact(encoded, size.size));
    }

    private static long compositeHeaderBytes(RecordRef ref, String contract) throws IOException {
        LimitedSize size = new LimitedSize(ValueCodec.MAX_BYTES);
        DataOutputStream data = new DataOutputStream(size);
        BodyWriter.writeRef(data, ref);
        ValueCodec.writeText(data, contract);
        ValueCodec.write(
            data,
            SemanticValue.properties(SemanticValue.property("parts", SemanticValue.list(Collections.emptyList()))));
        return size.size;
    }

    private static final class LimitedSize extends java.io.OutputStream {

        private final long limit;
        private long size;

        LimitedSize(long limit) throws IOException {
            if (limit < 0) throw new IOException("组合正文超过单记录字节上限");
            this.limit = limit;
        }

        private void add(int count) throws IOException {
            if (count > limit - size) throw new IOException("组合正文超过单记录字节上限");
            size += count;
        }

        @Override
        public void write(int value) throws IOException {
            add(1);
        }

        @Override
        public void write(byte[] bytes, int offset, int count) throws IOException {
            add(count);
        }
    }

    interface Consumer {

        void accept(ContentRecord record) throws IOException;
    }

    private long finishCursor, finishedGroups, finishingNext, finishingId, finishingPart;
    private int finishingCount;
    private String finishingContract;
    private ArrayList<SemanticValue> finishingValues;

    long finishedGroups() {
        return finishedGroups;
    }

    boolean finish(Consumer receiver, long deadline, java.util.function.BooleanSupplier active) throws IOException {
        boolean attempted = false;
        while (finishCursor < groups.length()) {
            if (!active.getAsBoolean() || Thread.currentThread()
                .isInterrupted() || (attempted && System.nanoTime() >= deadline)) return false;
            attempted = true;
            if (finishingValues == null) {
                groups.seek(finishCursor);
                groups.readLong();
                finishingPart = groups.readLong();
                finishingCount = groups.readInt();
                groups.readInt();
                finishingId = groups.readLong();
                long encoded = groups.readLong();
                if (encoded > ValueCodec.MAX_BYTES) throw new IOException("组合正文超过单记录字节上限");
                finishingContract = ValueCodec.readText(groups);
                ValueCodec.readText(groups);
                finishingNext = groups.getFilePointer();
                finishingValues = new ArrayList<>();
            }
            if (finishingPart != 0) {
                parts.seek(finishingPart - 1);
                finishingPart = parts.readLong();
                finishingValues.add(ValueCodec.read(parts));
                if (finishingValues.size() > finishingCount) throw new IOException("组合成员链数量错误");
                continue;
            }
            if (finishingCount == 0 || finishingValues.size() != finishingCount) throw new IOException("组合实际组成未齐备");
            Collections.reverse(finishingValues);
            receiver.accept(
                new ContentRecord(
                    new RecordRef(ContentRecord.COMPOSITE, finishingId),
                    finishingContract,
                    SemanticValue.properties(SemanticValue.property("parts", SemanticValue.list(finishingValues)))));
            finishingValues = null;
            finishingContract = null;
            finishCursor = finishingNext;
            finishedGroups++;
        }
        return true;
    }

    @Override
    public void close() throws IOException {
        finishingValues = null;
        finishingContract = null;
        IOException failure = null;
        for (RandomAccessFile file : new RandomAccessFile[] { heads, groups, ids, parts }) try {
            file.close();
        } catch (IOException e) {
            if (failure == null) failure = e;
            else failure.addSuppressed(e);
        }
        if (failure != null) throw failure;
    }
}
