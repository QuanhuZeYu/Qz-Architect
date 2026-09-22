package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transfer.BlueprintDigest;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;

/**
 * 上传收件箱的传输规则：乱序、重复、缺片续传、命中免传、摘要校验、冲突拒绝、重发不重复创建。
 *
 * <p>这些是 2026-09-20 实机"整包发送撞上限"之后必须成立的语义。收片按统一 cell 计划落
 * {@code UploadReception} 的有界接收会话：片帧带片头（完整 cell 边界）＋逐片 CRC，重复/乱序可校验
 * 接收，同片号冲突载荷拒绝且不静默覆盖，收齐且整体摘要通过才产出一次。</p>
 *
 * <p>用 {@code String} 当玩家类型：收件箱真正关心的只是"一个稳定的身份键"，把它与
 * {@code EntityPlayerMP} 的构造绑在一起会让这套规则只能起服务端才能压。夹具字节刻意不做成真实 QZBP：
 * 收件箱不解析档案（验证屏障在创建受理与可信解析侧），它只按声明计划搬运字节——这正是本类要压的面。</p>
 */
public class ServerUploadInboxTest {

    private static final String PLAYER = "alice";
    /** 清场用的必然被拒请求 id（只用于收掉在途会话的临时片存储句柄）。 */
    private static final long CLEANUP_REQUEST_ID = 999_999L;

    /** 头部字节数：意图随身携带的会话元数据，重组时排在所有片载荷之前。 */
    private static final int HEADER_BYTES = 16;
    /** 三个 cell 的字节长度：末 cell 更短，覆盖"末片更短"这条最容易写错的边界。 */
    private static final int[] CELL_BYTES = { 100, 100, 7 };
    private static final int CELL_COUNT = CELL_BYTES.length;
    private static final int CELLS_PER_SHARD = 1;

    private static final byte[] QZBP = payload(HEADER_BYTES + 100 + 100 + 7);

    private Path cacheRoot;
    private Recorder recorder;
    private ServerUploadInbox<String> inbox;
    private final List<ServerUploadInbox<String>> openInboxes = new ArrayList<ServerUploadInbox<String>>();

    @Before
    public void setUp() throws IOException {
        cacheRoot = Files.createTempDirectory("qz-upload-cache");
        recorder = new Recorder();
        inbox = openInbox(recorder);
    }

