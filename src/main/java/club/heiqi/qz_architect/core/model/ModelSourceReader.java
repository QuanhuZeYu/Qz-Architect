package club.heiqi.qz_architect.core.model;

import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.construction.ConstructionSliceSpool;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.content.ContentComponent;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.BodyWriter;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 单张卡的读取会话。预览只读空间页；发布需要附件时才按桶建立格位索引。 */
final class ModelSourceReader implements Closeable {

    private final BodyReader body;
    private final BooleanSupplier active;
    private final Bounds bounds;
    private final BitSet indexed = new BitSet();
    private ConstructionSliceSpool groups;
    private Path directory;

    ModelSourceReader(Path path, ModelCard card, BooleanSupplier active) throws IOException {
        this.active = active;
        bounds = new Bounds(0, 0, 0, card.sizeX - 1, card.sizeY - 1, card.sizeZ - 1);
        body = PngCardReader.openBody(path, card.identity, active, 256);
        try {
            checkSize(card);
            if (body.entityCount() != 0) {
                throw new IOException("蓝图实例包含无法按格位裁剪的实体：" + card.name);
            }
        } catch (IOException failure) {
            try {
                body.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    void checkSize(ModelCard card) throws IOException {
        if (body.sizeX() != card.sizeX || body.sizeY() != card.sizeY || body.sizeZ() != card.sizeZ) {
            throw new IOException("蓝图实例尺寸与来源不符：" + card.name);
        }
    }

    void cells(ContentReader.CellConsumer receiver) throws IOException {
        body.readCells(0, 0, 0, bounds.maxX, bounds.maxY, bounds.maxZ, receiver);
    }

    ContentRecord cell(int x, int y, int z) throws IOException {
        if (!bounds.contains(x, y, z)) {
            throw new IOException("蓝图实例源格位越界");
        }
        return body.record(body.cellReference(x, y, z));
    }

    ContentRecord member(ContentComponent part) throws IOException {
        return body.record(part.ref);
    }

    void checkOwner(ContentRecord root, ContentComponent part) throws IOException {
        if (part.x < 0 || part.y < 0 || part.z < 0 || part.x >= body.sizeX() || part.y >= body.sizeY()
            || part.z >= body.sizeZ() || !root.ref.equals(body.cellReference(part.x, part.y, part.z))) {
            throw new IOException("组成成员不属于对应格位：" + root.ref);
        }
    }

    Interpretation interpret(ContentSemantics semantics, ContentRecord peer, int x, int y, int z,
        SpatialTransform transform) throws IOException {
        return ConstructionTargets.interpret(body, x, y, z, peer, semantics, transform);
    }

    void attachments(Voxel voxel, ContentReader.RecordConsumer receiver) throws IOException {
        if (body.attachmentCount() == 0) {
            return;
        }
        int x = voxel.x, y = voxel.y, z = voxel.z;
        if (body.attachmentCount() <= BodyWriter.SPATIAL_BUCKETS) {
            body.readAttachments(x, y, z, receiver);
            return;
        }
        // 大卡每格都有来源备份。逐格重扫哈希冲突链会退化为平方开销。
        try {
            prepare(body.attachmentBucket(x, y, z));
            groups.selectLive(bounds.index(x, y, z));
            while (groups.nextLength() >= 0) {
                long id = ByteBuffer.wrap(groups.read()).getLong();
                receiver.accept(body.attachmentRecord(id, x, y, z));
            }
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    private void prepare(int bucket) throws IOException {
        if (indexed.get(bucket)) {
            return;
        }
        if (groups == null) {
            directory = Files.createTempDirectory("qz-model-source-");
            groups = new ConstructionSliceSpool(directory.resolve("rows"), directory.resolve("index"),
                bounds.volume(), Long.BYTES, () -> {
                    if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                        throw new UncheckedIOException(new IOException("建模读取已取消"));
                    }
                });
        }
        BodyReader.AttachmentBucketCursor cursor = body.attachmentBucket(bucket);
        cursor.advance(Long.MAX_VALUE, (x, y, z, id) -> {
            long cell = bounds.index(Math.toIntExact(x), Math.toIntExact(y), Math.toIntExact(z));
            groups.append(cell, ByteBuffer.allocate(Long.BYTES).putLong(id).array());
        });
        groups.flush();
        indexed.set(bucket);
    }

    @Override
    public void close() throws IOException {
        // 按打开顺序的逆序释放；构造索引中断时同样删除已创建的文件。
        if (directory == null) {
            body.close();
            return;
        }
        try (BodyReader reader = body;
            Closeable folder = () -> Files.deleteIfExists(directory);
            Closeable rows = () -> Files.deleteIfExists(directory.resolve("rows"));
            Closeable index = () -> Files.deleteIfExists(directory.resolve("index"));
            ConstructionSliceSpool spool = groups) {
            indexed.clear();
        }
    }
}
