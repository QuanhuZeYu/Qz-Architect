package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/**
 * {@link ClientFeedback#describe} 的<b>三条降级路径各一条防线</b>。
 *
 * <p><b>为什么必须分开测</b>：第 83 路实测——三类失败里只有第一类有覆盖：删掉「键未命中」判据（M9）
 * 或删掉「模板与实参不匹配」分支（M8），整树重编译后全量 690 例<b>零失败</b>。而这两条判据正是
 * {@code describe} 存在的理由：坏文案可以忍，静默不可以。</p>
 *
 * <p>第一类用「语言表不可用」的真实条件（纯 JVM）触发；后两类需要真实语言表，经 {@link LocaleFixture}
 * 由<b>生产解析器</b>装入——测试不自己解析语言文件（第 83 路 F83-7 的教训）。</p>
 */
public class ClientFeedbackTest {

    /** 第一类：语言表不可用（未加载 / 纯 JVM）——{@code I18n.format} 会直接解引用 null 抛 NPE。 */
    @Test
    public void describeFallsBackToTheKeyWhenLocalizationIsUnavailable() throws Exception {
        LocaleFixture locale = LocaleFixture.unavailable();
        try {
            String text = ClientFeedback.describe("qz_architect.capture.limit_cells", 5120L, 4096L);

            assertFalse("降级文案不得为空", text == null || text.isEmpty());
            assertTrue("降级文案必须保留语言键以便过滤：" + text,
                text.contains("qz_architect.capture.limit_cells"));
            assertTrue("降级文案必须保留参数以便定位现场：" + text,
                text.contains("5120") && text.contains("4096"));
        } finally {
            locale.restore();
        }
    }

    /**
     * 第二类：语言表已加载，但键不存在。
     *
     * <p>1.7.10 的 {@code Locale.translateKeyPrivate} 对未命中的键返回键本身，{@code describe} 据此判为
     * 「没译出来」并降级成「键 + 参数」——否则玩家会看到一串点分标识符当成正文。第 83 路 M9 变异
     * （删掉这个判据）此前零反应。</p>
     */
    @Test
    public void describeFallsBackWhenTheKeyIsMissing() throws Exception {
        LocaleFixture locale = new LocaleFixture("zh_CN");
        try {
            String text = ClientFeedback.describe("qz_architect.test.key_that_does_not_exist", 7L);

            assertEquals("键未命中时必须降级成「键 + 参数」：" + text,
                "qz_architect.test.key_that_does_not_exist [7]", text);
        } finally {
            locale.restore();
        }
    }

    /**
     * 无参调用点的降级文案不得多出 {@code []} 尾巴。
     *
     * <p>第 81 路 F81-5 实测：{@code describe} 与 {@code I18n.format} 在「键未命中」时不等价——后者返回键本身，
     * 前者判为「没译出来」并降级成「键 + 参数」，于是无参调用变成 {@code qz_architect.hud.saving []}。
     * 屏上那一个尾巴既不是参数也不是现场。</p>
     */
    @Test
    public void describeOmitsTheEmptyArgumentList() throws Exception {
        LocaleFixture locale = new LocaleFixture("zh_CN");
        try {
            String text = ClientFeedback.describe("qz_architect.test.key_that_does_not_exist");

            assertEquals("无参调用必须原样返回键，不得追加空参数表：" + text,
                "qz_architect.test.key_that_does_not_exist", text);
        } finally {
            locale.restore();
        }
    }

    /**
     * 第三类：模板需要 4 个实参，只给 1 个。
     *
     * <p>1.7.10 的 {@code Locale.formatMessage} 会把 {@code MissingFormatArgumentException} 吞成
     * {@code "Format error: " + 模板} 并当作正常文本返回——第 81 路 F81-2 实测：玩家进预览后 HUD 显示的
     * 就是这串东西，没有日志、没有用例变红。{@code describe} 识别该前缀后<b>留 WARN 并降级</b>。
     * 第 83 路 M8 变异（删掉这个分支）此前零反应。</p>
     */
    @Test
    public void describeDegradesAndLogsWhenTheTemplateDoesNotMatchTheArguments() throws Exception {
        LocaleFixture locale = new LocaleFixture("zh_CN");
        try {
            // attach 放在外层 try 之内：它若抛异常，language 表仍会被还原（第 84 路 F84-9 指出的窗口）
            CapturedWarnings warnings = CapturedWarnings.attach();
            try {
                String text = ClientFeedback.describe("qz_architect.hud.corner1", "只有一格");

                assertEquals("模板与实参不匹配时必须降级，而不是把 Format error 画到屏上：" + text,
                    "qz_architect.hud.corner1 [只有一格]", text);

                List<String> aboutThisKey = new ArrayList<String>();
                for (String message : warnings.messages) {
                    if (message.contains("qz_architect.hud.corner1")) {
                        aboutThisKey.add(message);
                    }
                }
                assertEquals("识别到坏文案必须留一条 WARN——坏文案可以忍，静默不可以：" + warnings.messages,
                    1, aboutThisKey.size());
            } finally {
                warnings.detach();
            }
        } finally {
            locale.restore();
        }
    }

    /**
     * 抓 {@code qz_architect} 这一个 logger 的日志消息（log4j2，本仓日志实现）。
     *
     * <p>只挂一个内存 Appender 并在 {@code finally} 里摘掉：logger 是进程级单例，夹具必须自己保证不污染
     * 其它用例。断言按内容过滤而不判「恰好一条」——无关的 WARN 不该让本用例红（第 82 路 F82-6 的教训，
     * 那一条正是「恰好 1 条」与无关 WARN 耦合）。</p>
     */
    private static final class CapturedWarnings extends org.apache.logging.log4j.core.appender.AbstractAppender {

        private final List<String> messages = new ArrayList<String>();

        private CapturedWarnings() {
            super("qz-test-feedback-capture", null, null);
        }

        @Override
        public void append(org.apache.logging.log4j.core.LogEvent event) {
            messages.add(event.getMessage().getFormattedMessage());
        }

        private static CapturedWarnings attach() {
            CapturedWarnings appender = new CapturedWarnings();
            appender.start();
            coreLogger().addAppender(appender);
            return appender;
        }

        private void detach() {
            coreLogger().removeAppender(this);
            stop();
        }

        private static org.apache.logging.log4j.core.Logger coreLogger() {
            return (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager
                .getLogger(club.heiqi.qz_architect.QzArchitect.MODID);
        }
    }
}
