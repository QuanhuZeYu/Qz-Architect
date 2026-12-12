package club.heiqi.qz_architect.storage.material;

import java.io.IOException;
import java.util.Collections;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 附件按引用、正文、正式投影和材料结果续行；每次重操作均先取得当前工作集额度。 */
final class MaterialDemandAttachments {

    private static final long STATE_BYTES = 128L * 1024;
    private BodyReader.AttachmentScanCursor cursor;
    private RecordRef ref;
    private long x, y, z;
    private ContentRecord record;
    private Unit unit;
    private Resolution full;
    private long bytes;

    private final MaterialDemandResolver.Snapshot resolver;
    private final MaterialDemandResolver.Selection selection;
    private final java.util.function.Predicate<String> verify = this::acceptsEmpty;

    MaterialDemandAttachments(MaterialDemandResolver.Snapshot resolver, MaterialDemandResolver.Selection selection) {
        this.resolver = resolver;
        this.selection = selection;
    }

    private boolean acceptsEmpty(String contract) {
        return (selection == null || selection.acceptsEmptyAttachment(contract))
            && resolver.emptyWithoutContent(ContentRecord.ANNEX, contract);
    }

    Resolution advance(BodyReader body, long available, long deadline) throws IOException {
        if (available < STATE_BYTES || System.nanoTime() >= deadline) return null;
        if (cursor == null) cursor = body.scanAttachments();
        if (ref == null) {
            cursor.advance(1, (cx, cy, cz, id) -> {
                x = cx;
                y = cy;
                z = cz;
                ref = new RecordRef(ContentRecord.ANNEX, id);
            });
            if (ref == null) throw new IOException("附件索引提前结束");
            bytes = STATE_BYTES;
        }
        if (record == null) {
            long bound = body.attachmentMemoryBytes(ref, verify);
            if (bound > available - bytes) return reject();
            if (System.nanoTime() >= deadline) return null;
            String contract = body.recordContract(ref);
            if (!resolver.supports(ContentRecord.ANNEX, contract)) return reject();
            if (System.nanoTime() >= deadline) return null;
            if (acceptsEmpty(contract) && body.validatedAttachment(ref, x, y, z)) {
                // 报价准入、完整值校验和索引归属仍走正式读取边界。
                clearCurrent();
                return Resolution.empty();
            }
            record = body.attachmentRecord(ref.id, x, y, z);
            long held = recordBytes(record);
            if (held > bound) throw new IllegalStateException("附件正文超过声明上界");
            bytes = Math.addExact(bytes, held);
        }
        if (unit == null && !resolver.requiresProjection(record)) {
            unit = new Unit(record, Collections.emptyList());
        }
        if (unit == null) {
            ConstructionData.Interpreter interpreter = resolver.interpreter(record);
            if (interpreter == null) interpreter = resolver.defaultInterpreter();
            long quote = interpreter.interpretationBytes(record);
            if (quote > available - bytes) return reject();
            if (System.nanoTime() >= deadline) return null;
            ContentRecord projected = interpreter.project(record, null);
            ConstructionData.Target target = null;
            if (projected != null) {
                long held = projected == record ? 0 : recordBytes(projected);
                if (held > quote) throw new IllegalStateException("附件投影超过声明上界");
                bytes = Math.addExact(bytes, held);
                target = new ConstructionData.Target(x, y, z, projected.ref, projected, Collections.emptyList(), held);
            }
            unit = new Unit(record, Collections.emptyList(), target);
        }
        if (full == null) {
            long declared = resolver.resolutionBytes(unit);
            long workspace = declared < 0 ? available - bytes : declared;
            if (workspace > available - bytes) return reject();
            if (System.nanoTime() >= deadline) return null;
            full = resolver.resolve(unit);
            long held = full.memoryBytes();
            if (held > workspace) {
                if (declared < 0) return reject();
                throw new IllegalStateException("附件材料结果超过能力声明");
            }
            bytes = Math.addExact(bytes, held);
        }
        if (System.nanoTime() >= deadline) return null;
        Resolution selected = selection == null ? full : selection.extra(body, unit, full, bytes);
        if (selected != null) clearCurrent();
        return selected;
    }

    /** advance 返回结果后仍保留该条索引坐标；即使能力不要求投影，正文也已核对归属。 */
    void locate(MaterialUseScan.Match scan) {
        scan.at(x, y, z);
    }

    private static long recordBytes(ContentRecord value) {
        return 256L + 2L * (value.contract.length() + value.ref.partition.length()) + value.value.memoryBytes();
    }

    private Resolution reject() {
        clearCurrent();
        return Resolution.unresolved();
    }

    private void clearCurrent() {
        ref = null;
        record = null;
        unit = null;
        full = null;
        bytes = 0;
    }

    void clear() {
        clearCurrent();
        cursor = null;
    }
}
