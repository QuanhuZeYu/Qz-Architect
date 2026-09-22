package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;

/** 放置游标的完整目标内容；未知或不能无损转换的内容明确标为不支持。 */
public final class PlacementSlot {
    private static final PlacementSlot UNSUPPORTED = new PlacementSlot(null);
    private final BlueprintContent content;
    private PlacementSlot(BlueprintContent content) { this.content = content; }
    public static PlacementSlot supported(BlueprintContent content) {
        return new PlacementSlot(Objects.requireNonNull(content, "content"));
    }
    public static PlacementSlot unsupported() { return UNSUPPORTED; }
    public boolean isSupported() { return content != null; }
    public BlueprintContent getContent() {
        if (!isSupported()) throw new IllegalStateException("Unsupported slot has no content");
        return content;
    }
    public BlueprintState getState() { return getContent().getState(); }
}
