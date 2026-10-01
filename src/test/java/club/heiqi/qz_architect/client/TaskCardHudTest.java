package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.uilib.ui.env.UiEnvironment;
import club.heiqi.uilib.ui.hud.api.HudAnchor;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.SceneHostWindow;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

public class TaskCardHudTest {

    @Test
    public void taskCardUsesTopRightAndShowsCaptureLabelAndMainBlocker() {
        assertEquals(HudAnchor.TOP_RIGHT, TaskCardHud.defaultAnchor());
        Signal<HudContentModel> content = Signal.create(HudContentModel.builder()
            .kind(HudContentModel.Kind.CAPTURE)
            .title("Capture")
            .detail("Selecting source")
            .blocker("Waiting for source confirmation")
            .build());
        Signal<HudFocus> focus = Signal.create(HudFocus.projection(5L));
        TaskCardHud hud = new TaskCardHud(content, focus, () -> {});
        SceneHostWindow window = newWindow(hud::build);
        try {
            settle(window, 320);
            assertNotNull(textNode(window.content(), "CAPTURE"));
            assertTrue(normalizedText(window.content()).contains("Blocker:Waitingforsourceconfirmation"));
        } finally {
            window.dispose();
        }
    }

    @Test
    public void operationHintIsIndependentAndOnlyShowsAConditionWhenBlocked() {
        assertEquals(HudAnchor.BOTTOM_LEFT, OperationHintHud.defaultAnchor());
        Signal<OperationHintModel> hint = Signal.create(OperationHintModel.builder()
            .label("MOVE")
            .hint("Out of bounds")
            .blocked(true)
            .build());
        OperationHintHud hud = new OperationHintHud(hint, () -> {});
        SceneHostWindow window = newWindow(hud::build);
        try {
            settle(window, 320);
            assertNotNull(textNode(window.content(), "MOVE"));
            assertNotNull(textNode(window.content(), "Out of bounds"));
            hint.set(OperationHintModel.builder().label("MOVE").controls("Anchor (1, 2, 3)").blocked(false).build());
            settle(window, 320);
            assertNotNull(textNode(window.content(), "MOVE"));
            assertNull(textNode(window.content(), "Out of bounds"));
            assertTrue(normalizedText(window.content()).contains("Anchor(1,2,3)"));
        } finally {
            window.dispose();
        }
    }

    @Test
    public void contentForAnotherProjectionIsHiddenUntilThatProjectionIsFocused() {
        Signal<HudContentModel> content = Signal.create(HudContentModel.builder()
            .kind(HudContentModel.Kind.BUILD).projection(15L).title("Build").detail("Other target").build());
        Signal<HudFocus> focus = Signal.create(HudFocus.projection(7L));
        TaskCardHud hud = new TaskCardHud(content, focus, () -> {});
        SceneHostWindow window = newWindow(hud::build);
        try {
            settle(window, 320);
            assertTrue(window.isEmptyContent());
            focus.set(HudFocus.projection(15L));
            settle(window, 320);
            assertNotNull(textNode(window.content(), "Other target"));
        } finally {
            window.dispose();
        }
    }

    @Test
    public void noFocusAndNoActiveOperationHideProjectionlessContent() {
        Signal<HudContentModel> content = Signal.create(HudContentModel.builder()
            .kind(HudContentModel.Kind.BUILD).title("Build").detail("Pending").build());
        Signal<HudFocus> focus = Signal.create(HudFocus.none());
        Signal<OperationFocus> operation = Signal.create(null);
        TaskCardHud hud = new TaskCardHud(content, focus, operation, () -> {});
        SceneHostWindow window = newWindow(hud::build);
        try {
            settle(window, 320);
            assertTrue(window.isEmptyContent());
            operation.set(OperationFocus.capture(0L));
            settle(window, 320);
            assertNotNull(textNode(window.content(), "Pending"));
        } finally {
            window.dispose();
        }
    }

    @Test
    public void stoppedFailureRemainsVisibleUntilTheContentIsCleared() {
        Signal<HudContentModel> content = Signal.create(HudContentModel.builder()
            .kind(HudContentModel.Kind.BUILD)
            .title("Build")
            .state(HudContentModel.State.FAILED)
            .detail("Placement rejected")
            .build());
        Signal<HudFocus> focus = Signal.create(HudFocus.projection(15L));
        TaskCardHud hud = new TaskCardHud(content, focus, () -> {});
        SceneHostWindow window = newWindow(hud::build);
        try {
            settle(window, 320);
            assertNotNull(textNode(window.content(), "FAILED"));
            focus.set(HudFocus.none());
            settle(window, 320);
            assertNotNull(textNode(window.content(), "Placement rejected"));
            content.set(HudContentModel.empty());
            settle(window, 320);
            assertTrue(window.isEmptyContent());
        } finally {
            window.dispose();
        }
    }

    private static SceneHostWindow newWindow(SceneHostWindow.ContentFactory factory) {
        SceneTextMeasurer measurer = new SceneTextMeasurer() {
            @Override public int measureWidth(String text, int fontSizePx) { return text == null ? 0 : text.length() * fontSizePx; }
            @Override public int lineHeight(int fontSizePx) { return fontSizePx + 2; }
            @Override public java.util.List<String> splitLines(String text, int fontSizePx, int wrapWidth, int textMode) {
                java.util.List<String> lines = new java.util.ArrayList<String>();
                int columns = wrapWidth > 0 ? Math.max(1, wrapWidth / Math.max(1, fontSizePx)) : Math.max(1, text.length());
                for (String part : text.split("\n", -1)) {
                    if (part.isEmpty()) lines.add("");
                    for (int start = 0; start < part.length(); start += columns) lines.add(part.substring(start, Math.min(part.length(), start + columns)));
                }
                return lines;
            }
            @Override public int epoch() { return 1; }
        };
        return new SceneHostWindow(measurer, UiEnvironment.empty(), SceneHostWindow.Shell.HUD_DEFAULT, factory, null, null);
    }

    private static void settle(SceneHostWindow window, int width) {
        for (int frame = 0; frame < 4; frame++) {
            window.measure(width, 600);
            window.settleWithoutPaint(width, 600, frame);
        }
    }

    private static SceneNode textNode(SceneNode root, String value) {
        if (value.equals(root.getText())) return root;
        for (SceneNode child : root.__getChildren()) {
            SceneNode found = textNode(child, value);
            if (found != null) return found;
        }
        return null;
    }

    private static String normalizedText(SceneNode root) {
        StringBuilder text = new StringBuilder();
        appendText(root, text);
        return text.toString().replaceAll("\\s+", "");
    }

    private static void appendText(SceneNode node, StringBuilder text) {
        if (node.getText() != null) text.append(node.getText());
        for (SceneNode child : node.__getChildren()) appendText(child, text);
    }
}
