package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.client.FeedbackChannel.Kind;

/**
 * 反馈通道判定的防线（第 73 路 R73-I3）。
 *
 * <p>两条判据：通道归属（关掉浮层就全走聊天栏；界面在屏优先 toast），以及「toast 不进聊天栏 ⇒ 必须显式留痕」
 * ——后者一旦被写反，玩家在界面里看到的失败就不会出现在日志里，而这正是批次 152 要消灭的盲区。</p>
 */
public class FeedbackChannelTest {

    @Test
    public void toastsOffSendsEverythingToChat() {
        assertEquals(Kind.CHAT, FeedbackChannel.resolve(false, true, true, true));
        assertEquals(Kind.CHAT, FeedbackChannel.resolve(false, false, false, false));
    }

    @Test
    public void onScreenSurfacesWinWhileToastsAreOn() {
        assertEquals(Kind.TOAST_PLACEMENT, FeedbackChannel.resolve(true, true, false, false));
        assertEquals(Kind.TOAST_BROWSER, FeedbackChannel.resolve(true, false, true, false));
        assertEquals("放置界面在屏时它优先", Kind.TOAST_PLACEMENT, FeedbackChannel.resolve(true, true, true, false));
        assertEquals(
            "投影面板在屏时必须走它自己的 toast，否则按了按钮面板里一点回声都没有",
            Kind.TOAST_PROJECTIONS,
            FeedbackChannel.resolve(true, false, false, true));
        assertEquals(Kind.CHAT, FeedbackChannel.resolve(true, false, false, false));
    }

    @Test
    public void toastChannelsDoNotReachChat() {
        assertTrue(FeedbackChannel.reachesChat(Kind.CHAT));
        assertFalse("toast 路径必须显式落日志，否则界面里的失败在日志中不存在", FeedbackChannel.reachesChat(Kind.TOAST_PLACEMENT));
        assertFalse("toast 路径必须显式落日志，否则界面里的失败在日志中不存在", FeedbackChannel.reachesChat(Kind.TOAST_BROWSER));
        assertFalse("toast 路径必须显式落日志，否则界面里的失败在日志中不存在",
            FeedbackChannel.reachesChat(Kind.TOAST_PROJECTIONS));
    }
}
