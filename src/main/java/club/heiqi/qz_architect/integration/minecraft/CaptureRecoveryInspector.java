package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.execution.ExecutionBudget;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 捕获保存后的只读能力诊断。保存成功只代表观察被保留，不保证每格可恢复。
 * 按 cell 顺序分步检查，复用安装的恒等变换与装配闭合规则；不访问世界、不修补伙伴、不扩选区。
 * 统计的是受影响位置数，避免把不相容观察误合并为一组；详情按调用方既有限额截断。
 * 来源由调用方持有至检查结束，能力拒绝成为诊断，数据损坏和 FAILED 原样上抛。 */
public final class CaptureRecoveryInspector implements AutoCloseable {
    private club.heiqi.qz_architect.blueprint.io.IndexedBlueprint owned;
    private final BlueprintHeader header;
    private final TransformedPlacementCursor cursor;
    private final int sampleLimit;
    private final List<PlacementDiagnostic> diagnostics = new ArrayList<PlacementDiagnostic>();
    private long cell;
    private int local;
    private long inspected;
    private long affected;

    public CaptureRecoveryInspector(CellSource saved, MinecraftContentRules rules, int sampleLimit) {
        header = Objects.requireNonNull(saved, "saved").getHeader();
        cursor = new TransformedPlacementCursor(saved, OrthogonalTransform.identity(), rules);
        if (sampleLimit < 0) throw new IllegalArgumentException("Negative diagnostic sample limit");
        this.sampleLimit = sampleLimit;
    }

    /** 接管已完成存储的只读句柄，先分步累计校验再诊断；调用方保留输入文件至 close 成功。 */
    public static CaptureRecoveryInspector open(java.nio.file.Path file, byte[] prefix,
        MinecraftContentRules rules, int sampleLimit) throws IOException {
        club.heiqi.qz_architect.blueprint.io.IndexedBlueprint saved =
            new club.heiqi.qz_architect.blueprint.io.IndexedBlueprint(file, prefix, rules.policy());
        try {
            CaptureRecoveryInspector inspector = new CaptureRecoveryInspector(saved, rules, sampleLimit);
            inspector.owned = saved;
            return inspector;
        } catch (RuntimeException | Error failure) {
            try { saved.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
    @Override public void close() throws IOException {
        if (owned != null) { owned.close(); owned = null; }
    }

    /** 至多推进当前一个 cell，格间服从调用方共享 deadline；单格适配器调用不可抢占。 */
    public void advance(ExecutionBudget budget) throws IOException {
        Objects.requireNonNull(budget, "budget");
        if (isComplete() || !budget.hasTimeLeft()) return;
        if (owned != null && !owned.isReady()) { owned.advance(); return; }
        while (local < CubicCell.VOLUME && budget.hasTimeLeft()) {
            long x = header.getCellX(cell) * CubicCell.EDGE + local % CubicCell.EDGE;
            long z = header.getCellZ(cell) * CubicCell.EDGE + local / CubicCell.EDGE % CubicCell.EDGE;
            long y = header.getCellY(cell) * CubicCell.EDGE + local / CubicCell.EDGE / CubicCell.EDGE;
            if (x < header.getSizeX() && y < header.getSizeY() && z < header.getSizeZ()) {
                long index = x + header.getSizeX() * (z + header.getSizeZ() * y);
                PlacementSlot slot = cursor.get(index);
                inspected++;
                if (!slot.isSupported()) {
                    // 明确忽略与未观察是设计允许的捕获结果，不是"恢复不完整"：它们不该触发客户端的
                    // recovery_incomplete 提示（设计 67/77 行要求静默），只有真正无法表达的位置才算受影响。
                    String stage = slot.getDiagnostic().getStage();
                    if (!"ignored".equals(stage) && !"unobserved".equals(stage)) {
                        affected++;
                        if (diagnostics.size() < sampleLimit) diagnostics.add(slot.getDiagnostic());
                    }
                }
            }
            local++;
        }
        if (local == CubicCell.VOLUME) { cell++; local = 0; }
    }
    public boolean isComplete() { return cell == header.getCellCount(); }
    public long inspectedPositions() { return inspected; }
    public long affectedPositions() { return affected; }
    public List<PlacementDiagnostic> diagnostics() {
        return Collections.unmodifiableList(new ArrayList<PlacementDiagnostic>(diagnostics));
    }
}
