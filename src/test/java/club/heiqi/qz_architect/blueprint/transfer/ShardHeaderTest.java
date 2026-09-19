package club.heiqi.qz_architect.blueprint.transfer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;

/**
 * 片头编解码的纯逻辑用例（S7-1）。
 *
 * <p>钉住：往返一致、帧携带载荷且可校验、篡改与畸形帧按类型拒绝（片头是不可信输入）、非法入参 fail-fast。</p>
 */
public class ShardHeaderTest {

    @Test
    public void headersRoundTrip() throws Exception {
        ShardHeader header = ShardHeader.of(2, 7, 128L, 192L, 4096, 0xDEADBEEFL);
        ShardHeader decoded = ShardHeader.decode(header.encode());
        assertEquals(2, decoded.shardIndex());
        assertEquals(7, decoded.shardCount());
        assertEquals(128L, decoded.fromCell());
        assertEquals(192L, decoded.toCell());
        assertEquals(4096, decoded.payloadBytes());
        assertEquals(0xDEADBEEFL, decoded.checksum());
    }

    @Test
    public void framesCarryThePayloadAndItsChecksum() throws Exception {
        byte[] payload = new byte[] { 1, 2, 3, 4, 5 };
        ShardHeader header = ShardHeader.of(0, 1, 0L, 1L, payload.length, ShardHeader.crc32(payload));
        byte[] frame = header.frame(payload);
        ShardHeader decoded = ShardHeader.decode(frame);
        assertEquals(payload.length, decoded.payloadBytes());
        assertEquals(ShardHeader.crc32(payload), decoded.checksum());
        assertArrayEquals(payload, ShardHeader.payloadOf(frame));
    }

    @Test
    public void aTamperedPayloadIsRejected() {
        byte[] payload = new byte[] { 9, 9, 9 };
        ShardHeader header = ShardHeader.of(0, 1, 0L, 1L, payload.length, ShardHeader.crc32(payload));
        byte[] frame = header.frame(payload);
        frame[frame.length - 1] = 7;
        assertThrows(BlueprintFormatException.class, () -> ShardHeader.payloadOf(frame));
    }

    @Test
    public void malformedFramesAreRejected() {
        assertThrows(BlueprintFormatException.class, () -> ShardHeader.decode(new byte[] { 1, 2, 3 }));
        byte[] good = ShardHeader.of(0, 1, 0L, 1L, 0, 0L).encode();
        byte[] badMagic = good.clone();
        badMagic[0] = (byte) 0xFF;
        assertThrows(BlueprintFormatException.class, () -> ShardHeader.decode(badMagic));
        byte[] truncated = new byte[good.length - 1];
        System.arraycopy(good, 0, truncated, 0, truncated.length);
        assertThrows(BlueprintFormatException.class, () -> ShardHeader.decode(truncated));
    }

    @Test
    public void aFrameWhosePayloadLengthDisagreesIsRejected() {
        byte[] payload = new byte[] { 4, 4 };
        ShardHeader header = ShardHeader.of(0, 1, 0L, 1L, payload.length, ShardHeader.crc32(payload));
        byte[] frame = header.frame(payload);
        byte[] extended = new byte[frame.length + 1];
        System.arraycopy(frame, 0, extended, 0, frame.length);
        assertThrows(BlueprintFormatException.class, () -> ShardHeader.payloadOf(extended));
    }

    /**
     * 坏 magic 必须报出自己的原因，而不是被吞成「截断」（第 64 路 R64-O1）。
     *
     * <p>旧实现的 {@code catch (IOException)} 会连自己抛的 {@code BlueprintFormatException} 一起接住，
     * 于是坏 magic、坏版本、字段越域都显示成 "Shard frame is truncated"，排错时看不出坏在哪。</p>
     */
    /** 真截断必须报出截断语义（第 65 路 R65-O1：删掉兜底 catch 后不能再被吞成别的原因）。 */
    @Test
    public void anEmptyFrameReportsATruncationInsteadOfSwallowingIt() throws Exception {
        try {
            ShardHeader.decode(new byte[0]);
            fail("空帧必须被拒绝");
        } catch (BlueprintFormatException truncated) {
            String message = truncated.getMessage() == null
                ? ""
                : truncated.getMessage().toLowerCase(java.util.Locale.ROOT);
            assertTrue("空帧必须报出截断语义，实际：" + truncated.getMessage(),
                message.contains("end of stream") || message.contains("truncated"));
        }
    }

    @Test
    public void aWrongMagicIsReportedAsSuchInsteadOfAsTruncation() throws Exception {
        byte[] badMagic = ShardHeader.of(0, 1, 0L, 1L, 0, 0L).encode();
        badMagic[0] = (byte) 0xFF;
        try {
            ShardHeader.decode(badMagic);
            fail("坏 magic 必须被拒绝");
        } catch (BlueprintFormatException rejected) {
            assertFalse("拒绝原因不得被吞成截断", rejected.getMessage().contains("truncated"));
        }
    }

    @Test
    public void invalidArgumentsFailFast() {
        assertThrows(IllegalArgumentException.class, () -> ShardHeader.of(-1, 1, 0L, 1L, 0, 0L));
        assertThrows(IllegalArgumentException.class, () -> ShardHeader.of(0, 0, 0L, 1L, 0, 0L));
        assertThrows(IllegalArgumentException.class, () -> ShardHeader.of(1, 1, 0L, 1L, 0, 0L));
        assertThrows(IllegalArgumentException.class, () -> ShardHeader.of(0, 1, 5L, 1L, 0, 0L));
        assertThrows(IllegalArgumentException.class, () -> ShardHeader.of(0, 1, 0L, 1L, -1, 0L));
        ShardHeader header = ShardHeader.of(0, 1, 0L, 1L, 2, 0L);
        assertThrows(IllegalArgumentException.class, () -> header.frame(new byte[] { 1 }));
        assertThrows(IllegalArgumentException.class, () -> header.frame(null));
    }
}
