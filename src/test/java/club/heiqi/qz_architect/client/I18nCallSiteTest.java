package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/**
 * 全仓架构防线：本地化入口只有 {@link ClientFeedback} 能碰。
 *
 * <p><b>为什么要有它</b>：第 83 路 F83-2 实测——把放置屏里全部 39 处 {@code ClientFeedback.describe}
 * 改回 {@code I18n.format}，整树重编译后全量 690 例<b>零失败</b>。第 82 路的「全仓统一出口」是那批的
 * headline 改动，而它没有任何防线：下一个人在任何类里写一句 {@code I18n.format} 谁也拦不住，
 * 而它可能又落在 FML 事件派发链上——1.7.10 的 {@code EventBus.post} 是「记录后重新抛出」，一次
 * 本地化 NPE 会打断<b>该 tick 的后续监听者</b>（第 79 路 F79-3 实测）。</p>
 *
 * <p><b>为什么扫字节码而不是扫源码</b>：源码形态无穷（换行、注释、静态导入、全限定名直呼……），
 * 而常量池里的内部名是<b>编译产物事实</b>——没真正引用它的 import 不会进常量池，注释更不会。
 * 前四路反复出现的形状是「边界只画到当时改的那个类」，而这条防线<b>没有画边界</b>：它扫全部类。</p>
 *
 * <h3>覆盖边界（只写造过变体的结论，并标明证据来自哪一路）</h3>
 *
 * <p>这一节被推翻过两次，两次都是因为写了没验证过的绝对化措辞：第一版写「不可能被『换个写法』
 * 绕过」，第 84 路实测证伪；第二版把「拼接构造」列进「抓不到」，第 85 路实测证伪（两个字面量相拼会
 * 被 javac 常量折叠）。所以现在每条都标出处，且不再写「不可能」。</p>
 * <ul>
 *   <li><b>抓得到</b>（【实测】第 85 路逐条造过变体）：直接调用、{@code I18n::format} 方法引用、
 *       {@code import static ...I18n.format} 静态导入、类型引用（继承 / 字段 / 参数 / 返回类型）。
 *       反射的<b>字面量</b>写法 {@code Class.forName("net.minecraft.client.resources.I18n")} 也抓得到
 *       ——靠同时匹配<b>点分</b>形态；第 84 路测出它在「只有斜杠匹配」时存活，本批补点分后被杀。</li>
 *   <li><b>也抓得到：两个字面量常量相拼</b>（{@code "net.minecraft." + "client.resources.I18n"}）。
 *       这是第 85 路推翻本注释第二版的地方：javac 做<b>编译期常量折叠</b>，拼出来的完整点分名照样进
 *       常量池（{@code javap -v} 可见），所以它<b>不是</b>防线的漏洞。</li>
 *   <li><b>抓不到</b>（【实测】第 85 路）：名字由<b>变量</b>或运行时来源拼出
 *       （{@code new String("net.minecraft.") + ...}、从配置 / 资源里读来的名字、只经
 *       {@code MethodHandles} 的间接路径）。静态扫描对这类构造没有可靠判据，加启发式只会把误报
 *       一起放大——这是<b>能力边界</b>，不是待修的缺陷。</li>
 *   <li><b>可能误报</b>（【实测】第 85 路造过点分与斜杠两种形态）：类里只是<b>提到</b>这些名字
 *       （字符串常量、诊断日志）而不调用它们。当前 main 实测 0 命中（429 class / 1 豁免 / 428 扫描）；
 *       将来若出现，按「确实没调用」人工判断，而不是放宽判据。</li>
 * </ul>
 *
 * <p><b>为什么把 {@code Locale} 一起禁</b>：{@code Locale.formatMessage} 同样会把格式化异常吞成
 * {@code "Format error: " + 模板} 并当作正常文本返回，同样不经本类的降级保护——绕过 {@code I18n}
 * 直接用它，等于绕过整条防线。<b>但 {@code StringTranslate} 不在 {@code I18n} 的持有链上</b>
 * （{@code I18n} 只持有 {@code Locale}，第 85 路核实）；一并禁它是因为它是同一套词条装载的另一份
 * 实现（{@code parseLangFile}，见 {@code LocaleFixture} 的注释），直连它同样绕开出口。</p>
 *
 * <p><b>已登记、但本防线未覆盖的同类旁路</b>：{@code StatCollector.translateToLocalFormatted} 也会把
 * {@code IllegalFormatException} 吞成 {@code "Format error:" + 模板}（注意它<b>没有</b>那个空格，与
 * {@code Locale} 的形态不同）。本防线<b>不</b>纳入 {@code StatCollector}：它是原版另一套本地化通道，
 * 物品 tooltip（{@code ArchitectItems}）走的正是它，属已登记的玩家可见文本通道；要收口得先给
 * {@link ClientFeedback} 加对应转发，那是另一批的事。同理，「新能力经 {@code ClientFeedback} 转发」
 * 说的是<b>本仓口径</b>——{@code StatCollector.canTranslate} 是原版已有的转发，不在此列。</p>
 */
