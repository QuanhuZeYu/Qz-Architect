package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;

import club.heiqi.qz_architect.core.construction.ConstructionSliceSpool;
import club.heiqi.qz_architect.core.construction.ConstructionUnits;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/**
 * 首次访问某格位时只整理其哈希桶；每桶全会话只读一次，已分组引用落盘复用。
 * 首个所需桶完成即可恢复该格位，不再等待全图附件。正文仍按格位解码。
 */
final class ForgeConstructionAttachments implements AutoCloseable {

    private final InstanceFacts facts;
    private final BodyReader reader;
    private final Runnable check;
    private final long cells;
    private final ConstructionSliceSpool groups;
    private final Path dataPath, indexPath;
    private final BitSet indexed = new BitSet();
    private BodyReader.AttachmentBucketCursor indexing;
    private int currentBucket = -1;
    private long indexedRows, opened, reads, payloads;

    ForgeConstructionAttachments(InstanceFacts facts, BodyReader reader, Path directory, Runnable check)
        throws IOException {
        this.facts = facts;
        this.reader = reader;
        this.check = check;
        cells = Math.multiplyExact(Math.multiplyExact(reader.sizeX(), reader.sizeY()), reader.sizeZ());
        dataPath = directory.resolve("attachment-groups.tmp");
        indexPath = directory.resolve("attachment-groups-index.tmp");
        ConstructionSliceSpool created = null;
        try {
            created = reader.attachmentCount() == 0 ? null
                : new ConstructionSliceSpool(dataPath, indexPath, cells, Long.BYTES, check);
        } catch (IOException | RuntimeException error) {
            try {
                Files.deleteIfExists(dataPath);
                Files.deleteIfExists(indexPath);
            } catch (IOException close) {
                error.addSuppressed(close);
            }
            throw error;
        }
        groups = created;
    }

    private long cell(long x, long y, long z) {
        return Math
            .addExact(x, Math.multiplyExact(reader.sizeX(), Math.addExact(z, Math.multiplyExact(reader.sizeZ(), y))));
    }

    private void index(long x, long y, long z, long recordId) throws IOException {
        indexedRows = Math.incrementExact(indexedRows);
        byte[] encoded = java.nio.ByteBuffer.allocate(Long.BYTES)
            .putLong(recordId)
            .array();
        try {
            groups.append(cell(x, y, z), encoded);
        } catch (IOException error) {
            throw new java.io.UncheckedIOException("附件分组写入失败", error);
        }
    }

    private boolean prepare(long x, long y, long z, long deadline) throws IOException {
        check.run();
        if (groups == null) return true;
        int bucket = reader.attachmentBucket(x, y, z);
        if (indexed.get(bucket)) return true;
        if (indexing == null) {
            currentBucket = bucket;
            indexing = reader.attachmentBucket(bucket);
        }
        if (currentBucket != bucket) throw new IllegalStateException("附件桶尚未完成就切换格位");
        while (System.nanoTime() < deadline) {
            check.run();
            boolean done;
            done = indexing.advance(1, this::index);
            if (done) {
                if (!groups.flush(deadline)) return false;
                indexed.set(bucket);
                indexing = null;
                currentBucket = -1;
                return true;
            }
        }
        return false;
    }

    Unit open(ConstructionUnits.Unit bounds) {
        check.run();
        opened++;
        return new Unit(bounds);
    }

    final class Unit implements AutoCloseable {

        final ConstructionUnits.Unit bounds;
        private boolean closed, selected;
        private long readingCell = -1, estimateCell = -1, estimateBytes;
        private boolean estimated;

        Unit(ConstructionUnits.Unit bounds) {
            this.bounds = bounds;
        }

        long memoryBytes(long[] point, long deadline) throws IOException {
            long[] at = facts.transform.inverseCell(point[0], point[1], point[2]);
            if (!prepare(at[0], at[1], at[2], deadline)) return -1;
            if (groups == null) return 0;
            long key = cell(at[0], at[1], at[2]);
            if (estimateCell != key) {
                groups.selectLive(key);
                estimateCell = key;
                estimateBytes = 0;
                estimated = false;
            }
            if (estimated) return estimateBytes;
            while (System.nanoTime() < deadline) {
                check.run();
                if (groups.nextLength() < 0) {
                    estimated = true;
                    return estimateBytes;
                }
                long id = java.nio.ByteBuffer.wrap(groups.read())
                    .getLong();
                estimateBytes = Math
                    .addExact(estimateBytes, reader.recordMemoryBytes(new RecordRef(ContentRecord.ANNEX, id)));
            }
            return -1;
        }

        boolean read(long[] point, ForgeCreativeRestoreContent.Attachments target, long deadline) throws IOException {
            if (closed) throw new IOException("附件单元已关闭");
            long[] at = facts.transform.inverseCell(point[0], point[1], point[2]);
            if (!prepare(at[0], at[1], at[2], deadline)) return false;
            if (groups == null) return true;
            long key = cell(at[0], at[1], at[2]);
            if (!selected) {
                groups.selectLive(key);
                selected = true;
                readingCell = key;
                reads++;
            }
            if (readingCell != key) throw new IllegalStateException("格位附件尚未读完就切换位置");
            while (System.nanoTime() < deadline) {
                check.run();
                if (groups.nextLength() < 0) {
                    selected = false;
                    readingCell = -1;
                    return true;
                }
                byte[] payload = groups.read();
                long id = java.nio.ByteBuffer.wrap(payload)
                    .getLong();
                target.accept(reader.attachmentRecord(id, at[0], at[1], at[2]));
                payloads++;
            }
            return false;
        }

        void restartRead() {
            selected = false;
            readingCell = -1;
        }

        @Override
        public void close() throws IOException {
            closed = true;
        }
    }

    String diagnostic() {
        return "attachmentIndexedBuckets=" + indexed.cardinality()
            + " attachmentIndexRows="
            + indexedRows
            + "/"
            + reader.attachmentCount()
            + " attachmentUnits="
            + opened
            + " attachmentCellReads="
            + reads
            + " attachmentPayloads="
            + payloads;
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        try {
            if (groups != null) groups.close();
        } catch (IOException error) {
            failure = error;
        }
        for (Path path : new Path[] { dataPath, indexPath }) try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        if (failure != null) throw failure;
    }
}
