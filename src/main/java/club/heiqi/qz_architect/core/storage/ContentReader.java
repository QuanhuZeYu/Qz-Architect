package club.heiqi.qz_architect.core.storage;

import java.io.Closeable;
import java.io.IOException;

import club.heiqi.qz_architect.core.content.ContentRecord;

public interface ContentReader extends Closeable {

    long sizeX();

    long sizeY();

    long sizeZ();

    ContentRecord record(club.heiqi.qz_architect.core.content.RecordRef ref) throws IOException;

    /** 生产文件实现必须仅查帧元信息；默认供已在内存中的读取器估计保留值。 */
    default long recordMemoryBytes(club.heiqi.qz_architect.core.content.RecordRef ref) throws IOException {
        ContentRecord value = record(ref);
        return Math.addExact(
            256L + value.contract.length() * 2L + value.ref.partition.length() * 2L,
            value.value.memoryBytes());
    }

    /** 只查询实际空间引用；存储实现可覆写以避免解码正文或递归组合。 */
    default club.heiqi.qz_architect.core.content.RecordRef cellReference(long x, long y, long z) throws IOException {
        final club.heiqi.qz_architect.core.content.RecordRef[] found = { null };
        readCells(x, y, z, x, y, z, (cx, cy, cz, record) -> {
            if (found[0] != null) throw new IOException("单格查询返回重复内容");
            found[0] = record.ref;
        });
        if (found[0] == null) throw new IOException("单格查询没有空间引用");
        return found[0];
    }

    void readAttachments(long x, long y, long z, RecordConsumer receiver) throws IOException;

    /** 按小数位置半开范围查询，实体桶尺寸由本体描述独立提供。 */
    void readEntities(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
        RecordConsumer receiver) throws IOException;

    /**
     * true 表示查询完整；false 表示回调停止或达到数量、索引访问上限，剩余情况保持未知。
     * 单条记录受本体值编码大小限制；接收者在回调内提取小型资料，未知原始正文的使用范围限定为本次回调。
     */
    boolean readEntitiesUntil(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
        long maxResults, long maxVisitedRows, EntityConsumer receiver) throws IOException;

    interface EntityConsumer {

        boolean accept(ContentRecord record) throws IOException;
    }

    interface RecordConsumer {

        void accept(ContentRecord record) throws IOException;
    }

    void readCells(long minX, long minY, long minZ, long maxX, long maxY, long maxZ, CellConsumer receiver)
        throws IOException;

    interface CellConsumer {

        void accept(long x, long y, long z, ContentRecord content) throws IOException;
    }
}
