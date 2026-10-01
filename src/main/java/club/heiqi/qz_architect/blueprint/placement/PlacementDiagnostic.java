package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 原内容与变换目标的定位事实；索引使用各自完整蓝图的 X/Z/Y 线性序。 */
public final class PlacementDiagnostic {
    private final ContentId contentId;
    private final long sourceIndex;
    private final long targetIndex;
    private final String stage;
    private final String group;
    private final String reason;
    /**
     * 未被观察的位置没有内容身份：诊断用固定身份占位，既不伪装成任何具体方块，也不伪装成空气。
     */
    public static final ContentId NO_CONTENT = ContentId.parse("qz_architect:no_content");

    /** 无内容身份的诊断工厂；只有确实没有观察到内容的定位才该用它。 */
    public static PlacementDiagnostic withoutContent(long sourceIndex, long targetIndex,
        String stage, String group, String reason) {
        return new PlacementDiagnostic(NO_CONTENT, sourceIndex, targetIndex, stage, group, reason);
    }

    public PlacementDiagnostic(ContentId contentId, long sourceIndex, long targetIndex,
        String stage, String group, String reason) {
        this.contentId = Objects.requireNonNull(contentId, "contentId");
        this.sourceIndex = sourceIndex;
        this.targetIndex = targetIndex;
        this.stage = Objects.requireNonNull(stage, "stage");
        this.group = Objects.requireNonNull(group, "group");
        this.reason = Objects.requireNonNull(reason, "reason");
    }
    public ContentId getContentId() { return contentId; }
    public long getSourceIndex() { return sourceIndex; }
    public long getTargetIndex() { return targetIndex; }
    public String getStage() { return stage; }
    public String getGroup() { return group; }
    public String getReason() { return reason; }
    @Override public String toString() {
        return contentId + " source=" + sourceIndex + " target=" + targetIndex
            + " stage=" + stage + " group=" + group + ": " + reason;
    }
}
