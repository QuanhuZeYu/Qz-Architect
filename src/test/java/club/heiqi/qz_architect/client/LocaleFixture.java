package club.heiqi.qz_architect.client;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import net.minecraft.client.resources.I18n;
import net.minecraft.client.resources.Locale;

import sun.misc.Unsafe;

/**
 * 测试夹具：把真实语言表经<b>生产解析器</b>灌进 {@code I18n}，让用例能驱动生产格式化路径。
 *
 * <p><b>为什么不能自己解析</b>：第 83 路 F83-7 实测——测试里手写的 {@code key=value} 解析会与生产
 * <b>漂移</b>：本地化装载会把 {@code %(\d+\$)?[\d\.]*[df]} 改写成 {@code %$1s}（即 {@code %d} /
 * {@code %5.2f} 变成 {@code %s}），手写那份没有这一步，于是用例验的模板与玩家看到的模板根本不是同一个串。
 * 那不是「验得不够」，而是<b>验错了对象</b>。</p>
 *
 * <p><b>为什么直接调 private 方法</b>：1.7.10 里这条装载规则有<b>两份实现</b>——{@code StringTranslate.parseLangFile}
 * （public static）与 {@code Locale.loadLocaleData(InputStream)}（private），字节码逐指令同形（同样的
 * {@code Splitter.on('=').limit(2)}、同样的正则改写、同样的空行与 {@code #} 处理）。再写第三份必然继续漂移，
 * 所以本夹具反射调用 {@code loadLocaleData}——生产运行时实际执行的就是它。</p>
 *
 * <p><b>它在当前数据上是「口径做实」而不是「修当前缺陷」</b>（第 84 路 F84-6 实测）：258 个键里只有
 * 3 个 {@code chunk_*} 键的值会被装载期改写，而本夹具服务的断言都不涉及它们——把调用方换回手写解析，
 * 693 例仍然全绿。真正的收益是把「用例验的模板 == 玩家看到的模板」变成<b>结构事实</b>：手写那份不会
 * 随生产的改写规则演进，生产一改，测试就悄悄验错了对象，而且不会红。</p>
 *
 * <p><b>用法必须配对还原</b>：{@code i18nLocale} 是进程级静态字段，装了不还原会污染同 JVM 的其它用例
 * （本仓用例串行执行）。夹具用「构造时记住原值、{@link #restore()} 还原」，不用 {@code @After}，是为了让
 * 调用点就在 {@code try/finally} 里看得见。</p>
 */
final class LocaleFixture {

    private static final Unsafe UNSAFE = unsafe();

    /** 语言文件里合法词条的下界：低于它说明解析器根本没跑到，此时后面的断言验的是空表，必须响亮失败。 */
    private static final int MINIMUM_ENTRIES = 200;

    private final Locale original;

    /** 装入指定语言并切换 {@code I18n}；任何一步不成立都抛 {@link AssertionError}，不静默降级。 */
    LocaleFixture(String localeName) throws Exception {
        Locale installed = load(localeName);
        this.original = currentLocale();
        setStaticField(I18n.class, "i18nLocale", installed);
    }

    private LocaleFixture(Locale original) {
        this.original = original;
    }

    /** 摘掉语言表（纯 JVM / 语言管理器未就绪的真实条件），返回可还原的句柄。 */
    static LocaleFixture unavailable() throws Exception {
        Locale original = currentLocale();
        setStaticField(I18n.class, "i18nLocale", null);
        return new LocaleFixture(original);
    }

    /** 还原进入本夹具之前的 {@code i18nLocale}。 */
    void restore() throws Exception {
        setStaticField(I18n.class, "i18nLocale", original);
    }

    /** 造一个只装了语言表的 {@code Locale} 空壳，交给生产解析器填充。 */
    private static Locale load(String localeName) throws Exception {
        InputStream stream = LocaleFixture.class.getResourceAsStream(
            "/assets/qz_architect/lang/" + localeName + ".lang");
        if (stream == null) {
            throw new AssertionError("找不到语言文件：" + localeName);
        }

        Locale locale = (Locale) UNSAFE.allocateInstance(Locale.class);
        Map<String, String> entries = new HashMap<String, String>();
        setField(locale, "field_135032_a", entries);
        try {
            Method loadLocaleData = Locale.class.getDeclaredMethod("loadLocaleData", InputStream.class);
            loadLocaleData.setAccessible(true);
            loadLocaleData.invoke(locale, stream);
        } finally {
            stream.close();
        }
        // 解析器把词条 put 进的就是上面那个 map 实例，所以这里直接看得到结果。
        if (entries.size() < MINIMUM_ENTRIES) {
            throw new AssertionError(localeName + " 只装入 " + entries.size() + " 条词条（至少应有 "
                + MINIMUM_ENTRIES + " 条）：生产解析器没有跑起来，后面的断言会验在空表上");
        }
        return locale;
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

    private static void setField(Object target, String name, Object value) throws Exception {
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
            throw new AssertionError("本夹具需要 sun.misc.Unsafe 注入语言表", failure);
        }
    }
}
