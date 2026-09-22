package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Constructor;

import org.junit.Test;

import club.heiqi.uilib.ui.env.UiEnvironment;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.SceneHostWindow;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/** 真实 HUD 宿主不发布 logicalBox；以真实场景管线验证折行与缩放后重新排版。 */
public class BuildProgressHudTest {

    @Test
    public void longProgressWrapsAndResizesWithTheActualHudHost() throws Exception {
        Signal<String> line = Signal.create("投影 #12345 · 保存回滚快照：本阶段已处理 1234567/23456789 · 准备中，尚未放置");
        Signal<String> stage = Signal.create("APPLY");
        Constructor<BuildProgressHud> constructor = BuildProgressHud.class.getDeclaredConstructor(
            ReadableSignal.class, ReadableSignal.class, Runnable.class);
        constructor.setAccessible(true);
        BuildProgressHud hud = constructor.newInstance(stage, line, (Runnable) () -> {});
        SceneTextMeasurer measurer = new SceneTextMeasurer() {
            @Override
            public int measureWidth(String text, int fontSizePx) {
                return text == null ? 0 : text.length() * fontSizePx;
            }
            @Override
            public int lineHeight(int fontSizePx) {
                return fontSizePx + 2;
            }
            @Override
            public java.util.List<String> splitLines(String text, int fontSizePx, int wrapWidth, int textMode) {
                // 度量端口的默认实现不拆行；此夹具按同一等宽规则提供完整的换行契约。
                java.util.List<String> lines = new java.util.ArrayList<String>();
                int columns = wrapWidth > 0 ? Math.max(1, wrapWidth / fontSizePx) : Math.max(1, text.length());
                for (String explicit : text.split("\n", -1)) {
                    if (explicit.isEmpty()) lines.add("");
                    for (int start = 0; start < explicit.length(); start += columns) {
                        lines.add(explicit.substring(start, Math.min(explicit.length(), start + columns)));
                    }
                }
                return lines;
            }
            @Override
            public int epoch() {
                return 1;
            }
        };
        SceneHostWindow window = new SceneHostWindow(measurer, UiEnvironment.empty(),
            SceneHostWindow.Shell.HUD_DEFAULT, hud::build, null, null);
        try {
            settle(window, 240);
            SceneNode text = textNode(window.content(), line.get());
            assertNotNull("状态文本必须实际挂载", text);
            assertTrue("折行必须依据可用内容宽而非未初始化的零宽", text.getMaxTextWidth() > 1);
            assertTrue(text.getMaxTextWidth() < 240);
            int narrowWidth = text.getMaxTextWidth();
            int narrowHeight = ((LayoutBox) text.getCachedLayout()).getHeight();
            assertTrue("窄窗必须有多行，不能裁掉一条长文本", narrowHeight > measurer.lineHeight(text.effectiveFontSize()));
            int stableY = ((LayoutBox) text.getCachedLayout()).getY();
            stage.set("A much longer stage description which wraps onto multiple lines");
            settle(window, 240);
            assertEquals("阶段变化不得推动计数起点", stableY, ((LayoutBox) text.getCachedLayout()).getY());
            stage.set("VERIFY");
            settle(window, 240);
            assertEquals("阶段缩短也不得收缩预留区", stableY, ((LayoutBox) text.getCachedLayout()).getY());
            settle(window, 720);
            assertTrue("放大后宽度必须恢复，不能被上次的收缩盒锁住", text.getMaxTextWidth() > narrowWidth);
            assertTrue("放大后重新排版减少行数", ((LayoutBox) text.getCachedLayout()).getHeight() < narrowHeight);
            settle(window, 240);
            assertEquals("缩回时再次跟随实际宽度", narrowWidth, text.getMaxTextWidth());
            window.runtime().setFontScale(150);
            settle(window, 240);
            int largerFontY = ((LayoutBox) text.getCachedLayout()).getY();
            assertTrue("字号变大后必须重新度量阶段区域", largerFontY > stableY);
            stage.set("APPLY");
            settle(window, 240);
            assertEquals("新字号下阶段切换仍不移动计数", largerFontY, ((LayoutBox) text.getCachedLayout()).getY());
            window.runtime().setFontScale(100);
            settle(window, 240);
            assertEquals("字号恢复后不能遗留旧预留高度", stableY, ((LayoutBox) text.getCachedLayout()).getY());
            line.set("");
            settle(window, 240);
            assertTrue("作业清空后 HUD 整体隐藏", window.isEmptyContent());
        } finally {
            window.dispose();
        }
    }

    private static void settle(SceneHostWindow window, int width) {
        for (int frame = 0; frame < 4; frame++) {
            window.measure(width, 600);
            window.settleWithoutPaint(width, 600, frame);
        }
    }

    private static SceneNode textNode(SceneNode root, String value) {
        if (value.equals(root.getText())) {
            return root;
        }
        for (SceneNode child : root.__getChildren()) {
            SceneNode found = textNode(child, value);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
