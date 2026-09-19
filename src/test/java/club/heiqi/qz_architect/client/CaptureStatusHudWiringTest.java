package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import club.heiqi.uilib.ui.env.UiEnvironment;
import club.heiqi.uilib.ui.reactive.ReactiveScheduler;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/**
 * 捕获状态 HUD 的<b>挂载接线</b>：供给读数段必须真的挂进场景树、且空态各自隐藏。
 *
 * <p><b>为什么必须有它</b>：第 79 路 M11 实测——把 {@code build} 里供给段的 {@code rt.show(...)}
 * 整段删掉，全仓 661 例零反应，而真实后果与 M10 同款：<b>屏上什么都没有</b>。这段代码是「读数能不能
 * 出现在玩家眼前」的最后一跳，而它此前完全没有防线。</p>
 *
 * <p><b>怎么驱动</b>：用真实 {@link SceneRuntime}（配一个够用的 {@link SceneTextMeasurer} 桩）构建 HUD，
 * 按信号切换后 dump 场景树的孩子节点——不跑 Minecraft、不跑 GL。第 79 路审查已用同一手法实测过
 * 挂载顺序与「连续两次 true 不重建」的语义，本类把那套探针固化成回归防线。</p>
 *
 * <p><b>边界</b>：本类不校验绘制观感与真实字体度量（那需要实机）；也不覆盖
 * {@code ClientHudService} 的注册装配（需要活的宿主）。</p>
 */
public class CaptureStatusHudWiringTest {

    /** 够用的文本度量桩：宽度按字符数估、行高固定——只求布局能算出非零尺寸。 */
    private static final class StubMeasurer implements SceneTextMeasurer {

        @Override
        public int measureWidth(String text, int fontSizePx) {
            return (text == null ? 0 : text.length()) * fontSizePx / 2;
        }

        @Override
        public int lineHeight(int fontSizePx) {
            return fontSizePx + 2;
        }

        @Override
        public int epoch() {
            return 1;
        }
    }

    private static CaptureStatusHud hud(Signal<String> status, Signal<String> supply) throws Exception {
        Constructor<CaptureStatusHud> constructor = CaptureStatusHud.class
            .getDeclaredConstructor(club.heiqi.uilib.ui.reactive.ReadableSignal.class,
                club.heiqi.uilib.ui.reactive.ReadableSignal.class);
        constructor.setAccessible(true);
        return constructor.newInstance(status, supply);
    }

    private static SceneRuntime runtime() {
        return new SceneRuntime(new StubMeasurer(), UiEnvironment.empty());
    }

    /** 场景树里所有带文本的节点（供给段与状态行各是一个叶节点）。 */
    private static List<String> texts(SceneNode root) {
        List<String> found = new ArrayList<String>();
        collect(root, found);
        return found;
    }

    private static void collect(SceneNode node, List<String> found) {
        for (SceneNode child : node.__getChildren()) {
            String text = child.getText();
            if (text != null && !text.isEmpty()) {
                found.add(text);
            }
            collect(child, found);
        }
    }

    /**
     * <b>供给读数必须真的挂进场景树</b>——这一跳断掉，屏上就永远没有读数（M11）。
     *
     * <p>同时钉住两段各自的可见性：只有供给读数时挂一段、只有状态行时挂一段、都有时挂两段。
     * 合成一段（或漏挂任一段）都会在这里当场变红。</p>
     */
    @Test
    public void bothSegmentsMountIndependently() throws Exception {
        Signal<String> status = Signal.create("");
        Signal<String> supply = Signal.create("");
        CaptureStatusHud hud = hud(status, supply);
        SceneRuntime rt = runtime();
        try {
            SceneNode root = hud.build(rt);
            ReactiveScheduler.get().flush();
            assertEquals("两段都空时不得挂任何内容（空态即隐藏）", 0, texts(root).size());

            supply.set("读旧区域 · 已加载 12 / 未加载 49 / 正在加载 3 / 共 64 区块列");
            ReactiveScheduler.get().flush();
            List<String> supplyOnly = texts(root);
            assertEquals("只有供给读数时必须挂起这一段（M11 的防线）", 1, supplyOnly.size());
            assertTrue("挂上去的必须是供给读数本身：" + supplyOnly,
                supplyOnly.get(0).contains("已加载 12"));

            status.set("正在下载蓝图：3 / 8 片");
            ReactiveScheduler.get().flush();
            List<String> both = texts(root);
            assertEquals("两段同时有内容时必须各挂一段（不得互相顶掉）", 2, both.size());
            assertTrue(both.contains("正在下载蓝图：3 / 8 片"));
            assertEquals("主状态行必须在上（挂载顺序即视觉顺序，第 79 路实测）",
                "正在下载蓝图：3 / 8 片", both.get(0));
            assertTrue("供给读数在下", both.get(1).contains("已加载 12"));

            supply.set("");
            ReactiveScheduler.get().flush();
            List<String> statusOnly = texts(root);
            assertEquals("供给读数清空后只应剩下状态行", 1, statusOnly.size());
            assertEquals("正在下载蓝图：3 / 8 片", statusOnly.get(0));
        } finally {
            rt.dispose();
        }
    }

    /** 两段之间必须有间距：零间距会让同行高、同字号的两段看起来像一段连续文本（第 79 路实测 gap 默认 0）。 */
    @Test
    public void theTwoSegmentsAreVisuallySeparated() throws Exception {
        SceneRuntime rt = runtime();
        try {
            SceneNode root = hud(Signal.create(""), Signal.create("")).build(rt);
            ReactiveScheduler.get().flush();
            assertTrue("两段之间必须留间距（默认 0 会让它们贴成一段）", root.getGap() > 0);
        } finally {
            rt.dispose();
        }
    }

    /**
     * HUD 的 id 必须与放置侧读数行区分开：同 id 注册会互相顶掉（UILib 按 id 注册）。
     *
     * <p>只断言「两者不同」——不写 id 的字面值：那条断言是字面快照（改 id 就得改用例），
     * 而它证明不了任何东西（一个写死的字符串永远等于它自己）。</p>
     */
    @Test
    public void theHudIdsAreDistinct() {
        assertNotNull(CaptureStatusHud.HUD_ID);
        assertTrue("捕获状态 HUD 不得与放置侧读数行共用 id",
            !CaptureStatusHud.HUD_ID.equals(WorldModeHud.HUD_ID));
        assertTrue("id 必须带模组前缀（UILib 按命名空间注册）",
            CaptureStatusHud.HUD_ID.startsWith("qz_architect:"));
    }
}
