package club.heiqi.qz_architect.core.storage;

import java.io.Closeable;
import java.io.IOException;
import club.heiqi.qz_architect.core.content.ContentRecord;

public interface ContentReader extends Closeable {
    long sizeX();
    long sizeY();
    long sizeZ();
    ContentRecord record(club.heiqi.qz_architect.core.content.RecordRef ref) throws IOException;
    void readAttachments(long x, long y, long z, RecordConsumer receiver) throws IOException;
    /** 小数位置半开范围；桶尺寸由本体描述提供，与空间页无关。 */
    void readEntities(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, RecordConsumer receiver) throws IOException;
    /** true表示查询完整；false表示回调停止或触及数量/索引访问上限，不额外读取下一条判断剩余。
     * 单条记录仍受本体值编码大小限制，接收者应即时提取小型资料，不保留未知原始正文。 */
    boolean readEntitiesUntil(double minX,double minY,double minZ,double maxX,double maxY,double maxZ,
        long maxResults,long maxVisitedRows,EntityConsumer receiver) throws IOException;
    interface EntityConsumer { boolean accept(ContentRecord record) throws IOException; }
    interface RecordConsumer { void accept(ContentRecord record) throws IOException; }
    void readCells(long minX, long minY, long minZ, long maxX, long maxY, long maxZ, CellConsumer receiver) throws IOException;
    interface CellConsumer {
        void accept(long x, long y, long z, ContentRecord content) throws IOException;
    }
}
