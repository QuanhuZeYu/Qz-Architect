package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transfer.BlueprintDigest;
import club.heiqi.qz_architect.blueprint.transfer.UploadPlan;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;

/**
 * 上传收件箱的传输规则：乱序、重复、缺片续传、命中免传、摘要校验、重发不重复创建。
 *
 * <p>这些是 2026-09-20 实机"整包发送撞上限"之后必须成立的语义。它们此前一条都没有覆盖——分片基础设施
 * 只实现了下发方向，客户端的整包发送没有任何防线，所以才会以一个渲染期异常的形式炸到玩家面前。</p>
 *
 * <p>用 {@code String} 当玩家类型：收件箱真正关心的只是"一个稳定的身份键"，把它与
 * {@code EntityPlayerMP} 的构造绑在一起会让这套规则只能起服务端才能压。</p>
 */
public class ServerUploadInboxTest {

    private static final String PLAYER = "alice";

    /** 三片：两片整片加一个尾巴，覆盖"末片更短"这条最容易写错的边界。 */
    private static final byte[] QZBP = payload(UploadPlan.SHARD_BYTES * 2 + 7);

    private Path cacheRoot;
    private Recorder recorder;
    private ServerUploadInbox<String> inbox;

    @Before
    public void setUp() throws IOException {
        cacheRoot = Files.createTempDirectory("qz-upload-cache");
        recorder = new Recorder();
        inbox = ServerUploadInbox.open(cacheRoot, recorder);
    }

    @After
    public void tearDown() throws IOException {
        deleteRecursively(cacheRoot);
    }

    /** 乱序抵达照样收齐：接收侧按片号落位，不按到达顺序追加。 */
    @Test
    public void outOfOrderShardsStillAssemble() {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(2);
        sendShard(0);
        assertEquals("缺一片时不该交付", 0, recorder.delivered.size());
        sendShard(1);

        assertEquals(1, recorder.delivered.size());
        assertArrayEquals(QZBP, recorder.delivered.get(0).getQzbp());
    }

    /** 重复片被忽略，不会把同一段字节算两遍。 */
    @Test
    public void duplicateShardsAreIgnored() {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(0);
        sendShard(0);
        sendShard(1);
        sendShard(2);
        assertEquals(1, recorder.delivered.size());
        assertArrayEquals(QZBP, recorder.delivered.get(0).getQzbp());
    }

    /**
     * 重发 begin 只补缺片：这是断点续传的全部依据。
     *
     * <p>客户端的重发不是"重新提交"，服务端必须回它已经收到的那张位图，否则大蓝图一旦超时就只能从头再传。</p>
     */
    @Test
    public void repeatedBeginReportsTheMissingShards() {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(0);
        recorder.statuses.clear();

        inbox.begin(PLAYER, intent(QZBP, 1L));

        assertEquals(1, recorder.statuses.size());
        UploadStatus status = recorder.statuses.get(0);
        assertEquals(UploadStatus.STATE_NEED_SHARDS, status.getState());
        assertEquals(3, status.getShardCount());
        assertTrue("第 0 片已经收到", status.has(0));
        assertTrue("第 1 片还要补", !status.has(1));
        assertTrue("第 2 片还要补", !status.has(2));
    }

    /** 内容命中时整份免传：一个字节都不用收，创建照样进去。 */
    @Test
    public void cachedContentSkipsTheTransfer() {
        // 第一次老老实实传完，服务端因此记住了这份内容
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(0);
        sendShard(1);
        sendShard(2);
        assertEquals(1, recorder.delivered.size());

        // 第二次换一个请求 id（玩家又点了一次提交），换成新的收件箱实例表示"没有在途会话"
        Recorder second = new Recorder();
        ServerUploadInbox<String> reopened = ServerUploadInbox.open(cacheRoot, second);
        reopened.begin(PLAYER, intent(QZBP, 2L));

        assertEquals("命中缓存时不该要求任何分片", 1, second.statuses.size());
        assertEquals(UploadStatus.STATE_DONE, second.statuses.get(0).getState());
        assertEquals(1, second.delivered.size());
        assertArrayEquals(QZBP, second.delivered.get(0).getQzbp());
    }

