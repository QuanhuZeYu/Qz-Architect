package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.uilib.ui.reactive.Effect;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;
import club.heiqi.uilib.ui.text.TextEllipsizer;

/** HUD 与控制台共用：阶段独占按全量候选度量的区域，计数从固定的下一行起排。 */
public final class BuildProgressText {

    private BuildProgressText() {}

    public static SceneNode create(SceneRuntime rt, ReadableSignal<String> stage,
        ReadableSignal<String> details, ReadableSignal<Integer> color, int fontSize, Runnable refreshText) {
        SceneNode column = SceneNode.column().setFillParentWidth(true);
        column.setHitTestable(false);
        SceneNode stageNode = new SceneNode().setFontSize(fontSize).setHitTestable(false);
        SceneNode detailNode = new SceneNode().setFontSize(fontSize).setHitTestable(false);
        column.appendChild(stageNode);
        column.appendChild(detailNode);
        rt.bind(color, stageNode::setTextColor);
        rt.bind(color, detailNode::setTextColor);
        rt.bindText(detailNode, details);
        StageLayout layout = new StageLayout(rt, column, stageNode, detailNode, stage, refreshText);
        rt.bind(stage, value -> Effect.untrack(layout::update));
        rt.bind(rt.layoutDoneSignal(), epoch -> Effect.untrack(layout::update));
        rt.bind(rt.fontEpochSignal(), epoch -> Effect.untrack(layout::update));
        // 环境端口是纪元读口；逐帧仅比较水位，稳态不本地化、不度量、不改节点。
        rt.bind(rt.__frameTimeNanos(), frame -> Effect.untrack(layout::update));
        return column;
    }

    private static final class StageLayout {
        private final SceneRuntime rt;
        private final SceneNode column;
        private final SceneNode stageNode;
        private final SceneNode detailNode;
        private final ReadableSignal<String> stage;
        private final Runnable refreshText;
        private int reservedHeight;
        private int width = -1;
        private int fontSize = -1;
        private int measureEpoch = -1;
        private long resourceEpoch = -1;
        private long languageEpoch = -1;
        private String previous;
        private final List<String> candidates = new ArrayList<String>();

        private StageLayout(SceneRuntime rt, SceneNode column, SceneNode stageNode,
            SceneNode detailNode, ReadableSignal<String> stage, Runnable refreshText) {
            this.rt = rt;
            this.column = column;
            this.stageNode = stageNode;
            this.detailNode = detailNode;
            this.stage = stage;
            this.refreshText = refreshText;
        }

        private void update() {
            Object cached = column.getCachedLayout();
            if (!(cached instanceof LayoutBox)) return;
            int nextWidth = Math.max(1, ((LayoutBox) cached).getWidth());
            int nextFont = stageNode.effectiveFontSize();
            int nextMeasure = rt.textMeasureEpoch();
            long nextResource = rt.environment().resources().resourceEpoch();
            long nextLanguage = rt.environment().locale().nameEpoch();
            boolean translated = resourceEpoch != nextResource || languageEpoch != nextLanguage;
            boolean resized = translated || width != nextWidth || fontSize != nextFont || measureEpoch != nextMeasure;
            // HUD 关闭控制台后也必须随资源包/语言更新显示文本，不能只更新候选区域。
            if (translated) refreshText.run();
            String current = java.util.Objects.requireNonNull(stage.get(), "stage");
            if (!resized && current.equals(previous)) return;
            width = nextWidth;
            fontSize = nextFont;
            measureEpoch = nextMeasure;
            resourceEpoch = nextResource;
            languageEpoch = nextLanguage;
            if (translated) {
                candidates.clear();
                for (RunPhase phase : RunPhase.values()) {
                    String phaseText = ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(phase));
                    candidates.add(phaseText);
                    for (ProgressStage value : ProgressStage.values()) {
                        candidates.add(phaseText + " · " + ClientFeedback.describe(PlacementStatusKeys.stageKey(value)));
                    }
                }
            }
            if (resized) {
                int lines = 1;
                for (String candidate : candidates) lines = Math.max(lines, wrap(candidate).size());
                reservedHeight = fontSize <= 0 ? 0 : lines * stageNode.resolveLineHeight(rt.lineHeight(fontSize));
                detailNode.setMaxTextWidth(width);
            }
            stageNode.setPreferredHeight(current.isEmpty() ? 0 : reservedHeight);
            // 与预留区域用同一 UILib 折行算法；显式换行后不再让另一套自动折行改变行数。
            stageNode.setText(String.join("\n", wrap(current)));
            previous = current;
        }

        private List<String> wrap(String text) {
            return TextEllipsizer.wrapLines(value -> rt.measureTextWidth(value, fontSize), text, width, 0, true);
        }
    }
}
