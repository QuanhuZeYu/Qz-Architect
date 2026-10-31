package club.heiqi.qz_architect.core.storage;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;

public interface ContentWriteSession extends Closeable {

    /** 磁盘候选供有界缓存补查，复用以完整身份、属性名、类型和值相等为准。 */
    RecordRef findEntry(String identity, club.heiqi.qz_architect.core.content.SemanticValue properties)
        throws IOException;

    void append(ContentRecord record) throws IOException;

    RecordRef findComposite(String contract, String key) throws IOException;

    void beginComposite(String contract, String key, RecordRef ref, int maxParts) throws IOException;

    void appendCompositePart(RecordRef ref, club.heiqi.qz_architect.core.content.SemanticValue part) throws IOException;

    void appendAttachment(long x, long y, long z, ContentRecord record) throws IOException;

    void appendPage(long x, long y, long z, RecordRef[] cells) throws IOException;

    boolean acceptEntity(java.util.UUID source) throws IOException;

    void appendEntity(double x, double y, double z, ContentRecord record) throws IOException;

    /** 返回 null 表示已到响应边界；下次由同一后台继续。取消只停在完整记录/复制块边界。 */
    Path finish(long deadline, java.util.function.BooleanSupplier active) throws IOException;

    default long finishRevision() {
        return 0;
    }

    default String finishProgress() {
        return "";
    }

    default Path finish() throws IOException {
        Path result;
        do {
            result = finish(Long.MAX_VALUE, () -> true);
            if (Thread.currentThread()
                .isInterrupted()) throw new java.io.InterruptedIOException("本体封口已中断");
        } while (result == null);
        return result;
    }
}