    /** 摘要与内容不符必须拒绝：字节齐了不代表内容对。 */
    @Test
    public void corruptedContentIsRejected() {
        CreateIntent honest = intent(QZBP, 1L);
        inbox.begin(PLAYER, honest);
        // 用另一份内容冒充：片数与片长都对得上，只有内容不对
        // 关键：片里带的仍是<b>诚实摘要</b>。若摘要也一起改掉，那些片会在收下之前就被丢弃，
        // 校验分支根本走不到——那就测不到"字节齐了但内容对不上"这条最危险的情形。
        byte[] forged = QZBP.clone();
        forged[0] ^= 0x7F;
        byte[] declared = BlueprintDigest.sha256(QZBP);
        sendShard(forged, declared, 0);
        sendShard(forged, declared, 1);
        sendShard(forged, declared, 2);

        assertEquals("摘要不符时不该交付", 0, recorder.delivered.size());
        assertEquals(1, recorder.rejections.size());
        assertEquals(Status.MALFORMED_BLUEPRINT, recorder.rejections.get(0));
    }

    /**
     * 同一次提交的 begin 重发不会交付第二次。
     *
     * <p>客户端在等不到答复时会重发 begin；若服务端每次都交付一遍，玩家点一次提交就会在世界上多出一个投影。</p>
     */
    @Test
    public void repeatedBeginForTheSameRequestDoesNotCreateTwice() {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(0);
        sendShard(1);
        sendShard(2);
        assertEquals(1, recorder.delivered.size());

        inbox.begin(PLAYER, intent(QZBP, 1L));

        assertEquals("同一次提交只交付一次", 1, recorder.delivered.size());
        assertEquals(UploadStatus.STATE_DONE, recorder.statuses.get(recorder.statuses.size() - 1).getState());
    }

    /** 换了内容就是新的一次：旧会话的片不许混进新的重组里。 */
    @Test
    public void shardsFromAnotherContentAreDiscarded() {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        byte[] other = payload(UploadPlan.SHARD_BYTES);
        sendShard(other, 0);

        assertEquals("另一份内容的片不该被接收", 0, recorder.delivered.size());
        inbox.begin(PLAYER, intent(QZBP, 1L));
        assertEquals("旧会话仍然是空的", 0, recorder.statuses.get(recorder.statuses.size() - 1).received().cardinality());
    }

    /** 没有在途上传时的片被静默丢弃——重发的尾巴不该把一次正常上传打断。 */
    @Test
    public void shardsWithoutAnUploadAreDiscarded() {
        sendShard(0);
        assertEquals(0, recorder.delivered.size());
        assertEquals(0, recorder.rejections.size());
    }

    /** 声明超过业务限额当场拒绝：不能等客户端把整份传完、再由创建路径把它拒掉。 */
    @Test
    public void declaredBytesBeyondTheEffectiveLimitAreRejected() {
        recorder.limit = QZBP.length - 1;

        inbox.begin(PLAYER, intent(QZBP, 1L));

        assertEquals(1, recorder.rejections.size());
        assertEquals(Status.BLUEPRINT_TOO_LARGE, recorder.rejections.get(0));
        assertEquals(0, recorder.statuses.size());
    }

