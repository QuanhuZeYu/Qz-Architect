package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 单格解释沿正式逐条预算准入；附件先查元信息，正文、来源与解释共同占有界额度。 */
final class ClientTargetReader {

    private static final long BYTES = 16L * 1024 * 1024;
    private static final int ATTACHMENTS = 64, INDEX_ROWS = 4096;

    static final class CapacityGap extends IOException {
        private static final long serialVersionUID = 1L;
        CapacityGap(String message) { super(message); }
    }

    private ClientTargetReader() {}

    static ConstructionData.Interpretation explain(ContentReader reader, InstanceFacts facts, PreviewPart.Key cell,
        ForgeBlockContent host, BooleanSupplier active) throws IOException {
        check(active);
        RecordRef ref = reader.cellReference(cell.x, cell.y, cell.z);
        long recordBytes = reader.recordMemoryBytes(ref);
        admit(recordBytes);
        ContentRecord record = reader.record(ref);
        if (ContentRecord.COMPOSITE.equals(record.ref.partition)) return null;
        ConstructionData.Interpreter interpreter = host.semantics();
        final long rootDeclared = interpreter.interpretationBytes(record);
        long declared = rootDeclared;
        if (declared < 0) throw new IllegalStateException("辅助目标解释预算不能为负");
        admit(Math.addExact(recordBytes, declared));
        String contract = interpreter.sourceContract(record);
        ContentRecord source = null;
        if (contract != null) {
            if (!(reader instanceof BodyReader)) throw new CapacityGap("来源读取器未提供附件元信息准入");
            BodyReader body = (BodyReader) reader;
            ArrayList<RecordRef> refs = new ArrayList<>();
            long[] sourceBytes = { 0 };
            boolean complete = body.attachments(cell.x, cell.y, cell.z).advanceReferences(INDEX_ROWS, (x, y, z, id) -> {
                check(active);
                if (refs.size() == ATTACHMENTS) throw new CapacityGap("当前格附件数量超过辅助工作集");
                RecordRef annex = new RecordRef(ContentRecord.ANNEX, id);
                sourceBytes[0] = Math.addExact(sourceBytes[0], reader.recordMemoryBytes(annex));
                admit(Math.addExact(recordBytes, Math.addExact(rootDeclared, sourceBytes[0])));
                refs.add(annex);
            });
            if (!complete) throw new CapacityGap("当前格附件索引访问达到辅助预算");
            long projected = 0;
            for (RecordRef annex : refs) {
                check(active);
                ContentRecord attachment = body.attachmentRecord(annex.id, cell.x, cell.y, cell.z);
                if (!contract.equals(attachment.contract)) continue;
                if (source != null) throw new IOException("共同内容存在重复来源附件");
                long bytes = interpreter.interpretationBytes(attachment);
                if (bytes < 0) throw new IllegalStateException("辅助来源解释预算不能为负");
                projected = Math.addExact(projected, bytes);
                admit(Math.addExact(recordBytes, Math.addExact(sourceBytes[0], Math.addExact(declared, projected))));
                source = attachment;
            }
            declared = Math.addExact(declared, projected);
        }
        check(active);
        ConstructionData.Interpretation result = interpreter.interpret(record, source, facts.transform);
        if (result.memoryBytes() > declared) throw new IllegalStateException(
            "辅助目标解释超过逐条声明预算 blueprint=" + facts.content + " cell=" + cell + " contract=" + record.contract);
        return result;
    }

    private static void admit(long bytes) throws CapacityGap {
        if (bytes > BYTES) throw new CapacityGap("目标正文、附件和语义解释超过辅助工作集");
    }

    private static void check(BooleanSupplier active) {
        if (!active.getAsBoolean()) throw new CancellationException();
    }
}
