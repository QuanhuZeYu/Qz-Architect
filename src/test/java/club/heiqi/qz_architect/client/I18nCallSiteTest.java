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
 * 全仓架构防线：<b>只有 {@link ClientFeedback} 直接引用 {@code I18n}</b>。
 *
 * <p><b>为什么要有它</b>：第 83 路 F83-2 实测——把放置屏里全部 39 处 {@code ClientFeedback.describe}
 * 改回 {@code I18n.format}，整树重编译后全量 690 例<b>零失败</b>。第 82 路的「全仓统一出口」是那批的
 * headline 改动，而它没有任何防线：下一个人在任何类里写一句 {@code I18n.format} 谁也拦不住，
 * 而它可能又落在 FML 事件派发链上——1.7.10 的 {@code EventBus.post} 是「记录后重新抛出」，一次
 * 本地化 NPE 会打断<b>该 tick 的后续监听者</b>（第 79 路 F79-3 实测）。</p>
 *
 * <p><b>为什么这条防线是「扫字节码」而不是「扫源码」</b>：源码形态无穷（换行、注释、字符串、静态导入、
 * 全限定名直呼……），而 class 常量池里的 {@code net/minecraft/client/resources/I18n} 是<b>编译产物
 * 事实</b>——没真正引用它的 import 不会进常量池，注释更不会。这条断言因此不可能被「换个写法」绕过。
 * 前四路审查反复出现的形状是「边界只画到当时改的那个类」，而这条防线<b>没有画边界</b>：它扫全部类。</p>
 *
 * <p><b>它不检查什么</b>：不检查「玩家可见文本是否都走了 describe」——那本来就不是承诺，聊天栏
 * （{@code ChatComponentTranslation} 在渲染期格式化）、物品 tooltip（{@code StatCollector}）与服务端
 * 通知各有通道。承诺的准确范围见 {@code ClientFeedback} 类注释。</p>
 */
public class I18nCallSiteTest {

    /** {@code I18n} 在 class 常量池里的形态（类描述符与全限定名都含这段 ASCII 文本）。 */
    private static final String I18N_INTERNAL_NAME = "net/minecraft/client/resources/I18n";

    /** 唯一被允许引用 {@code I18n} 的类（含其内部类，若有）。 */
    private static final String EXEMPT_PREFIX = "club/heiqi/qz_architect/client/ClientFeedback";

    @Test
    public void onlyClientFeedbackReferencesI18n() throws Exception {
        File classesRoot = new File(ClientFeedback.class.getProtectionDomain().getCodeSource()
            .getLocation().toURI());
        assertTrue("本用例假定 main 类以目录形式加载（Gradle 默认的 build/classes/java/main），实际是："
            + classesRoot, classesRoot.isDirectory());

        List<String> offenders = new ArrayList<String>();
        collect(classesRoot, classesRoot, offenders);

        assertEquals("除 ClientFeedback 外，任何类都不得直接引用 I18n。要格式化玩家可见文本请走"
            + " ClientFeedback.describe——它本地化失败时降级而不是抛，落在 FML 派发链上也不会打断该 tick"
            + " 的后续监听者（第 79 路 F79-3）。违规类：", Collections.<String>emptyList(), offenders);
    }

    private static void collect(File root, File current, List<String> offenders) throws Exception {
        File[] children = current.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collect(root, child, offenders);
            } else if (child.getName().endsWith(".class")) {
                String relative = root.toURI().relativize(child.toURI()).getPath();
                if (relative.startsWith(EXEMPT_PREFIX)) {
                    continue;
                }
                if (referencesI18n(child)) {
                    offenders.add(relative);
                }
            }
        }
    }

    /** 在 class 字节里找常量池中的 {@code I18n} 引用——ISO-8859-1 解码不会破坏其中的 ASCII 片段。 */
    private static boolean referencesI18n(File classFile) throws Exception {
        String bytes = new String(Files.readAllBytes(classFile.toPath()), StandardCharsets.ISO_8859_1);
        return bytes.contains(I18N_INTERNAL_NAME);
    }
}