    @After
    public void tearDown() throws IOException {
        // 会话的临时片存储持有打开的文件句柄（Windows 上带着句柄删不动目录）：借一条必然被拒的 begin
        // 把每个收件箱的在途会话收掉（只清本会话资源、close 幂等），再清目录。
        for (ServerUploadInbox<String> open : openInboxes) {
            open.begin(PLAYER, oversizedIntent());
        }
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

    /** 重复片可校验接收（重传会重发），不会把同一段字节算两遍。 */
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
     * 同片号冲突载荷拒绝且不静默覆盖：会话随即失败，按既有失败答复口径回报，不产出半成品。
     *
     * <p>这是 {@code UploadReception} 的会话不变量（§8.2）在收件箱口径上的落点：旧重组器对重复片
     * 一律静默忽略，"同号不同文"会被悄悄吞掉——那正是错误数据混进蓝图的入口。</p>
     */
    @Test
    public void conflictingPayloadFailsTheSessionInsteadOfOverwriting() {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(0);

        inbox.acceptShard(PLAYER, conflictingFrame(0));

        assertEquals("冲突载荷不得产出半成品", 0, recorder.delivered.size());
        assertEquals(1, recorder.rejections.size());
        assertEquals(Status.MALFORMED_BLUEPRINT, recorder.rejections.get(0));
        assertEquals("会话随即失败并被收掉", 0, inbox.sessionCount());
        sendShard(1);
        assertEquals(0, recorder.delivered.size());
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
        ServerUploadInbox<String> reopened = openInbox(second);
        reopened.begin(PLAYER, intent(QZBP, 2L));

        assertEquals("命中缓存时不该要求任何分片", 1, second.statuses.size());
        assertEquals(UploadStatus.STATE_DONE, second.statuses.get(0).getState());
        assertEquals(1, second.delivered.size());
        assertArrayEquals(QZBP, second.delivered.get(0).getQzbp());
    }

    /** 摘要与内容不符必须拒绝：字节齐了不代表内容对，整体摘要屏障不产出半成品。 */
    @Test
    public void corruptedContentIsRejected() {
        CreateIntent honest = intent(QZBP, 1L);
        inbox.begin(PLAYER, honest);
        // 用另一份内容冒充：计划、片界与片帧 CRC 都对得上，只有内容不对。
        // 冒充必须落在 cell 区（头部字节随意图走，不在片里）——否则改的字节根本进不了重组结果，
        // 测不到"字节齐了但内容对不上"这条最危险的情形。
        // 关键：片里带的仍是<b>诚实摘要</b>。若摘要也一起改掉，那些片会在收下之前就被丢弃，
        // 校验分支根本走不到。
        byte[] forged = QZBP.clone();
        forged[HEADER_BYTES] ^= 0x7F;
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
        byte[] other = payload(HEADER_BYTES + 100 + 100 + 7);
        other[HEADER_BYTES] ^= 0x3C;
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
        ServerUploadInbox<String> reopened = openInbox(second);
        reopened.begin(PLAYER, intent(QZBP, 2L));

        assertEquals("坏缓存必须被当成未命中，而不是当内容交付", 1, second.statuses.size());
        assertEquals(UploadStatus.STATE_NEED_SHARDS, second.statuses.get(0).getState());
        assertEquals(0, second.delivered.size());
    }

    /**
     * 会话身份绑定内容、计划及完整性元数据（§8.2）：同一个摘要换了长度或计划声明，两者不可能都对，
     * 拒绝而不是静默沿用旧计划——沿用会让收齐后的重组按两种口径各说各话。
     */
    @Test
    public void aResumedUploadWithADifferentIdentityIsRejected() {
        inbox.begin(PLAYER, intent(QZBP, 1L));
        sendShard(0);

        // 同摘要、不同声明长度
        inbox.begin(
            PLAYER,
            new CreateIntent(
                2L, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.quarterTurnY(),
                BlueprintDigest.sha256(QZBP), QZBP.length + 8, CELL_COUNT, CELLS_PER_SHARD, headerOf(QZBP)));

        assertEquals(1, recorder.rejections.size());
        assertEquals(Status.MALFORMED_BLUEPRINT, recorder.rejections.get(0));

        // 同摘要、同长度、不同计划（每片 cell 数变了）：强制重划分必须终止旧计划并使用新身份
        inbox.begin(PLAYER, intent(QZBP, 3L));
        sendShard(0);
        inbox.begin(
            PLAYER,
            new CreateIntent(
                4L, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.quarterTurnY(),
                BlueprintDigest.sha256(QZBP), QZBP.length, CELL_COUNT, 3, headerOf(QZBP)));

        assertEquals(2, recorder.rejections.size());
        assertEquals(Status.MALFORMED_BLUEPRINT, recorder.rejections.get(1));
    }

    /** 请求超过 int 的字节数当场拒绝，而不是等客户端白传完之后才在产出整档时炸。 */
    @Test
    public void declaredBytesBeyondOneBufferAreRejected() {
        inbox.begin(PLAYER, oversizedIntent());

        assertEquals(1, recorder.rejections.size());
        assertEquals(Status.BLUEPRINT_TOO_LARGE, recorder.rejections.get(0));
        assertEquals(0, recorder.statuses.size());
    }

    // ------------------------------------------------------------------ 工具

    private ServerUploadInbox<String> openInbox(Recorder recorder) {
        ServerUploadInbox<String> opened = ServerUploadInbox.open(cacheRoot, recorder);
        openInboxes.add(opened);
        return opened;
    }

    private void sendShard(int index) {
        sendShard(QZBP, index);
    }

    private void sendShard(byte[] content, int index) {
        sendShard(content, BlueprintDigest.sha256(content), index);
    }

    /** 摘要与内容分开传：冒充场景要的就是"摘要说是一回事、字节是另一回事"。 */
    private void sendShard(byte[] content, byte[] digest, int index) {
        inbox.acceptShard(PLAYER, frameOf(content, digest, index));
    }

    /** 按声明计划产完整片帧（片头＋完整 cell 边界载荷）：与发送侧 UploadShards.frame(i) 同一形态。 */
    private static ShardFrame frameOf(byte[] content, byte[] digest, int index) {
        ShardPlan plan = ShardPlan.of(CELL_COUNT, CELLS_PER_SHARD);
        int offset = cellOffset((int) plan.fromCell(index));
        byte[] payload = Arrays.copyOfRange(content, offset, cellOffset((int) plan.toCell(index)));
        ShardHeader header = ShardHeader.of(
            index, plan.shardCount(), plan.fromCell(index), plan.toCell(index),
            payload.length, ShardHeader.crc32(payload));
        return new ShardFrame(digest, index, header.frame(payload));
    }

    /** 同片号不同载荷：载荷自洽（CRC 对得上），只有内容与已收的那片冲突。 */
    private static ShardFrame conflictingFrame(int index) {
        byte[] payload = new byte[cellOffset(index + 1) - cellOffset(index)];
        Arrays.fill(payload, (byte) 0x5A);
        ShardPlan plan = ShardPlan.of(CELL_COUNT, CELLS_PER_SHARD);
        ShardHeader header = ShardHeader.of(
            index, plan.shardCount(), plan.fromCell(index), plan.toCell(index),
            payload.length, ShardHeader.crc32(payload));
        return new ShardFrame(BlueprintDigest.sha256(QZBP), index, header.frame(payload));
    }

    /** @return 该 cell 在档案里的起始偏移（头部字节之后按 cell 长度顺排） */
    private static int cellOffset(int cell) {
        int offset = HEADER_BYTES;
        for (int index = 0; index < cell; index++) {
            offset += CELL_BYTES[index];
        }
        return offset;
    }

    private static byte[] headerOf(byte[] content) {
        return Arrays.copyOfRange(content, 0, HEADER_BYTES);
    }

    private static CreateIntent intent(byte[] content, long requestId) {
        return new CreateIntent(
            requestId, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.quarterTurnY(),
            BlueprintDigest.sha256(content), content.length, CELL_COUNT, CELLS_PER_SHARD, headerOf(content));
    }

    /** 声明字节数超 int 域：begin 必须当场拒绝（也是 tearDown 收掉在途会话的清场请求）。 */
    private static CreateIntent oversizedIntent() {
        return new CreateIntent(
            CLEANUP_REQUEST_ID, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.quarterTurnY(),
            BlueprintDigest.sha256(QZBP), (long) Integer.MAX_VALUE + 1L, CELL_COUNT, CELLS_PER_SHARD,
            headerOf(QZBP));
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
