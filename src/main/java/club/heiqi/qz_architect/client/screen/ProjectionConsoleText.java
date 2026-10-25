package club.heiqi.qz_architect.client.screen;

import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.client.placement.PlacementFailureText;
import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;

/** 只翻译服务器读数，不从材料表重算预算、需求或结算账。调用方在 owner 内缓存结果。 */
final class ProjectionConsoleText {
    private static final String P = "qz_architect.placement.";
    private ProjectionConsoleText() { }

    static String budget(ProjectionReadout value) {
        if (value == null) return BlueprintUi.tr(P + "budget.no_selection");
        if (!value.isBudgetEnabled()) return BlueprintUi.tr(P + "budget.disabled");
        String key;
        switch (value.getBudgetStatus()) {
            case VALID: key = value.getMaterials().isEmpty() && !value.isTruncated() ? "valid_empty" : "valid"; break;
            case PARTIAL: key = "partial"; break;
            case FAILED: key = "failed"; break;
            default: key = "unknown";
        }
        String text = BlueprintUi.tr(P + "budget." + key);
        if (value.getBudgetStatus() == BudgetStatus.PARTIAL || value.getBudgetStatus() == BudgetStatus.VALID)
            text += "\n" + BlueprintUi.tr(P + "budget.progress", value.getBudgetScannedPrefix(), value.getBudgetExpectedVolume());
        return text;
    }

    static String demand(ProjectionReadout value) {
        if (value == null) return "";
        switch (value.getDemandStatus()) {
            case VALID: return BlueprintUi.tr(P + "demand.valid");
            case PREPARING: return BlueprintUi.tr(P + "demand.preparing");
            default: return BlueprintUi.tr(P + "demand.unknown");
        }
    }

    static String materialName(ProjectionReadout.MaterialLine line) {
        return BlueprintUi.tr(P + "budget.material_name", line.getName(), line.getDamage(),
            line.isNbtMatched() ? BlueprintUi.tr(P + "budget.nbt_matched") : "");
    }

    static String totals(ProjectionReadout value) {
        if (value == null) return "";
        String text = BlueprintUi.tr(P + "budget.meaning");
        if (value.getMaterials().isEmpty() && !value.isTruncated()) text += "\n" + BlueprintUi.tr(P + "budget.empty_balance");
        if (value.isTruncated()) text += "\n" + BlueprintUi.tr(P + "projection.materials_truncated");
        return text;
    }

    static String observation(ProjectionReadout value, ProjectionReadout.ObservationSummary summary) {
        if (value == null || summary == null) return "";
        if (!summary.isPresent()) return BlueprintUi.tr("qz_architect.hud.condition.unobserved");
        return BlueprintUi.tr(P + "observation.counts", summary.getSatisfied(), summary.getMissing(),
            summary.getContentPending(), summary.getUnobserved(), summary.getUnsupported(), summary.getIgnored())
            + "\n" + BlueprintUi.tr(P + "observation.identity", summary.getTargetGeneration(), summary.getRuleGeneration(),
                summary.getObservationGeneration(), summary.getConnectionEpoch(), summary.getChunkEpoch(), summary.getBatch())
            + (summary.getDiagnostic().isEmpty() ? "" : "\n" + summary.getDiagnostic());
    }

    static String supply(boolean pending, Receipt receipt, SupplySnapshot snapshot) {
        long requestId = snapshot == null ? 0L : snapshot.getRequestId();
        if (pending) return BlueprintUi.tr(P + "status.supplying");
        if (receipt != null && receipt.getRequestId() >= requestId && receipt.getStatus() != Status.SUCCESS
                && receipt.getOutcome() == null) return BlueprintUi.tr(PlacementStatusKeys.keyOf(receipt.getStatus())) + detail(receipt.getDetail());
        RunOutcome outcome = snapshot == null ? null : snapshot.getOutcome();
        if (outcome != null) return BlueprintUi.tr(P + "supply.terminal",
            BlueprintUi.tr(PlacementStatusKeys.runPhaseKey(outcome.getPhase())),
            BlueprintUi.tr(PlacementStatusKeys.keyOf(outcome.getStatus())), supplied(outcome.getCounters()))
            + storage(outcome.getWarnings()) + detail(outcome.getDetail());
        RunSnapshot run = snapshot == null ? null : snapshot.getRun();
        if (run != null) return BlueprintUi.tr(P + "supply.active",
            BlueprintUi.tr(PlacementStatusKeys.runPhaseKey(run.getPhase())), supplied(run.getCounters())) + storage(run.getWarnings());
        return BlueprintUi.tr(P + (snapshot == null ? "supply.none" : "supply.accepted"));
    }

    static String run(ProjectionReadout value) {
        if (value == null) return "";
        RunOutcome outcome = value.getOutcome();
        if (outcome != null) return BlueprintUi.tr(P + "run.line.terminal",
            BlueprintUi.tr(PlacementStatusKeys.runPhaseKey(outcome.getPhase())),
            BlueprintUi.tr(PlacementStatusKeys.keyOf(outcome.getStatus()))) + storage(outcome.getWarnings()) + detail(outcome.getDetail());
        RunSnapshot run = value.getRun();
        if (run == null) return BlueprintUi.tr(P + "run.line.none");
        return BlueprintUi.tr(P + "run.line.active", BlueprintUi.tr(PlacementStatusKeys.runPhaseKey(run.getPhase())), "")
            + (run.getLayerOrder() == null ? "" : " · " + BlueprintUi.tr(P + "layer_order.progress", run.getLayerIndex() + 1L))
            + storage(run.getWarnings());
    }

    private static String supplied(RunCounters counters) {
        return counters.getSupplied() < 0L ? BlueprintUi.tr(P + "budget.unavailable") : Long.toString(counters.getSupplied());
    }
    private static String storage(RunWarnings warnings) {
        return warnings != null && warnings.isPersistentlyUnreliable() ? BlueprintUi.tr(P + "run.storage_unreliable") : "";
    }
    private static String detail(club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail detail) {
        String text = PlacementFailureText.describe(detail);
        return text.isEmpty() ? "" : "\n" + text;
    }
}
