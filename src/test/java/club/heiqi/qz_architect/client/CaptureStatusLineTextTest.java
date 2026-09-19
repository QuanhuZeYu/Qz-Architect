package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.junit.After;
import org.junit.Test;

import net.minecraft.client.resources.I18n;
import net.minecraft.client.resources.Locale;
import sun.misc.Unsafe;

/**
 * 捕获状态行的<b>端到端文案</b>：注入真实语言表，断言渲染结果逐字符正确。
 *
 * <p><b>为什么必须有它</b>：第 82 路 F82-3 实测——上一批修好的 {@code hud.preview}（模板 5 个占位符、
 * 实参补齐到 5 个）<b>零防线</b>：把第 5 个实参删掉，整树重编译后全量 685 例零失败。原因是那条自检
 * 用例只比对「模板 ↔ 一张硬编码的实参个数表」，而表与调用点是两份各自维护的数据——调用点改了，
 * 表不会跟着动。本类改为<b>直接驱动生产方法</b>：把真实语言表灌进 {@code I18n}，再调
 * {@link ClientBlueprintCaptureController#cornerLine} / {@link ClientBlueprintCaptureController#previewLine}，
 * 断言渲染出来的就是玩家会看到的那一行。</p>
 *
 * <p><b>怎么做到不跑 MC</b>：{@code I18n} 只持有静态的 {@code i18nLocale} 字段，{@code Locale} 只持有
 * 一个 {@code Map<String,String>}——用 {@link Unsafe} 分配空壳并写入真实词条即可，不需要语言管理器、
 * 资源包或 GL（沿用 {@code CapturePlatformWiringTest} 的空壳手法）。用例结束恢复原值，不污染其它用例。</p>
 *
 * <p><b>边界</b>：不校验字体度量与排版（那要实机）；也不覆盖所有 Screen 的文案（只覆盖捕获侧两条
 * 状态行——它们是本批次改动过的那两行）。</p>
 */
public class CaptureStatusLineTextTest {

    private static final Unsafe UNSAFE = unsafe();

    private Locale originalLocale;

    @After
    public void restoreLocale() throws Exception {
        setStaticField(I18n.class, "i18nLocale", originalLocale);
    }

    /** 角点状态行必须渲染出真实文案，而不是 {@code Format error: …}。 */
    @Test
    public void cornerLineRendersTheRealTemplate() throws Exception {
        installLocale("zh_CN");

        String line = ClientBlueprintCaptureController.cornerLine(12, 70, -31, "V");

        assertFalse("不得渲染成 Format error（模板与实参不匹配的典型症状）：" + line,
            line.startsWith("Format error"));
        assertTrue("角点坐标必须出现在行里：" + line, line.contains("12") && line.contains("70") && line.contains("-31"));
        assertTrue("键名必须出现在行里：" + line, line.contains("V"));
        assertEquals("渲染结果必须与模板逐字符对应（第 81 路 F81-2 就是在这里出的坏文案）",
            "第一角 12, 70, -31 · 再按 V 选第二角", line);
    }

    /**
     * 预览状态行必须渲染出真实文案——<b>本批次修的就是这一行</b>。
     *
     * <p>模板有 5 个占位符（三个尺寸 + 保存键 + 取消键），实参少一个就会渲染成
     * {@code Format error: 预览 %s x %s …}。这条断言在实参个数回退时当场变红。</p>
     */
    @Test
    public void previewLineRendersTheRealTemplate() throws Exception {
        installLocale("zh_CN");

        String line = ClientBlueprintCaptureController.previewLine(12L, 5L, 3L, "V");

        assertFalse("不得渲染成 Format error（实参个数回退时会命中这条）：" + line,
            line.startsWith("Format error"));
        assertEquals("渲染结果必须与模板逐字符对应",
            "预览 12 x 5 x 3 · 再按 V 保存 / 潜行 + V 取消", line);
    }

    /** 英文语言表同样要能渲染（两条模板的占位符个数必须与 zh_CN 一致）。 */
    @Test
    public void previewLineRendersInEnglishToo() throws Exception {
        installLocale("en_US");

        String line = ClientBlueprintCaptureController.previewLine(12L, 5L, 3L, "V");

        assertFalse("英文表同样不得出现 Format error：" + line, line.startsWith("Format error"));
        assertTrue("英文渲染必须带上三个尺寸：" + line,
            line.contains("12") && line.contains("5") && line.contains("3"));
    }

    /** 语言表不可用时必须降级而不是抛——这两条方法跑在 FML 事件派发链上（第 79 路 F79-3）。 */
    @Test
    public void bothLinesDegradeInsteadOfThrowingWhenLocalizationIsUnavailable() throws Exception {
        setStaticField(I18n.class, "i18nLocale", null);

        String corner = ClientBlueprintCaptureController.cornerLine(1, 2, 3, "V");
        String preview = ClientBlueprintCaptureController.previewLine(4L, 5L, 6L, "V");

        assertTrue("降级必须保留语言键：" + corner, corner.contains("qz_architect.hud.corner1"));
        assertTrue("降级必须保留语言键：" + preview, preview.contains("qz_architect.hud.preview"));
    }

    /** 把指定语言文件灌进 {@code I18n}（词条按 1.7.10 {@code Locale.loadLocaleData} 的同一规则处理）。 */
    private void installLocale(String localeName) throws Exception {
        Map<String, String> entries = new HashMap<String, String>();
        String resource = "/assets/qz_architect/lang/" + localeName + ".lang";
        BufferedReader reader = new BufferedReader(new InputStreamReader(
            CaptureStatusLineTextTest.class.getResourceAsStream(resource), StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                int split = line.indexOf('=');
                if (split > 0) {
                    entries.put(line.substring(0, split).trim(), line.substring(split + 1));
                }
            }
        } finally {
            reader.close();
        }

        Locale locale = (Locale) UNSAFE.allocateInstance(Locale.class);
        setInstanceField(locale, "field_135032_a", entries);
        originalLocale = currentLocale();
        setStaticField(I18n.class, "i18nLocale", locale);
    }

    private static Locale currentLocale() throws Exception {
        Field field = I18n.class.getDeclaredField("i18nLocale");
        field.setAccessible(true);
        return (Locale) field.get(null);
    }

    private static void setStaticField(Class<?> owner, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        UNSAFE.putObject(owner, UNSAFE.staticFieldOffset(field), value);
    }

    private static void setInstanceField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        UNSAFE.putObject(target, UNSAFE.objectFieldOffset(field), value);
    }

    private static Unsafe unsafe() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("本用例需要 sun.misc.Unsafe 注入语言表", failure);
        }
    }
}