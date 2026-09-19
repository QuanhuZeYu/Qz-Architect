package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.EnumMap;
import java.util.Map;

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

    /**
     * <b>每个状态码都必须在映射表里有明确归属</b>——新增一个码时本用例当场变红，逼着表态。
     *
     * <p>第 79 路 M16 实测：给 {@code Status} 加第 10 个成员后，整树编译通过、661 例<b>全绿</b>。
     * 原因是两条映射用例都是<b>逐条硬列</b>已知的码，而 {@code switch} 的 {@code default} 会把新成员
     * 静默吞成通用文案——正是本仓被踩过两次的形状（第 78 路 F78-6「四条文案键全改错也零反应」）。
     * 遍历枚举之后，「新码落在哪一档」变成一道必须回答的题。</p>
     */
    @Test
    public void everyStatusHasADeclaredDestination() {
        Map<Status, String> expected = new EnumMap<Status, String>(Status.class);
        expected.put(Status.CHUNK_UNLOADED, "qz_architect.capture.chunk_unavailable");
        expected.put(Status.CHUNK_LOAD_TIMEOUT, "qz_architect.capture.chunk_load_timeout");
        expected.put(Status.CHUNK_READ_FAILED, "qz_architect.capture.chunk_read_failed");
        expected.put(Status.CHUNK_BUDGET_EXCEEDED, "qz_architect.capture.chunk_budget_exceeded");
        expected.put(Status.WORLD_CHANGED, "qz_architect.capture.world_changed");
        // 其余（含 SUCCESS）刻意归入通用文案：没有「哪一块」可指，不能借用区块类文案
        expected.put(Status.SUCCESS, "qz_architect.capture.server_failed");
        expected.put(Status.CAPTURE_FAILED, "qz_architect.capture.server_failed");
        expected.put(Status.NETWORK_FAILED, "qz_architect.capture.server_failed");
        expected.put(Status.INVALID_REQUEST, "qz_architect.capture.server_failed");
        expected.put(Status.OWNER_ONLY, "qz_architect.capture.server_failed");

        for (Status status : Status.values()) {
            assertTrue("新增状态码 " + status + " 必须在映射表里表态（专用文案或刻意归入通用文案）",
                expected.containsKey(status));
            assertEquals("状态码 " + status + " 的文案键与声明不符",
                expected.get(status), CaptureFailureText.messageKey(status));
        }
        assertEquals("映射表不得留下已删除状态码的陈旧条目",
            Status.values().length, expected.size());
    }
}
