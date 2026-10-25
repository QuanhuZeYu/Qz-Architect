package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfigSchema;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.input.SceneKey;
import club.heiqi.uilib.ui.scene.input.SceneShortcut;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 草稿定位和投影 MOVE 共用的业务步进；按钮、按键始终使用同一个玩家空间单位方向。 */
final class PlacementStepControls {
    private static final Direction[] DIRECTIONS = {
        new Direction(SceneKey.A, "left", "A", -1, 0, 0),
        new Direction(SceneKey.D, "right", "D", 1, 0, 0),
        new Direction(SceneKey.PAGE_DOWN, "down", "PgDn", 0, -1, 0),
        new Direction(SceneKey.PAGE_UP, "up", "PgUp", 0, 1, 0),
        new Direction(SceneKey.S, "backward", "S", 0, 0, -1),
        new Direction(SceneKey.W, "forward", "W", 0, 0, 1)
    };
    private final ScenePageContext page;
    private final SceneAppearance style;
    private final Signal<Integer> moveStep;
    private final List<SceneSelect.Option<Integer>> options;
    private final SceneCommand[] movement = new SceneCommand[DIRECTIONS.length];
    private final ReadableSignal<Boolean> enabled;

    PlacementStepControls(ScenePageContext page, SceneAppearance style,
            ClientBlueprintPlacementController controller, ReadableSignal<Boolean> enabled,
            java.util.function.Consumer<Runnable> execute) {
        this.page = page;
        this.style = style;
        this.enabled = enabled;
        int initial = QzArchitectClientConfig.moveStepDefault();
        moveStep = page.domain().signal(initial);
        options = options(QzArchitectClientConfigSchema.ladderWith(
            QzArchitectClientConfigSchema.MOVE_STEP_LADDER, initial));
        for (int i = 0; i < DIRECTIONS.length; i++) {
            Direction direction = DIRECTIONS[i];
            movement[i] = SceneCommand.of(enabled, () -> execute.accept(() -> controller.movePlayerSpace(
                direction.right, direction.up, direction.forward, moveStep.get())));
        }
    }

    SceneNode node() {
        SceneNode buttons = BlueprintUi.column(6);
        for (int i = 0; i < DIRECTIONS.length; i += 2) {
            SceneNode pair = BlueprintUi.row(6);
            for (int j = i; j < i + 2; j++) {
                Direction direction = DIRECTIONS[j];
                Owner owner = page.scope().child();
                ReadableSignal<String> name = page.domain().computed(owner, () ->
                    BlueprintUi.tr("qz_architect.placement.direction." + direction.label) + " · " + direction.keyLabel);
                pair.add(style.action(name, null, movement[j], SceneAppearance.Role.OUTLINE)
                    .size(Size.fill(1), Size.natural()).own(owner));
            }
            buttons.add(pair);
        }
        buttons.add(style.label(() -> BlueprintUi.tr("qz_architect.placement.step.move"), .85f, true));
        buttons.add(SceneSelect.create(page, () -> options, moveStep,
            value -> { if (enabled.get()) moveStep.set(value); }, () -> style.colors.get().source)
            .bind(NodeBinding.value(enabled, SceneNode::enabled)));
        buttons.add(style.label(() -> BlueprintUi.tr("qz_architect.placement.move_hint"), .8f, true));
        return buttons;
    }

    /** 正式页面范围会排除文本焦点、所属弹层和 repeat；不读取原生键盘或第二条队列。 */
    NodeBinding shortcuts() {
        SceneShortcut[] entries = new SceneShortcut[DIRECTIONS.length];
        for (int i = 0; i < DIRECTIONS.length; i++) entries[i] = SceneShortcut.of(DIRECTIONS[i].key, movement[i]);
        return NodeBinding.shortcuts(SceneShortcut.Scope.PAGE, entries);
    }

    static List<SceneSelect.Option<Integer>> options(List<String> ladder) {
        List<SceneSelect.Option<Integer>> result = new ArrayList<>();
        for (String value : ladder) {
            Integer step = Integer.valueOf(value);
            result.add(new SceneSelect.Option<>(step, () -> value));
        }
        return Collections.unmodifiableList(result);
    }

    private static final class Direction {
        final SceneKey key;
        final String label, keyLabel;
        final int right, up, forward;
        Direction(SceneKey key, String label, String keyLabel, int right, int up, int forward) {
            this.key = key;
            this.label = label;
            this.keyLabel = keyLabel;
            this.right = right;
            this.up = up;
            this.forward = forward;
        }
    }
}