    /**
     * 缓存内容与摘要对不上时按未命中处理。
     *
     * <p>「缓存永远不是正确性依赖」这句话只有在**读出口也校验一次**时才成立：否则一份被外部改过的
     * 缓存文件会被当成蓝图原样交付，而上传路径明明是复算摘要的。</p>
     */
    @Test
    public void aCorruptedCacheEntryIsIgnored() throws IOException {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(0);
        sendShard(1);
        sendShard(2);
        assertEquals(1, recorder.delivered.size());

        // 直接改那份缓存文件：字节变了，摘要还是原来那个
        byte[] corrupted = QZBP.clone();
        corrupted[10] ^= 0x5A;
        Files.write(
            cacheRoot.resolve(BlueprintDigest.hex(BlueprintDigest.sha256(QZBP)) + ".qzbp"), corrupted);

        Recorder second = new Recorder();
        ServerUploadInbox<String> reopened = ServerUploadInbox.open(cacheRoot, second);
        reopened.begin(PLAYER, intent(QZBP, 2L));

        assertEquals("坏缓存必须被当成未命中，而不是当内容交付", 1, second.statuses.size());
        assertEquals(UploadStatus.STATE_NEED_SHARDS, second.statuses.get(0).getState());
        assertEquals(0, second.delivered.size());
    }

    /** 同一个摘要声明了两种长度：两者不可能都对，拒绝而不是静默沿用旧规划。 */
    @Test
    public void aResumedUploadWithADifferentDeclaredLengthIsRejected() {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(0);

        inbox.begin(
            PLAYER,
            new CreateIntent(
                2L, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.quarterTurnY(), null,
                BlueprintDigest.sha256(QZBP), UploadPlan.SHARD_BYTES));

        assertEquals(1, recorder.rejections.size());
        assertEquals(Status.MALFORMED_BLUEPRINT, recorder.rejections.get(0));
    }

    /** 请求超过 int 的字节数当场拒绝，而不是等客户端白传完之后才在分配缓冲时炸。 */
    @Test
    public void declaredBytesBeyondOneBufferAreRejected() {
        inbox.begin(
            PLAYER,
            new CreateIntent(
                1L, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.quarterTurnY(), null,
                BlueprintDigest.sha256(QZBP), (long) Integer.MAX_VALUE + 1L));

        assertEquals(1, recorder.rejections.size());
        assertEquals(Status.BLUEPRINT_TOO_LARGE, recorder.rejections.get(0));
        assertEquals(0, recorder.statuses.size());
    }

    private void sendShard(int index) {
        sendShard(QZBP, index);
    }

    private void sendShard(byte[] content, int index) {
        sendShard(content, BlueprintDigest.sha256(content), index);
    }

    /** 摘要与内容分开传：冒充场景要的就是"摘要说是一回事、字节是另一回事"。 */
    private void sendShard(byte[] content, byte[] digest, int index) {
        UploadPlan plan = UploadPlan.of(content.length);
        int offset = plan.offsetOf(index);
        byte[] slice = new byte[plan.lengthOf(index)];
        System.arraycopy(content, offset, slice, 0, slice.length);
        inbox.acceptShard(PLAYER, new ShardFrame(digest, index, slice));
    }

    private static CreateIntent intent(byte[] content, long requestId) {
        return new CreateIntent(
            requestId, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.quarterTurnY(), null,
            BlueprintDigest.sha256(content), content.length);
    }

    private static byte[] payload(int length) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (i * 31 + 7);
        }
        return bytes;
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        List<Path> paths = new ArrayList<Path>();
        Files.walk(directory).forEach(paths::add);
        paths.sort(Comparator.reverseOrder());
        for (Path path : paths) {
            Files.deleteIfExists(path);
        }
    }

    /** 假的回发端口：只记录结论。 */
    private static final class Recorder implements ServerUploadInbox.Uplink<String> {

        private final List<UploadStatus> statuses = new ArrayList<UploadStatus>();
        private final List<CreateRequest> delivered = new ArrayList<CreateRequest>();
        private final List<Status> rejections = new ArrayList<Status>();

        private int limit = Integer.MAX_VALUE;

        @Override
        public String ownerOf(String player) {
            return player;
        }

        @Override
        public int effectiveLimitBytes(String player) {
            return limit;
        }

        @Override
        public void status(String player, UploadStatus status) {
            statuses.add(status);
        }

        @Override
        public void deliver(String player, CreateRequest request) {
            delivered.add(request);
        }

        @Override
        public void reject(String player, long requestId, Status status) {
            rejections.add(status);
        }
    }
}
