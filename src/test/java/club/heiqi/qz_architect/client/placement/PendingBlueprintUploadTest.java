package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.BitSet;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transfer.UploadPlan;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;

/**
 * 客户端上传节奏：协商前不发片、服务端位图覆盖本地进度、答复超时降级、总时限收口。
 *
 * <p>这一组防的是 2026-09-20 实机暴露的回归：服务端命中缓存并回了 {@code STATE_DONE}，客户端却早已
 * 开闸，白传 8 片（4 MiB）之后被服务端逐片丢弃。</p>
 */
public class PendingBlueprintUploadTest {

    private static final long NEGOTIATION_TIMEOUT = 1_000L;
    private static final long TOTAL_TIMEOUT = 120_000L;
    private static final int TAIL_BYTES = 100;

    /** 两片：一片满 {@link UploadPlan#SHARD_BYTES}，一片只剩尾巴。 */
    private static final byte[] QZBP = payload(UploadPlan.SHARD_BYTES + TAIL_BYTES);

    @Test
    public void nothingIsTransferredBeforeTheServerAnswers() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 0L);

        assertTrue(upload.shardsToSend(0L, 4, NEGOTIATION_TIMEOUT).isEmpty());
        assertTrue(upload.shardsToSend(NEGOTIATION_TIMEOUT - 1L, 4, NEGOTIATION_TIMEOUT).isEmpty());
    }

    @Test
    public void aMissingAnswerDegradesToBlindSending() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 0L);

        assertEquals(2, upload.shardsToSend(NEGOTIATION_TIMEOUT, 4, NEGOTIATION_TIMEOUT).size());
    }

    @Test
    public void aBackwardClockJumpDoesNotStallTheTransfer() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 0L);

        // 提交后时钟回拨一小时：窗口判据不能因此永远成立，否则不发片、不心跳、也不超时
        assertEquals(2, upload.shardsToSend(-3_600_000L, 4, NEGOTIATION_TIMEOUT).size());
    }

    @Test
    public void aDoneReplyEndsTheTransferForGood() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 0L);
        upload.onStatus(status(UploadStatus.STATE_DONE, 2), 10L);

        assertTrue(upload.isDone());
        assertTrue(upload.shardsToSend(TOTAL_TIMEOUT, 4, NEGOTIATION_TIMEOUT).isEmpty());
    }

    @Test
    public void theServerBitmapOverwritesLocalProgress() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 0L);
        upload.markSent(0, 1L);
        upload.markSent(1, 1L);
        BitSet received = new BitSet(2);
        received.set(0);
        upload.onStatus(status(UploadStatus.STATE_NEED_SHARDS, 2, received), 10L);

        // 服务端说它只收到了第 0 片：第 1 片必须补发，而不是"本地记过就跳过"
        List<ShardFrame> shards = upload.shardsToSend(20L, 4, NEGOTIATION_TIMEOUT);
        assertEquals(1, shards.size());
        assertEquals(1, shards.get(0).getShardIndex());
    }

    @Test
    public void aSentShardIsNotOfferedTwice() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 0L);
        for (ShardFrame shard : upload.shardsToSend(NEGOTIATION_TIMEOUT, 4, NEGOTIATION_TIMEOUT)) {
            upload.markSent(shard.getShardIndex(), 2L);
        }

        assertTrue(upload.shardsToSend(3L, 4, NEGOTIATION_TIMEOUT).isEmpty());
    }

    @Test
    public void eachShardCarriesItsOwnSlice() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 0L);

        List<ShardFrame> shards = upload.shardsToSend(NEGOTIATION_TIMEOUT, 4, NEGOTIATION_TIMEOUT);
        assertEquals(2, shards.size());
        assertEquals(UploadPlan.SHARD_BYTES, shards.get(0).getPayload().length);
        assertEquals(TAIL_BYTES, shards.get(1).getPayload().length);
        assertEquals(QZBP[0], shards.get(0).getPayload()[0]);
        assertEquals(QZBP[UploadPlan.SHARD_BYTES], shards.get(1).getPayload()[0]);
        assertArrayEquals(digest(), shards.get(1).getDigest());
    }

    @Test
    public void thePingClockRestartsOnEverySignOfLife() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 0L);

        assertFalse(upload.isPingDue(14_999L, 15_000L));
        assertTrue(upload.isPingDue(15_001L, 15_000L));
        upload.markSent(0, 20_000L);
        assertFalse(upload.isPingDue(30_000L, 15_000L));
    }

    @Test
    public void theTotalTimeoutClosesTheUpload() {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(QZBP.length), QZBP, 1_000L);

        assertFalse(upload.isExpired(1_000L + TOTAL_TIMEOUT, TOTAL_TIMEOUT));
        assertTrue(upload.isExpired(1_001L + TOTAL_TIMEOUT, TOTAL_TIMEOUT));
    }

    // ------------------------------------------------------------------ 工具

    private static CreateIntent intent(long totalBytes) {
        return new CreateIntent(
            42L, -1, 10, 64, -20, true, PlacementMode.SKIP_UNPLACEABLE,
            OrthogonalTransform.identity(), null, digest(), totalBytes);
    }

    private static UploadStatus status(int state, int shardCount) {
        return status(state, shardCount, new BitSet(shardCount));
    }

    private static UploadStatus status(int state, int shardCount, BitSet received) {
        return new UploadStatus(42L, state, shardCount, received);
    }

    private static byte[] digest() {
        byte[] bytes = new byte[BlueprintPlacementProtocol.DIGEST_BYTES];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i + 1);
        }
        return bytes;
    }

    /** 每个下标一个固定字节：断言"片里装的是它自己那一段"时不必再拷一份完整 qzbp。 */
    private static byte[] payload(int length) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (i * 31 + 7);
        }
        return bytes;
    }
}
