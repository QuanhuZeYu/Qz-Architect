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
}
