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
 * <h3>覆盖边界（第 84 路 F84-1：上一版 javadoc 写「不可能被『换个写法』绕过」，被实测证伪，此处按实测重写）</h3>
 *
 * <p>这一条要说清楚，否则它会被读成比实际更强的保证：</p>
 * <ul>
 *   <li><b>抓得到</b>（【实测】第 84 路逐条造过变体）：直接调用、{@code I18n::format} 方法引用、
 *       {@code import static ...I18n.format} 静态导入、类型引用（继承 / 字段 / 参数 / 返回类型）；
 *       以及反射的<b>字面量</b>写法 {@code Class.forName("net.minecraft.client.resources.I18n")}
 *       ——靠的是同时匹配<b>点分</b>形态。</li>
 *   <li><b>抓不到</b>（【实测】同样造过变体）：把名字<b>拼接</b>出来的反射（{@code "net.minecraft."
 *       + "client.resources.I18n"}）、从配置或资源里读来的名字、只经 {@code MethodHandles} 的间接路径。
 *       静态扫描对这类构造没有可靠判据，加启发式只会把误报一起放大——这是<b>能力边界</b>，
 *       不是待修的缺陷。</li>
 *   <li><b>可能误报</b>：类里只是<b>提到</b>这些名字（字符串常量、诊断日志）而不调用它们。
 *       当前 main 实测 0 命中，本仓没有这种类；将来若出现，按「确实没调用」人工判断，
 *       而不是放宽判据。</li>
 * </ul>
 *
 * <p><b>为什么连 {@code Locale} 与 {@code StringTranslate} 一起禁</b>：它们是被 {@code I18n}
 * 包住的那一层。{@code Locale.formatMessage} 同样会把格式化异常吞成 {@code "Format error: " + 模板}
 * 并当作正常文本返回，同样不经本类的降级保护——绕过 {@code I18n} 直接用它，等于绕过整条防线。
 * 需要这一层的新能力时，正确做法是在 {@link ClientFeedback} 上开一个转发（那里是唯一出口），
 * 而不是在业务类里直连。</p>
 */
public class I18nCallSiteTest {

    /** 禁引用的本地化入口，<b>斜杠内部名</b>（类引用与描述符用的就是它）。 */
    private static final String[] FORBIDDEN_INTERNAL_NAMES = {
        "net/minecraft/client/resources/I18n",
        "net/minecraft/client/resources/Locale",
        "net/minecraft/util/StringTranslate",
    };

    /** 同上的<b>点分形态</b>——反射只认它，只匹配斜杠形态时反射变体会整个漏掉（第 84 路 F84-1）。 */
    private static final String[] FORBIDDEN_QUALIFIED_NAMES = {
        "net.minecraft.client.resources.I18n",
        "net.minecraft.client.resources.Locale",
        "net.minecraft.util.StringTranslate",
    };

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
            if (!child.getName().endsWith(".class") || isExempt(child.getName())) {
                continue;
            }
            if (touchesLocalization(child)) {
                offenders.add(root.toURI().relativize(child.toURI()).getPath());
            }
        }
    }

    /**
     * 豁免判定用<b>文件名精确匹配</b>，不用路径前缀——第 84 路 F84-2 实测：前缀匹配会连
     * {@code ClientFeedbackSneaky.class} 一起放过。
     */
    private static boolean isExempt(String fileName) {
        return fileName.equals("ClientFeedback.class") || fileName.startsWith("ClientFeedback$");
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
