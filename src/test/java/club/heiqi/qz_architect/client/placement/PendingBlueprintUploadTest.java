package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;
import club.heiqi.qz_architect.blueprint.io.QzbpCellRanges;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transfer.BlueprintDigest;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;

/**
 * 客户端上传节奏：协商前不发片、服务端位图覆盖本地进度、答复超时降级、总时限收口。
 *
 * <p>这一组防的是 2026-09-20 实机暴露的回归：服务端命中缓存并回了 {@code STATE_DONE}，客户端却早已
 * 开闸，白传 8 片（4 MiB）之后被服务端逐片丢弃。</p>
 *
 * <p>产片形态是<b>完整片帧</b>（ShardHeader 帧：片头＋完整 cell 边界载荷，设计 §8.1/§8.2）：夹具必须是
 * 真实 QZBP（可信解析即验证），断言按片帧解码校验 cell 边界与回程字节。</p>
 */
public class PendingBlueprintUploadTest {

    private static final long NEGOTIATION_TIMEOUT = 1_000L;
    private static final long TOTAL_TIMEOUT = 120_000L;
    private static final BlueprintDecodePolicy POLICY = BlueprintDecodePolicy.defaultPolicy();
    private static final int CELLS_PER_SHARD = 2;

    /** 四个 cell、每片两 cell ⇒ 恰两片（旧用例的"两片：一片满、一片尾巴"同形替换为完整 cell 边界）。 */
    private static final byte[] QZBP = qzbp();

    @Test
    public void nothingIsTransferredBeforeTheServerAnswers() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 0L);

        assertTrue(upload.shardsToSend(0L, 4, NEGOTIATION_TIMEOUT).isEmpty());
        assertTrue(upload.shardsToSend(NEGOTIATION_TIMEOUT - 1L, 4, NEGOTIATION_TIMEOUT).isEmpty());
    }

    @Test
    public void aMissingAnswerDegradesToBlindSending() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 0L);

        assertEquals(2, upload.shardsToSend(NEGOTIATION_TIMEOUT, 4, NEGOTIATION_TIMEOUT).size());
    }

    @Test
    public void aBackwardClockJumpDoesNotStallTheTransfer() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 0L);

        // 提交后时钟回拨一小时：窗口判据不能因此永远成立，否则不发片、不心跳、也不超时
        assertEquals(2, upload.shardsToSend(-3_600_000L, 4, NEGOTIATION_TIMEOUT).size());
    }

    @Test
    public void aDoneReplyEndsTheTransferForGood() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 0L);
        upload.onStatus(status(UploadStatus.STATE_DONE, 2), 10L);

        assertTrue(upload.isDone());
        assertTrue(upload.shardsToSend(TOTAL_TIMEOUT, 4, NEGOTIATION_TIMEOUT).isEmpty());
    }

    @Test
    public void theServerBitmapOverwritesLocalProgress() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 0L);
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
    public void aSentShardIsNotOfferedTwice() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 0L);
        for (ShardFrame shard : upload.shardsToSend(NEGOTIATION_TIMEOUT, 4, NEGOTIATION_TIMEOUT)) {
            upload.markSent(shard.getShardIndex(), 2L);
        }

        assertTrue(upload.shardsToSend(3L, 4, NEGOTIATION_TIMEOUT).isEmpty());
    }

    /**
     * 产片是完整片帧：片头声明的 cell 区间落在完整 cell 边界，payloadOf 回程字节与档案区间逐字一致。
     *
     * <p>取代旧的"每片装自己那一段字节"断言：字节切片口径被统一 cell 计划替代后，"片里装对了什么"
     * 的判据是 cell 边界＋逐字回程，而不是固定字节偏移。</p>
     */
    @Test
    public void eachFrameCarriesCompleteCellBoundariesAndArchiveBytes() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 0L);
        QzbpCellRanges ranges = QzbpCellRanges.scan(QZBP, POLICY);

        List<ShardFrame> frames = upload.shardsToSend(NEGOTIATION_TIMEOUT, 4, NEGOTIATION_TIMEOUT);
        assertEquals(2, frames.size());
        byte[] reassembled = new byte[QZBP.length];
        System.arraycopy(intent().getHeaderBytes(), 0, reassembled, 0, intent().getHeaderBytes().length);
        int cursor = intent().getHeaderBytes().length;
        for (int shard = 0; shard < frames.size(); shard++) {
            ShardFrame frame = frames.get(shard);
            byte[] wire = frame.getPayload();
            ShardHeader header = ShardHeader.decode(wire);
            // 完整 cell 边界：第 shard 片恰覆盖 [2*shard, 2*shard+2) 个 cell
            assertEquals(header.shardCount(), 2);
            assertEquals(shard * 2L, header.fromCell());
            assertEquals(shard * 2L + 2L, header.toCell());
            byte[] payload = ShardHeader.payloadOf(wire);
            QzbpCellRanges.Range range = ranges.rangeOf(header.fromCell(), header.toCell());
            assertArrayEquals(
                Arrays.copyOfRange(QZBP, (int) range.offset(), (int) range.offset() + range.length()),
                payload);
            System.arraycopy(payload, 0, reassembled, cursor, payload.length);
            cursor += payload.length;
            assertArrayEquals(digest(), frame.getDigest());
        }
        // 回程字节逐字一致：头部＋全部片载荷＝整档
        assertArrayEquals(QZBP, reassembled);
    }

    @Test
    public void thePingClockRestartsOnEverySignOfLife() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 0L);

        assertFalse(upload.isPingDue(14_999L, 15_000L));
        assertTrue(upload.isPingDue(15_001L, 15_000L));
        upload.markSent(0, 20_000L);
        assertFalse(upload.isPingDue(30_000L, 15_000L));
    }

    @Test
    public void theTotalTimeoutClosesTheUpload() throws Exception {
        PendingBlueprintUpload upload = new PendingBlueprintUpload(intent(), QZBP, 1_000L);

        assertFalse(upload.isExpired(1_000L + TOTAL_TIMEOUT, TOTAL_TIMEOUT));
        assertTrue(upload.isExpired(1_001L + TOTAL_TIMEOUT, TOTAL_TIMEOUT));
    }

    // ------------------------------------------------------------------ 工具

    private static CreateIntent intent() throws Exception {
        byte[] headerBytes = Arrays.copyOfRange(QZBP, 0, QzbpCellRanges.scan(QZBP, POLICY).headerBytes());
        return new CreateIntent(
            42L, -1, 10, 64, -20, true, PlacementMode.SKIP_UNPLACEABLE,
            OrthogonalTransform.identity(), digest(), QZBP.length,
            QzbpCellRanges.scan(QZBP, POLICY).cellCount(), CELLS_PER_SHARD, headerBytes);
    }

    private static UploadStatus status(int state, int shardCount) {
        return status(state, shardCount, new BitSet(shardCount));
    }

    private static UploadStatus status(int state, int shardCount, BitSet received) {
        return new UploadStatus(42L, state, shardCount, received);
    }

    private static byte[] digest() {
        return BlueprintDigest.sha256(QZBP);
    }

    /** 真实 QZBP 夹具：产片前要做可信解析（解析即验证），伪字节过不了这道门。 */
    private static byte[] qzbp() {
        try {
            return IndexedBlueprintTest.encodedCells(4);
        } catch (Exception failure) {
            throw new IllegalStateException("Could not encode the QZBP fixture", failure);
        }
    }
}
