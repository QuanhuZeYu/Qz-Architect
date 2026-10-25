package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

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
 * <p><b>语言表来自生产解析器</b>（见 {@link LocaleFixture}）：测试不自己解析语言文件——手写解析漏掉
 * 生产的 {@code %d} → {@code %s} 改写，会让断言验在与运行时不同的模板上（第 83 路 F83-7）。</p>
 *
 * <p><b>为什么没有 {@code assertFalse(文本以 "Format error" 开头)}</b>：那是<b>死断言</b>——本类断言的是
 * 完整字符串，坏文案不可能等于期望值，前缀断言永远不会先红（第 83 路 F83-6 实测确认）。防线在
 * {@code assertEquals} 那一行本身。</p>
 *
 * <p><b>边界</b>：不校验字体度量与排版（那要实机）；也不覆盖所有 Screen 的文案（只覆盖捕获侧两条
 * 状态行——它们是本批次改动过的那两行）。</p>
 */
public class CaptureStatusLineTextTest {

    /** 角点状态行必须渲染出真实文案——<b>逐字符</b>，不是「包含坐标」这种弱判据。 */
    @Test
    public void cornerLineRendersTheRealTemplate() throws Exception {
        LocaleFixture locale = new LocaleFixture("zh_CN");
        try {
            assertEquals("渲染结果必须与模板逐字符对应（第 81 路 F81-2 就是在这里出的坏文案）",
                "第一角 12, 70, -31 · 实时 4 x 5 x 6 · 再按 V 锁定",
                ClientBlueprintCaptureController.cornerLine(12, 70, -31, 4L, 5L, 6L, "V"));
        } finally {
            locale.restore();
        }
    }

    /**
     * 预览状态行必须渲染出真实文案——<b>第 82 路修的就是这一行</b>。
     *
     * <p>模板有 7 个占位符（三个尺寸 + 微调轴 + 端点 + 保存键 + 取消键），实参少一个就会被
     * {@code Locale.formatMessage} 吞成 {@code "Format error: 预览 %s x %s …"}。第 83 路 M1 变异实测：
     * 删掉末尾的键名实参时红的就是本方法。</p>
     */
    @Test
    public void previewLineRendersTheRealTemplate() throws Exception {
        LocaleFixture locale = new LocaleFixture("zh_CN");
        try {
            assertEquals("渲染结果必须与模板逐字符对应",
                "预览 12 x 5 x 3 · 轴 Y+ · 滚轮扩缩 / Ctrl 换轴 / Alt 换端 · 再按 V 保存 / 潜行 + V 取消",
                ClientBlueprintCaptureController.previewLine(12L, 5L, 3L, "Y", "+", "V"));
        } finally {
            locale.restore();
        }
    }

    /** 英文模板同样是 7 个占位符：两个语言文件的实参口径必须一致，改一处要改两处。 */
    @Test
    public void previewLineRendersInEnglishToo() throws Exception {
        LocaleFixture locale = new LocaleFixture("en_US");
        try {
            assertEquals("英文渲染同样必须逐字符对应",
                "Preview 12 x 5 x 3 | axis Y+ | wheel resize / Ctrl axis / Alt end | press V to save / sneak + V to cancel",
                ClientBlueprintCaptureController.previewLine(12L, 5L, 3L, "Y", "+", "V"));
        } finally {
            locale.restore();
        }
    }

    /** 语言表不可用时必须降级而不是抛——这两条方法跑在 FML 事件派发链上（第 79 路 F79-3）。 */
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
