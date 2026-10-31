package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 来源桶游标跨片保留；元信息只筛选契约，唯一所需正文先准入再解码。 */
final class ConstructionSource {

    // 游标、位置引用与待解码记录编号随软期限返回保留，独立于正式正文和解释结果计账。
    private static final long STATE_BYTES = 192;
    private final BodyReader reader;
    private final ConstructionData.Target position;
    private final ConstructionData.Interpreter interpreter;
    private final String contract;
    private final BodyReader.AttachmentCursor cursor;
    private RecordRef pending;
    private ContentRecord source;
    private long sourceBytes, interpretationBytes;
    private boolean scanned;

    ConstructionSource(BodyReader reader, ConstructionData.Target position, ContentRecord record,
        ConstructionData.Interpreter interpreter) throws IOException {
        this.reader = reader;
        this.position = position;
        this.interpreter = interpreter;
        interpretationBytes = interpreter == null ? 0 : interpreter.interpretationBytes(record);
        if (interpretationBytes < 0) throw new IllegalStateException("内容解释预算不能为负");
        contract = interpreter == null ? null : interpreter.sourceContract(record);
        cursor = contract == null ? null : reader.attachments(position.x, position.y, position.z);
        scanned = cursor == null;
    }

    boolean advance(long deadline, long base, long available) throws IOException {
        ConstructionPreparation.admit(Math.addExact(base, retainedBytes()), available);
        while ((!scanned || pending != null) && System.nanoTime() < deadline) {
            if (pending != null) {
                long bytes = reader.recordMemoryBytes(pending);
                ConstructionPreparation.admit(Math.addExact(base,
                    Math.addExact(STATE_BYTES, Math.addExact(interpretationBytes, bytes))), available);
                source = reader.attachmentRecord(pending.id, position.x, position.y, position.z);
                sourceBytes = bytes;
                long projected = interpreter.interpretationBytes(source);
                if (projected < 0) throw new IllegalStateException("来源解释预算不能为负");
                interpretationBytes = Math.addExact(interpretationBytes, projected);
                ConstructionPreparation.admit(Math.addExact(base, retainedBytes()), available);
                pending = null;
            } else scanned = cursor.advanceReferences(1, (x, y, z, id) -> {
                RecordRef ref = new RecordRef(ContentRecord.ANNEX, id);
                if (!reader.recordHasContract(ref, contract)) return;
                if (source != null) throw new IOException("共同内容存在重复来源附件");
                pending = ref;
            });
        }
        return scanned && pending == null;
    }

    long retainedBytes() {
        return Math.addExact(STATE_BYTES, Math.addExact(sourceBytes, interpretationBytes));
    }

    long interpretationBytes() {
        return interpretationBytes;
    }

    ContentRecord content() {
        if (!scanned || pending != null) throw new IllegalStateException("来源准备尚未完成");
        return source;
    }
}
