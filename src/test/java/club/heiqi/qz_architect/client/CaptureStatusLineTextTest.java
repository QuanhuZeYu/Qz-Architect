package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 捕获状态行的本地化降级：语言表不可用时保留语言键与参数，而不是把异常抛到 FML 派发链上。
 *
 * <p>不比对具体译文：{@code hud.corner1} / {@code hud.preview} 的措辞归语言资源，把整句抄进
 * 测试只会让改词变成回归。格式化失败本身由 {@code ClientFeedback.describe} 的
 * {@code "Format error: "} 前缀降级兜住，无需再靠字面快照。</p>
 */
public class CaptureStatusLineTextTest {

    /** 语言表不可用时必须降级而不是抛（第 79 路 F79-3）。 */
    @Test
    public void bothLinesDegradeInsteadOfThrowingWhenLocalizationIsUnavailable() throws Exception {
        LocaleFixture locale = LocaleFixture.unavailable();
        try {
            String corner = ClientBlueprintCaptureController.cornerLine(1, 2, 3, 1L, 1L, 1L, "V");
            String preview = ClientBlueprintCaptureController.previewLine(4L, 5L, 6L, "Y", "+", "V");

            assertTrue("降级必须保留语言键：" + corner, corner.contains("qz_architect.hud.corner1"));
            assertTrue("降级必须保留语言键：" + preview, preview.contains("qz_architect.hud.preview"));
        } finally {
            locale.restore();
        }
    }
}
