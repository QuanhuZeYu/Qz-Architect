package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 网络层片请求分派的纯逻辑用例（第 64/65/66 路连续登记的「网络层零覆盖」缺口的第一半）。
 *
 * <p>端点翻译（UILib 的 {@code NetStreamRequestContext} 往返）仍无法在纯 JVM 里驱动，但「畸形请求 → 无效；
 * 错 id / 越界 → 无效；正常 → 片帧」这段判定已抽成 {@link BlueprintCaptureNetwork#resolveShardFrame}，
 * 由本类直接驱动；端点侧只剩「把 null 翻成 INVALID_REQUEST」一行。</p>
 */
public class BlueprintCaptureNetworkDispatchTest {

    @Test
    public void aShardRequestForAKnownIdResolvesToItsFrame() throws Exception {
        final byte[] frame = new byte[] { 9, 8, 7 };
        final boolean[] called = new boolean[1];
        byte[] resolved = BlueprintCaptureNetwork.resolveShardFrame(
            BlueprintCaptureProtocol.encodeShardRequest(
                new BlueprintCaptureProtocol.ShardRequest(7L, 2)),
            new BlueprintCaptureNetwork.ShardLookup() {

                @Override
                public byte[] readShard(long requestId, int shardIndex) {
                    called[0] = true;
                    assertEquals(7L, requestId);
                    assertEquals(2, shardIndex);
                    return frame;
                }
            });
        assertTrue("正常请求必须走到片读取", called[0]);
        assertSame(frame, resolved);
    }

    @Test
    public void anUnknownRequestIdResolvesToNull() throws Exception {
        byte[] resolved = BlueprintCaptureNetwork.resolveShardFrame(
            BlueprintCaptureProtocol.encodeShardRequest(
                new BlueprintCaptureProtocol.ShardRequest(7L, 0)),
            new BlueprintCaptureNetwork.ShardLookup() {

                @Override
                public byte[] readShard(long requestId, int shardIndex) {
                    return null;
                }
            });
        assertNull("没有保留件必须回 null（调用方翻成 INVALID_REQUEST）", resolved);
    }

    @Test
    public void aMalformedRequestResolvesToNullWithoutTouchingTheLookup() {
        final boolean[] called = new boolean[1];
        byte[] resolved = BlueprintCaptureNetwork.resolveShardFrame(
            new byte[] { 1, 2, 3 },
            new BlueprintCaptureNetwork.ShardLookup() {

                @Override
                public byte[] readShard(long requestId, int shardIndex) {
                    called[0] = true;
                    return new byte[] { 1 };
                }
            });
        assertNull("畸形请求必须回 null", resolved);
        assertFalse("畸形请求不得触碰片读取", called[0]);
    }

    @Test(expected = NullPointerException.class)
    public void aNullLookupIsRejected() throws Exception {
        BlueprintCaptureNetwork.resolveShardFrame(
            BlueprintCaptureProtocol.encodeShardRequest(
                new BlueprintCaptureProtocol.ShardRequest(7L, 0)),
            null);
    }
}
