package club.heiqi.qz_architect.client;

import java.util.Objects;

/** 当前任务卡片关注的投影；无选中投影时为不可见焦点。 */
public final class HudFocus {
    private static final HudFocus NONE = new HudFocus(0L);
    private final long projectionId;

    private HudFocus(long projectionId) {
        this.projectionId = projectionId;
    }

    public static HudFocus none() { return NONE; }

    public static HudFocus projection(long projectionId) {
        return projectionId > 0L ? new HudFocus(projectionId) : NONE;
    }

    public long getProjectionId() { return projectionId; }

    public boolean isSelected() { return projectionId > 0L; }

    @Override
    public boolean equals(Object other) {
        return other instanceof HudFocus && projectionId == ((HudFocus) other).projectionId;
    }

    @Override
    public int hashCode() { return Objects.hash(Long.valueOf(projectionId)); }

    @Override
    public String toString() { return isSelected() ? "HudFocus{" + projectionId + '}' : "HudFocus{none}"; }
}
