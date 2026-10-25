package club.heiqi.qz_architect.client.screen;

import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/**
 * 任务页：捕获队列的只读视图。
 *
 * <p>行数按队列上限固定，避免为一次可能的排队建出无界节点；
 * 内容依赖 {@code getTaskRevision()} 重算，不靠每帧轮询控制器字段。</p>
 */
final class ManagementTasksPage implements ScenePage {

    /** 队列上限 16 + 正在执行 1：页面必须容纳最坏情况，否则最后一条会静默缺失。 */
    private static final int MAX_ROWS = 17;

    private final ClientBlueprintCaptureController capture;
    private final Runnable back;

    ManagementTasksPage(ClientBlueprintCaptureController capture, Runnable back) {
        this.capture = Objects.requireNonNull(capture, "capture");
        this.back = Objects.requireNonNull(back, "back");
    }

    @Override
    public void build(ScenePageContext context) {
        SceneAppearance style = BlueprintUi.appearance(context);
        ReadableSignal<SceneTheme> theme = BlueprintUi.theme(context);
        ReadableSignal<List<String>> lines = context.domain().computed(context.scope(), () -> {
            capture.getTaskRevision().get();
            return capture.taskLines();
        });
        SceneNode list = BlueprintUi.column(3);
        for (int index = 0; index < MAX_ROWS; index++) {
            final int row = index;
            list.add(style.label(() -> {
                List<String> all = lines.get();
                return row < all.size() ? all.get(row) : "";
            }, .86f, row > 0)
                .bind(NodeBinding.value(() -> row < lines.get().size(), SceneNode::visible)));
        }
        SceneNode empty = style.label(() -> BlueprintUi.tr("qz_architect.management.tasks.empty"), .9f, true)
            .bind(NodeBinding.value(() -> lines.get().isEmpty(), SceneNode::visible));
        SceneNode content = BlueprintUi.column(6).add(empty).add(list);
        SceneNode title = BlueprintUi.row(8)
            .add(style.label(() -> BlueprintUi.tr("qz_architect.management.tasks"), 1.3f, false)
                .size(Size.fill(1), Size.natural()))
            .add(SceneButton.create(context, () -> BlueprintUi.tr("qz_architect.management.cancel_running"), theme,
                () -> capture.cancelRunningTask()))
            .add(SceneButton.create(context, () -> BlueprintUi.tr("qz_architect.management.back"), theme, back));
        SceneNode root = SceneLayouts.overlay()
            .add(SceneLayouts.frame(title, content,
                style.label(() -> BlueprintUi.tr("qz_architect.management.tasks.detail"), .78f, true)))
            .onEscape(() -> {
                back.run();
                return true;
            });
        context.mountOwned(root);
    }
}