public class I18nCallSiteTest {

    /** 禁引用的本地化入口，<b>斜杠内部名</b>（类引用与描述符用的就是它）。 */
    private static final String[] FORBIDDEN_INTERNAL_NAMES = {
        "net/minecraft/client/resources/I18n",
        "net/minecraft/client/resources/Locale",
        "net/minecraft/util/StringTranslate",
    };

    /** 同上的<b>点分形态</b>——反射只认它；只匹配斜杠形态时反射变体会整个漏掉（第 84 路 F84-1）。 */
    private static final String[] FORBIDDEN_QUALIFIED_NAMES = {
        "net.minecraft.client.resources.I18n",
        "net.minecraft.client.resources.Locale",
        "net.minecraft.util.StringTranslate",
    };

    /**
     * 唯一被允许引用本地化入口的类（完整相对路径）。
     *
     * <p><b>刻意不放宽到 {@code ClientFeedback$} 前缀</b>：那会放过同包下形如 {@code ClientFeedback$X}
     * 的<b>顶层</b>类（{@code $} 是合法标识符字符，第 85 路 F85-2 实测这一形态存活）。本类当前没有
     * 内部类，精确匹配就够；将来它若出现内部类，本防线会红并点名 {@code ClientFeedback$1.class}——
     * 那时按需扩展（例如解析 class 的 {@code InnerClasses} 属性），而不是现在先把口子开大。</p>
     */
    private static final String EXEMPT_CLASS = "club/heiqi/qz_architect/client/ClientFeedback.class";

    @Test
    public void onlyClientFeedbackUsesLocalization() throws Exception {
        File classesRoot = new File(ClientFeedback.class.getProtectionDomain().getCodeSource()
            .getLocation().toURI());
        assertTrue("本用例假定 main 类以目录形式加载（Gradle 默认的 build/classes/java/main），实际是："
            + classesRoot, classesRoot.isDirectory());

        List<String> offenders = new ArrayList<String>();
        collect(classesRoot, classesRoot, offenders);

        assertEquals("除 ClientFeedback 外，任何类都不得直接引用本地化入口（I18n / Locale /"
            + " StringTranslate）。要格式化玩家可见文本请走 ClientFeedback.describe——它本地化失败时降级"
            + "而不是抛，落在 FML 派发链上也不会打断该 tick 的后续监听者（第 79 路 F79-3）。违规类：",
            Collections.<String>emptyList(), offenders);
    }

    private static void collect(File root, File current, List<String> offenders) throws Exception {
        File[] children = current.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collect(root, child, offenders);
                continue;
            }
            String relative = root.toURI().relativize(child.toURI()).getPath();
            if (!child.getName().endsWith(".class") || isExempt(relative)) {
                continue;
            }
            if (touchesLocalization(child)) {
                offenders.add(relative);
            }
        }
    }

    /**
     * 豁免判定锚在<b>完整相对路径</b>上，豁免 {@code ClientFeedback} 自己与它的内部类
     * （<b>整类豁免</b>——它新增对 {@code Locale} 的直连也放过，这是设计意图：出口内部本来就该能碰
     * 这些入口）。
     *
     * <p>三版判据都被实测打回过，这里是第三版：<b>路径前缀</b>会放过 {@code ClientFeedbackSneaky.class}
     * （同包同前缀，第 84 路 F84-2）；<b>只看文件名</b>会放过别包的 {@code ClientFeedback.class}
     * （第 85 路 F85-2）；<b>文件名 + {@code $} 前缀</b>仍会放过同包的顶层类
     * {@code ClientFeedback$Sneaky.class}（同一路 MH3），所以现在只认<b>完整相对路径的精确相等</b>。</p>
     */
    private static boolean isExempt(String relativePath) {
        return relativePath.equals(EXEMPT_CLASS);
    }

    /** 在 class 字节里找禁引用的两种形态——ISO-8859-1 解码不会破坏其中的 ASCII 片段。 */
    private static boolean touchesLocalization(File classFile) throws Exception {
        String bytes = new String(Files.readAllBytes(classFile.toPath()), StandardCharsets.ISO_8859_1);
        for (String name : FORBIDDEN_INTERNAL_NAMES) {
            if (bytes.contains(name)) {
                return true;
            }
        }
        for (String name : FORBIDDEN_QUALIFIED_NAMES) {
            if (bytes.contains(name)) {
                return true;
            }
        }
        return false;
    }
}
