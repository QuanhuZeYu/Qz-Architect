package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;

/**
 * 服务端拒绝原因 → 玩家文案键：逐码覆盖。
 *
 * <p>第 78 路 F78-6 实测：把四条新文案键全改成错的值，全仓 643 例零反应。而这条映射正是裁定 ③
 * 「需要报告失败和原因」落在玩家眼前的那一步——映射错一位，细分码就白做了，玩家又只剩「失败了」。</p>
 */
public class CaptureFailureTextTest {

    @Test
    public void everyServerRejectionHasItsOwnMessageKey() {
        assertEquals("qz_architect.capture.chunk_unavailable",
            CaptureFailureText.messageKey(Status.CHUNK_UNLOADED));
        assertEquals("qz_architect.capture.chunk_load_timeout",
            CaptureFailureText.messageKey(Status.CHUNK_LOAD_TIMEOUT));
        assertEquals("qz_architect.capture.chunk_read_failed",
            CaptureFailureText.messageKey(Status.CHUNK_READ_FAILED));
        assertEquals("qz_architect.capture.chunk_budget_exceeded",
            CaptureFailureText.messageKey(Status.CHUNK_BUDGET_EXCEEDED));
        assertEquals("qz_architect.capture.world_changed",
            CaptureFailureText.messageKey(Status.WORLD_CHANGED));
    }

    /** 其余失败（含网络层自己造的）走通用文案：它们没有「哪一块」可指，不能借用区块类文案。 */
    @Test
    public void failuresWithoutABlockKeepTheGenericMessage() {
        assertEquals("qz_architect.capture.server_failed",
            CaptureFailureText.messageKey(Status.CAPTURE_FAILED));
        assertEquals("qz_architect.capture.server_failed",
            CaptureFailureText.messageKey(Status.NETWORK_FAILED));
        assertEquals("qz_architect.capture.server_failed",
            CaptureFailureText.messageKey(Status.INVALID_REQUEST));
        assertEquals("qz_architect.capture.server_failed",
            CaptureFailureText.messageKey(Status.OWNER_ONLY));
    }
}
