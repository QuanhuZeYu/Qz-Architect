package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;

import org.junit.Test;

/**
 * 库端点逐片请求的判定核心用例（第 64/65/66/68 路连续登记的「端点翻译层零覆盖」的可测那一半）。
 *
 * <p>端点翻译（UILib 的 {@code NetStreamRequestContext} 往返）仍无法在纯 JVM 里驱动，但「非逐片请求 →
 * INVALID_REQUEST；不可见 / 不存在 → NOT_FOUND；越界 → OUT_OF_RANGE；库读失败 → 抛出」这段判定已抽成
 * {@link BlueprintLibraryNetwork#resolveShard}，由本类直接驱动；端点侧只剩「把结果翻成一次回包」。</p>
 */
public class BlueprintLibraryNetworkDispatchTest {

    @Test
    public void aShardRequestForAVisibleBlueprintResolvesToItsFrame() throws Exception {
        final byte[] frame = new byte[] { 9, 8, 7 };
        final boolean[] called = new boolean[1];
        BlueprintLibraryNetwork.ShardResolution resolution = BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.shard("bp-1", 2),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) {
                    called[0] = true;
                    assertEquals("bp-1", blueprintId);
                    assertEquals(2, shardIndex);
                    return frame;
                }
            });

        assertTrue("正常请求必须走到片读取", called[0]);
        assertEquals(BlueprintLibraryProtocol.Status.SUCCESS, resolution.status);
        assertSame(frame, resolution.frame);
    }

    @Test
    public void anInvisibleOrUnknownBlueprintResolvesToNotFound() throws Exception {
        BlueprintLibraryNetwork.ShardResolution resolution = BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.shard("bp-missing", 0),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) {
                    // 不可见与不存在在库层是同一个结果（不给存在性探测接口）
                    return null;
                }
            });

        assertEquals(BlueprintLibraryProtocol.Status.NOT_FOUND, resolution.status);
        assertNull(resolution.frame);
    }

    @Test
    public void anOutOfRangeShardResolvesToOutOfRange() throws Exception {
        BlueprintLibraryNetwork.ShardResolution resolution = BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.shard("bp-1", 99),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) {
                    throw new IndexOutOfBoundsException("out of range");
                }
            });

        assertEquals(BlueprintLibraryProtocol.Status.OUT_OF_RANGE, resolution.status);
        assertNull(resolution.frame);
    }

    @Test
    public void aNonShardRequestIsRejectedWithoutTouchingTheLookup() throws Exception {
        final boolean[] called = new boolean[1];
        BlueprintLibraryNetwork.ShardResolution resolution = BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.list(),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) {
                    called[0] = true;
                    return new byte[] { 1 };
                }
            });

        assertEquals(BlueprintLibraryProtocol.Status.INVALID_REQUEST, resolution.status);
        assertFalse("非逐片请求不得触碰片读取", called[0]);
    }

    /**
     * 库内容读失败属于库损坏：必须抛出交给端点层终结该次流，绝不回一个让客户端静默重试的拒绝码
     * （第 64 路 R64-I1 的同族教训：把内容错误说成「无效请求」会让客户端一直重试同一份坏数据）。
     */
    @Test
    public void aReadFailurePropagatesInsteadOfBecomingARejection() {
        assertThrows(IOException.class, () -> BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.shard("bp-1", 0),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) throws IOException {
                    throw new IOException("library content is missing");
                }
            }));
    }

    @Test(expected = NullPointerException.class)
    public void aNullLookupIsRejected() throws Exception {
        BlueprintLibraryNetwork.resolveShard(BlueprintLibraryProtocol.Request.shard("bp-1", 0), null);
    }
}
