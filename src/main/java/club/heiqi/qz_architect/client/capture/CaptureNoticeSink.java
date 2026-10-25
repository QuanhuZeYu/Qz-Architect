package club.heiqi.qz_architect.client.capture;

/**
 * 捕获完成／失败的世界内通知出口。
 *
 * <p>控制器只负责说「发生了什么」，怎么显示归 HUD（当前实现是 UILib 的 Toast 区）；
 * 未接出口时保留聊天栏回执，不因展示层缺席而丢掉业务结论。</p>
 */
public interface CaptureNoticeSink {

    /**
     * @param error  是否失败
     * @param title  标题（已本地化）
     * @param detail 正文（已本地化）
     */
    void captureNotice(boolean error, String title, String detail);
}
