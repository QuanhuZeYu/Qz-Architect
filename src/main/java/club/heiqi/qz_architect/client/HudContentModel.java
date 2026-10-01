package club.heiqi.qz_architect.client;

import java.util.Objects;

import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.ReadableSignal;

/** 任务卡片的统一只读内容；完整材料、证据与历史仍由控制台提供。 */
public final class HudContentModel {
    public enum Kind { CAPTURE, BUILD, MOVE }
    public enum State { RUNNING, SETTLING, FAILED, COMPLETE }

    private final Kind kind;
    private final State state;
    private final long projectionId;
    private final String title;
    private final String detail;
    private final String blocker;
    private final long done;
    private final long total;
    private final String progressText;
    private final boolean visible;

    private HudContentModel(Builder builder) {
        kind = Objects.requireNonNull(builder.kind, "kind");
        state = Objects.requireNonNull(builder.state, "state");
        projectionId = builder.projectionId;
        title = clean(builder.title);
        detail = clean(builder.detail);
        blocker = clean(builder.blocker);
        done = builder.done;
        total = builder.total;
        progressText = clean(builder.progressText);
        visible = builder.visible && (!title.isEmpty() || !detail.isEmpty() || !blocker.isEmpty());
    }

    public static Builder builder() { return new Builder(); }

    public static HudContentModel empty() {
        return builder().visible(false).build();
    }

    public static HudContentModel example() {
        return builder().kind(Kind.BUILD).state(State.RUNNING)
            .title(ClientFeedback.describe("qz_architect.hud.task.projection", 1L))
            .progressText(ClientFeedback.describe("qz_architect.hud.progress.target", 12L, 48L))
            .blocker(ClientFeedback.describe("qz_architect.hud.condition.unobserved")).build();
    }

    public Kind getKind() { return kind; }
    public State getState() { return state; }
    public long getProjectionId() { return projectionId; }
    public String getTitle() { return title; }
    public String getDetail() { return detail; }
    public String getBlocker() { return blocker; }
    public long getDone() { return done; }
    public long getTotal() { return total; }
    public String getProgressText() { return progressText; }
    public boolean isVisible() { return visible; }

    /** 失败和待结算是停止执行后的有效读数，不能被“没有运行中作业”覆盖。 */
    public boolean isRetained() { return visible && (state == State.FAILED || state == State.SETTLING); }

    public String getStateLabel() { return state.name(); }

    public String getProgressLabel() {
        if (!progressText.isEmpty()) return progressText;
        return done >= 0L && total >= 0L
            ? ClientFeedback.describe("qz_architect.hud.progress.target", Long.valueOf(done), Long.valueOf(total)) : "";
    }

    public String getLabel() { return kind.name(); }

    /** 活动操作决定内容归属，旧捕获读数不会遮蔽后来启动的移动或建造。 */
    public static ReadableSignal<HudContentModel> combine(
        ReadableSignal<HudContentModel> captureContent, ReadableSignal<HudContentModel> buildContent,
        ReadableSignal<String> worldMode, ReadableSignal<HudFocus> focus,
        ReadableSignal<OperationFocus> activeOperation) {
        return Computed.create(HudContentModel.empty(), () -> {
            OperationFocus operation = activeOperation == null ? null : activeOperation.get();
            if (operation != null && operation.getKind() == OperationFocus.Kind.CAPTURE) {
                HudContentModel capture = captureContent == null ? null : captureContent.get();
                return capture == null ? empty() : capture;
            }
            String move = value(worldMode);
            if (!move.isEmpty() && operation != null && operation.getKind() == OperationFocus.Kind.MOVE) {
                return builder().kind(Kind.MOVE).projection(operation.getProjectionId())
                    .title(ClientFeedback.describe("qz_architect.hud.task.move")).detail(move).build();
            }
            HudContentModel build = buildContent == null ? null : buildContent.get();
            return build == null ? empty() : build;
        });
    }

    private static String value(ReadableSignal<String> signal) {
        String value = signal == null ? "" : signal.get();
        return value == null ? "" : value;
    }

    private static String clean(String value) { return value == null ? "" : value.trim(); }

    public static final class Builder {
        private Kind kind = Kind.BUILD;
        private State state = State.RUNNING;
        private long projectionId;
        private String title = "";
        private String detail = "";
        private String blocker = "";
        private long done = -1L;
        private long total = -1L;
        private String progressText = "";
        private boolean visible = true;

        public Builder kind(Kind value) { kind = value; return this; }
        public Builder state(State value) { state = value; return this; }
        public Builder projection(long value) { projectionId = value; return this; }
        public Builder title(String value) { title = value; return this; }
        public Builder detail(String value) { detail = value; return this; }
        public Builder blocker(String value) { blocker = value; return this; }
        public Builder progress(long value, long maximum) { done = value; total = maximum; return this; }
        public Builder progressText(String value) { progressText = value; return this; }
        public Builder visible(boolean value) { visible = value; return this; }
        public HudContentModel build() { return new HudContentModel(this); }
    }
}
