package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;

/** 放置游标的完整目标内容；未知或不能无损转换的内容明确标为不支持。 */
public final class PlacementSlot {
    private static final PlacementSlot UNSUPPORTED = new PlacementSlot(null);
    private final BlueprintContent content;
    private final TargetProbePort.Comparison comparison;
    private final PlacementDiagnostic diagnostic;
    private PlacementSlot(BlueprintContent content) { this(content, TargetProbePort.Comparison.EXACT_COMPONENT); }
    private PlacementSlot(BlueprintContent content, TargetProbePort.Comparison comparison) {
        this(content, comparison, null);
    }
    private PlacementSlot(BlueprintContent content, TargetProbePort.Comparison comparison, PlacementDiagnostic diagnostic) {
        this.content = content;
        this.comparison = comparison;
        this.diagnostic = diagnostic;
    }
    public static PlacementSlot effective(EffectivePlacementTarget target) {
        return new PlacementSlot(target.getContent(), target.getComparison());
    }
    public TargetProbePort.Comparison getComparison() { return comparison; }
    public static PlacementSlot supported(BlueprintContent content) {
        return new PlacementSlot(Objects.requireNonNull(content, "content"));
    }
    public static PlacementSlot unsupported() { return UNSUPPORTED; }
    public static PlacementSlot unsupported(PlacementDiagnostic diagnostic) {
        return new PlacementSlot(null, TargetProbePort.Comparison.EXACT_COMPONENT,
            Objects.requireNonNull(diagnostic, "diagnostic"));
    }
    public PlacementDiagnostic getDiagnostic() { return diagnostic; }
    public boolean isSupported() { return content != null; }
    public BlueprintContent getContent() {
        if (!isSupported()) throw new IllegalStateException("Unsupported slot has no content");
        return content;
    }
    public BlueprintState getState() { return getContent().getState(); }
}
