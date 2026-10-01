package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 一个工作片内冻结的安装目标；匹配、计价、效果与核验共同消费同一值。 */
public final class EffectivePlacementTarget {
    private final BlueprintContent content;
    private final ContentId[] omittedComponents;
    private final TargetProbePort.Comparison comparison;
    public EffectivePlacementTarget(BlueprintContent content, ContentId[] omittedComponents, TargetProbePort.Comparison comparison) {
        this.content = Objects.requireNonNull(content, "content");
        this.omittedComponents = Objects.requireNonNull(omittedComponents, "omittedComponents").clone();
        for (ContentId omitted : this.omittedComponents) Objects.requireNonNull(omitted, "omitted component");
        this.comparison = Objects.requireNonNull(comparison, "comparison");
    }
    public BlueprintContent getContent() { return content; }
    public ContentId[] getOmittedComponents() { return omittedComponents.clone(); }
    public TargetProbePort.Comparison getComparison() { return comparison; }
}
