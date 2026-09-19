package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 反馈出口的降级防线：本地化不可用时也必须留下一行可读的现场。
 *
 * <p>纯 JVM 下没有语言表，正是这条降级路径的真实触发条件——它一旦抛异常，「玩家看到了什么」就永久丢失。</p>
 */
public class ClientFeedbackTest {

    @Test
    public void describeFallsBackToTheKeyWhenLocalizationIsUnavailable() {
        String text = ClientFeedback.describe("qz_architect.capture.limit_cells", 5120L, 4096L);

        assertFalse("降级文案不得为空", text == null || text.isEmpty());
        assertTrue("降级文案必须保留语言键以便过滤：" + text, text.contains("qz_architect.capture.limit_cells"));
        assertTrue("降级文案必须保留参数以便定位现场：" + text, text.contains("5120") && text.contains("4096"));
    }

    /**
     * 无参调用点的降级文案不得多出 {@code []} 尾巴。
     *
     * <p>第 81 路 F81-5 实测：{@code describe} 与 {@code I18n.format} 在「语言表已加载但键未命中」时
     * 不等价——后者返回键本身，前者判为「没译出来」并降级成「键 + 参数」，无参调用于是变成
     * {@code qz_architect.hud.saving []}。屏上那一个尾巴既不是参数也不是现场。</p>
     */
    @Test
    public void describeOmitsTheEmptyArgumentList() {
        String text = ClientFeedback.describe("qz_architect.hud.saving");

        assertFalse("降级文案不得为空", text == null || text.isEmpty());
        assertTrue("无参调用必须原样返回键，不得追加空参数表：" + text,
            text.equals("qz_architect.hud.saving"));
    }
}
