package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/**
 * 任务页：捕获队列的只读视图。
 *
 * <p>行由虚拟列表按视口挂载，队列长度只影响数据、不影响节点数；内容依赖
 * {@code getTaskRevision()} 重算，不靠每帧轮询控制器字段。</p>
 */
final class ManagementTasksPage implements ScenePage {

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
        ReadableSignal<List<TaskRow>> rows = context.domain().computed(context.scope(), () -> {
            capture.getTaskRevision().get();
            List<String> lines = capture.taskLines();
            List<TaskRow> projected = new ArrayList<>(lines.size());
            for (int index = 0; index < lines.size(); index++) {
                projected.add(new TaskRow(index, lines.get(index)));
            }
            return projected;
        });
        SceneVirtualList<TaskRow, Integer> list = SceneVirtualList.create(context, rows, TaskRow::position,
            row -> taskRow(context, style, row),
            context.domain().computed(context.scope(), () -> new SceneVirtualList.Options()
                .estimatedRowHeight(Math.max(1, Math.round(theme.get().textStyle.logicalEm * 1.6f)))
                .overscan(Math.round(theme.get().textStyle.logicalEm * 4))));
        SceneNode empty = style.label(() -> BlueprintUi.tr("qz_architect.management.tasks.empty"), .9f, true)
            .bind(NodeBinding.value(() -> rows.get().isEmpty(), SceneNode::visible));
        SceneNode content = SceneLayouts.overlay().add(list.node()).add(empty);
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

    /** 每行只声明自己的文本；行节点被虚拟列表回收时连同其信号一起释放。 */
    private static SceneNode taskRow(ScenePageContext context, SceneAppearance style, ReadableSignal<TaskRow> row) {
        Owner owner = context.scope().child();
        ReadableSignal<String> text = context.domain().computed(owner, () -> row.get().text);
        return style.label(text, .86f, row.get().position > 0).own(owner);
    }

    /** 行身份是队列位置：位置不变时行不重建，文本随 revision 刷新。 */
    private static final class TaskRow {
        final int position;
        final String text;

        TaskRow(int position, String text) {
            this.position = position;
            this.text = text;
        }

        Integer position() {
            return Integer.valueOf(position);
        }
    }
}
