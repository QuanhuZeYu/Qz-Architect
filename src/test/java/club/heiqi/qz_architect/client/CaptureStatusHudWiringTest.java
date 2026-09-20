package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
     * <b>语言模板的占位符个数必须与调用点实参个数一致</b>——不一致时玩家看到的是一行坏文案。
     *
     * <p>第 81 路 F81-2 实测：`qz_architect.hud.preview` 的模板有 5 个 {@code %s}，而调用点只传了
     * 4 个实参（漏了第二个键名）。1.7.10 的 {@code Locale.formatMessage} 把
     * {@code MissingFormatArgumentException} 吞成 `"Format error: " + 模板`，于是玩家进入预览后
     * HUD 显示的是「Format error: 预览 %s x %s …」——错误被显示层吃掉，没有任何日志、没有任何用例变红。
     * 这条模板自检把「模板与调用点对不上」变成一条会红的用例。</p>
     *
     * <p>只检查个数，不检查语义（占位符是不是放在了正确的位置上，只有实机看得出）。</p>
     *
     * <p><b>它守的是模板一侧，不是调用点一侧</b>（第 82 路 F82-3 实测的边界）：这张表与调用点是两份
     * 各自维护的数据，所以「调用点少传一个实参」它抓不到——删掉 {@code hud.preview} 的第 5 个实参时
     * 本用例全绿。那一侧的防线在 {@code CaptureStatusLineTextTest}：驱动生产方法并逐字符断言渲染结果。</p>
     */
    @Test
    public void hudTemplatesMatchTheirCallSiteArgumentCounts() {
        // 键 → 调用点实际传的实参个数（新增调用点时必须一起加进来）
        Map<String, Integer> callSites = new LinkedHashMap<String, Integer>();
        callSites.put("qz_architect.hud.corner1", Integer.valueOf(4));
        callSites.put("qz_architect.hud.preview", Integer.valueOf(5));
        callSites.put("qz_architect.hud.downloading", Integer.valueOf(2));
        callSites.put("qz_architect.hud.supply_counts", Integer.valueOf(4));
        callSites.put("qz_architect.hud.supply_generated", Integer.valueOf(1));
        callSites.put("qz_architect.hud.supply_eta", Integer.valueOf(1));

        for (String locale : new String[] { "zh_CN", "en_US" }) {
            Map<String, String> entries = loadLocale(locale);
            for (Map.Entry<String, Integer> site : callSites.entrySet()) {
                String template = entries.get(site.getKey());
                assertNotNull(locale + " 缺少语言键 " + site.getKey(), template);
                assertEquals(
                    locale + " 的 " + site.getKey() + " 占位符个数与调用点实参不符（模板：" + template + "）",
                    site.getValue().intValue(), requiredArguments(template));
            }
        }
    }

    /** 哑元轮换表：覆盖 Java 格式化器的各大转换类别（整数 / 长整 / 浮点 / 日期 / 通用）。 */
    private static final Object[] DUMMY_SAMPLES = {
        Integer.valueOf(1), Long.valueOf(1L), Double.valueOf(1.0), new java.util.Date(0L), "s" };

    /**
     * 探到多少个实参就不再往上试。
     *
     * <p>第 85 路 F85-3 实测：这个上限原先是 <b>32</b>，于是「40 个 {@code %s}」与「{@code %33$s}」这类
     * <b>合法</b>模板在哑元不够时抛 {@code MissingFormatArgumentException}，被结构判定读成「模板非法」，
     * 于是本该由「个数不符」报出来的问题改报「不是合法格式串」。语言文件里不会有 256 个占位符，提到
     * 这里就不会再撞上限；真撞上（模板要 257 个以上参数）时仍会报「不是合法格式串」——那是本判据的
     * 已知上界，写在这里而不是留着让人重新踩。</p>
     */
    private static final int MAX_ARGUMENTS = 256;

    /**
     * 结构判定时先填充多少个哑元。
     *
     * <p>与 {@link #MAX_ARGUMENTS} 值相同但<b>语义不同</b>（第 86 路 F86-6 指出一个常量担了两个语义）：
     * 前者是「逐 count 试到哪」的上界，这里是「判结构错误前先给足参数」的填充数。它必须 ≥ 前者，
     * 否则「参数不够」会被误读成结构错误——那正是第 85 路 F85-3 的形态。</p>
     */
    private static final int STRUCTURE_PROBE_ARGUMENTS = MAX_ARGUMENTS;

    /**
     * 模板所需的实参个数——<b>用 {@code String.format} 自己判定</b>，不用正则数占位符。
     *
     * <p>第 82 路 F82-5 实测：正则与 Java 的真实语义有两类偏差——{@code %%s} 被误报成一个占位符
     * （实际不消耗参数）、{@code %x}/{@code %b}/{@code %tY} 被漏报（实际消耗参数）。漏报会产出<b>假绿</b>：
     * 模板多一个 {@code %x} 而实参没跟上，正则数出来仍然是「个数相符」。</p>
     *
     * <p>做法是「找最小的、能让 format 成功的实参个数」：多余参数会被 format 忽略，所以第一个不抛
     * {@code MissingFormatArgumentException} 的个数就是它真正需要的个数。<b>哑元必须轮换类型</b>——
     * 第 83 路 F83-1 实测：只用 {@code Integer} 时 {@code %e}/{@code %g}/{@code %a}/{@code %tY} 会抛
     * {@code IllegalFormatConversionException} 而被误判成「模板非法」，与「用 Java 自己的格式化器
     * 判定」这句承诺矛盾——它其实<b>依赖实参类型</b>。</p>
     *
     * <p><b>「判不出来」与「模板非法」分开</b>：所有哑元类型都失败时，只有确认存在<b>未知转换符</b>
     * （与实参类型无关的结构错误）才返回 -1；其余情况抛 {@link AssertionError}——把「哑元覆盖不到」
     * 说成「模板非法」，会让人朝完全错误的方向排查。</p>
     *
     * <p><b>轮换在当前数据上是「防未来」而不是「修当前缺陷」</b>（第 84 路 F84-5 实测）：仓内 258 个键
     * 不含 {@code %e} / {@code %g} / {@code %a} / {@code %tY} 这类转换符，所以把哑元换回「只有 Integer」
     * 时 693 例仍然全绿——现有数据观察不到差别。它守的是「将来有人加一条 {@code %e} 或 {@code %tY}
     * 模板」的情形：那时它给出正确个数，而不是把合法模板判成非法、把人引向错误方向。
     * 这类只有将来才生效的防线，价值全在「口径是否如实」，所以此处写明它现在测不出差别。</p>
     *
     * @return 所需实参个数；模板本身非法（如 {@code %q}）时返回 -1
     */
    private static int requiredArguments(String template) {
        int fewest = -1;
        for (Object sample : DUMMY_SAMPLES) {
            int count = smallestCountThatFormats(template, sample);
            if (count >= 0 && (fewest < 0 || count < fewest)) {
                fewest = count;
            }
        }
        if (fewest >= 0) {
            return fewest;
        }
        if (isStructurallyInvalid(template)) {
            return -1;
        }
        throw new AssertionError("模板的转换符组合超出哑元类型的覆盖范围，无法判定所需实参个数"
            + "（这不是「模板非法」的判定）：" + template);
    }

    /** 用同一种类型的哑元填满参数，找最小的成功个数；这种类型满足不了模板时返回 -1。 */
    private static int smallestCountThatFormats(String template, Object sample) {
        for (int count = 0; count <= MAX_ARGUMENTS; count++) {
            try {
                String.format(template, filled(count, sample));
                return count;
            } catch (java.util.MissingFormatArgumentException needsMoreArguments) {
                // 还差参数，继续加
            } catch (java.util.IllegalFormatException thisSampleTypeDoesNotFit) {
                return -1;
            }
        }
        return -1;
    }

    /**
     * 模板自身结构性错误（与实参类型无关）：未知转换符（{@code %q}）、没有前置参数的相对索引
     * （{@code %<s}）、非法索引（{@code %0$s}）等。（旧注释此处举过「索引与非索引混用」，第 86 路实测
     * 在 JDK 25 下不成立——{@code %s %1$s} 与 {@code %1$s %s} 都合法，已删。）
     *
     * <p>判据是「换遍哑元类型，有没有谁抛出<b>非</b> {@code IllegalFormatConversionException} 的格式化
     * 异常」——类型不匹配会随哑元类型改变而消失，结构错误不会。第 84 路 F84-4 实测：上一版只认
     * {@code UnknownFormatConversionException}，把 {@code %<s} / {@code %0$s} 误报成「哑元覆盖不到」，
     * 于是本该报「不是合法格式串」的键改报「请扩哑元表」——两条路都红，但指向的排查方向相反。</p>
     */
    private static boolean isStructurallyInvalid(String template) {
        for (Object sample : DUMMY_SAMPLES) {
            try {
                String.format(template, filled(STRUCTURE_PROBE_ARGUMENTS, sample));
                return false;
            } catch (java.util.IllegalFormatConversionException typeMismatch) {
                // 类型不匹配与结构无关，换下一种哑元
            } catch (java.util.IllegalFormatException structural) {
                return true;
            }
        }
        return false;
    }

    private static Object[] filled(int count, Object sample) {
        Object[] dummy = new Object[count];
        java.util.Arrays.fill(dummy, sample);
        return dummy;
    }

    /**
     * <b>全量语言键自检</b>：每个键的模板都必须是合法的 Java 格式串。
     *
     * <p>这是上一条的补充——上一条只覆盖 6 个硬编码的 HUD 键，而仓内有 258 个键。这里对每个键问一次
     * 「{@code requiredArguments} 能不能算出它需要的实参个数」，把整份语言文件里「模板自身写坏」
     * （未知转换符、格式串非法）的键一次扫出来。</p>
     *
     * <p>两种红要分开读：断言失败（返回 -1）＝模板含<b>未知转换符</b>这类与实参无关的结构错误；
     * 抛 {@link AssertionError} ＝ 模板的转换符组合超出哑元覆盖范围（见 {@code requiredArguments}）——
     * 后者不代表模板非法，而是本自检需要扩哑元表。</p>
     */
    @Test
    public void everyLanguageTemplateIsAWellFormedFormatString() {
        for (String locale : new String[] { "zh_CN", "en_US" }) {
            Map<String, String> entries = loadLocale(locale);
            assertTrue("语言文件为空：" + locale, entries.size() > 200);
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                assertTrue(locale + " 的 " + entry.getKey() + " 不是合法格式串（模板：" + entry.getValue() + "）",
                    requiredArguments(entry.getValue()) >= 0);
            }
        }
    }

    /**
     * 读语言表——<b>用生产解析器</b>，不自己解析。
     *
     * <p>第 83 路 F83-7 实测：手写 {@code key=value} 解析漏掉了装载期的
     * {@code %(\\d+\\$)?[\\d\\.]*[df]} → {@code %$1s} 改写（{@code %d} / {@code %5.2f} 会变成
     * {@code %s}），于是用例验的模板与玩家看到的模板不是同一个串。而 1.7.10 里这条规则本来就有
     * <b>两份实现</b>（{@code StringTranslate.parseLangFile} 与 {@code Locale.loadLocaleData}，字节码逐指令
     * 同形），这里用公开的那一份——再写第三份必然继续漂移。</p>
     */
    private static Map<String, String> loadLocale(String locale) {
        java.io.InputStream stream = CaptureStatusHudWiringTest.class.getResourceAsStream(
            "/assets/qz_architect/lang/" + locale + ".lang");
        if (stream == null) {
            throw new AssertionError("找不到语言文件：" + locale);
        }
        try {
            return net.minecraft.util.StringTranslate.parseLangFile(stream);
        } finally {
            try {
                stream.close();
            } catch (java.io.IOException closeFailure) {
                // 内容已经读完；关流失败不影响断言
            }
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
