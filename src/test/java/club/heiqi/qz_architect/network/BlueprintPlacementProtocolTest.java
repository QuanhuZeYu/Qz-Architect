package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.DemandStatus;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.OperationRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.BuildActionCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SegmentPlanState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ExpectedActual;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.FirstFailure;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 投影操作协议的帧级契约：编解码往返、边界拒绝、码表稳定。
 *
 * <p><b>为什么帧级也要用例</b>：跨端契约一旦错位，症状是"客户端发的服务端读不懂"——实机上只表现为
 * 一次静默无响应，而根因可能在任何一个字段的长度或顺序上。这一层是唯一能在纯 JVM 里把它钉住的地方。</p>
 *
 * <p><b>与旧版的区别</b>：旧协议是"作业"族（Request / Accepted / Result / Cancel / CancelRejected /
 * PreflightDetail / Progress），已按用户 2026-09-18 裁定整族推翻。本类覆盖的是新族：
 * 创建 / 操作 / 回执 / 视图 / 进度 + 上限协商。</p>
 */
public class BlueprintPlacementProtocolTest {

    private static final byte[] QZBP = { 9, 8, 7, 6, 5 };

    /** QZBP 头部字节（会话元数据）：长度非负且小于 totalBytes（构造值域）。 */
    private static final byte[] HEADER = { 9, 8, 7 };

    /** 32 字节内容摘要：用递增字节而不是全 0，"摘要被写错位"才会被抓到。 */
    private static final byte[] DIGEST = digest();

    // ------------------------------------------------------------------ 版本

    /**
     * <b>未发布 ⇒ 版本常量保持 0</b>（用户 2026-09-18 裁定，已写入 AGENTS.md）。
     *
     * <p>断言方式取帧里的版本字节而不是读私有常量：这样它同时证明"版本真的在线上帧里"，
     * 而不是只证明某个字段等于 0。</p>
     */
    @Test
    public void versionByteStaysZeroBeforeRelease() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create());
        assertEquals("帧头第 5 字节是版本", 0, frame[4] & 0xFF);
    }

    // ------------------------------------------------------------------ 创建

    /** 创建意图往返：放置参数、内容标识、声明字节数与统一 cell 计划字段都要逐字回来。 */
    @Test
    public void createRoundTrips() throws Exception {
        CreateIntent intent = create();
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(intent);

        assertEquals(
            BlueprintPlacementProtocol.KIND_PROJECTION_CREATE,
            BlueprintPlacementProtocol.messageKind(frame));
        CreateIntent decoded = BlueprintPlacementProtocol.decodeCreate(frame);
        assertEquals(42L, decoded.getRequestId());
        assertEquals(-1, decoded.getDimension());
        assertEquals(10, decoded.getOriginX());
        assertEquals(64, decoded.getOriginY());
        assertEquals(-20, decoded.getOriginZ());
        assertTrue(decoded.isForce());
        assertEquals(PlacementMode.SKIP_UNPLACEABLE, decoded.getMode());
        assertEquals(OrthogonalTransform.quarterTurnY(), decoded.getTransform());
        assertArrayEquals(DIGEST, decoded.getDigest());
        assertEquals(QZBP.length, decoded.getTotalBytes());
        // 统一 cell 计划字段（会话身份：计划及完整性元数据）逐字回来
        assertEquals(2L, decoded.getCellCount());
        assertEquals(2, decoded.getCellsPerShard());
        assertArrayEquals(HEADER, decoded.getHeaderBytes());
        assertEquals(1, decoded.plan().shardCount());
        // 帧里没有任何 cell 字节：cell 只经分片通道送达，配上字节后才成为业务层的创建请求
        assertArrayEquals(QZBP, decoded.toCreateRequest(QZBP).getQzbp());
    }

    /**
     * decode 严格校验计划字段值域：负 cell 数、非正 cellsPerShard、头部长度越界都在分配前拒绝。
     *
     * <p>畸形帧只写到非法字段为止：值域检查必须先于头部字节分配（声明长度在分配前检查），
     * 否则一个 4 字节声明就能让接收侧先分配再发现错。</p>
     */
    @Test
    public void createDecodeRejectsOutOfRangePlanFields() throws Exception {
        assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.decodeCreate(craftedCreate(-1L, 2, HEADER.length)));
        assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.decodeCreate(craftedCreate(2L, 0, HEADER.length)));
        assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.decodeCreate(craftedCreate(2L, 2, QZBP.length)));
        assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.decodeCreate(craftedCreate(2L, 2, -1)));
        // 短帧声明巨额总长与巨额头部：分配上界只能是本帧实际剩余字节（审查 P1-3）
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeCreate(
            craftedCreate((long) Integer.MAX_VALUE, 2L, 2, Integer.MAX_VALUE - 1)));
    }

    /**
     * 头部声明超过服务端可信上限即拒绝，即使帧里真的带着那么多字节（审查 P1-3）：上限是协议常量，
     * 不随客户端声明变化——旧实现按声明照单分配，并解出一份"合法"的创建意图。
     */
    @Test
    public void createDecodeRejectsAHeaderAboveTheTrustedLimit() throws Exception {
        // 对照组：同一拼法、头部在可信上限内，正常解出
        assertEquals(64, BlueprintPlacementProtocol.decodeCreate(createWithHeader(64)).getHeaderBytes().length);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeCreate(
            createWithHeader(BlueprintPlacementProtocol.MAX_CREATE_HEADER_BYTES + 1)));
    }

    /**
     * <b>创建帧的大小与 cell 数据量无关</b>：它只随 QZBP 头部元数据（会话身份的一部分）伸缩。
     *
     * <p>这是 2026-09-20 那次实机失败的防线：整包发送 27,047,028 字节撞上 UILib 普通逻辑消息的
     * 16 MiB 上限，提交当场失败。只要创建帧还想装下 cell 字节，这个断言立刻就会失败。</p>
     */
    @Test
    public void createFrameNeverCarriesTheBlueprint() throws Exception {
        byte[] small = BlueprintPlacementProtocol.encodeCreate(intent(5L));
        byte[] huge = BlueprintPlacementProtocol.encodeCreate(intent(2_000_000_000L));

        assertEquals("帧大小只由放置参数、内容标识与头部元数据决定，与 cell 字节数无关", small.length, huge.length);
        assertTrue("创建帧必须是百字节量级，实际 " + huge.length, huge.length < 128);
        assertTrue(
            "完整片帧（通道上限 + 片头上界）必须远小于 UILib 的 16 MiB 普通逻辑消息上限",
            BlueprintPlacementProtocol.MAX_UPLOAD_SHARD_BYTES + 64L < 16L * 1024 * 1024);
    }

    /** 分片往返：摘要、片号与完整片帧（片头＋完整 cell 边界载荷）都要逐字回来。 */
    @Test
    public void shardRoundTrips() throws Exception {
        byte[] payload = new byte[1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) i;
        }
        // 载荷是完整片帧：ShardHeader 帧形态（UploadShards.frame(i) 的产物）
        byte[] shardFrame = ShardHeader
            .of(7, 8, 21L, 28L, payload.length, ShardHeader.crc32(payload))
            .frame(payload);
        byte[] frame = BlueprintPlacementProtocol.encodeShard(new ShardFrame(DIGEST, 7, shardFrame));

        assertEquals(BlueprintPlacementProtocol.KIND_UPLOAD_SHARD, BlueprintPlacementProtocol.messageKind(frame));
        ShardFrame decoded = BlueprintPlacementProtocol.decodeShard(frame);
        assertArrayEquals(DIGEST, decoded.getDigest());
        assertEquals(7, decoded.getShardIndex());
        assertArrayEquals(shardFrame, decoded.getPayload());
        // 片帧里的 cell 边界与载荷逐字回来
        ShardHeader header = ShardHeader.decode(decoded.getPayload());
        assertEquals(21L, header.fromCell());
        assertEquals(28L, header.toCell());
        assertArrayEquals(payload, ShardHeader.payloadOf(decoded.getPayload()));
    }

    /**
     * 超通道容量的片帧必须拒绝，且<b>声明长度在分配前检查</b>：否则一个声明长度就能让接收侧先分配
     * 再发现错。两道闸各有各的红：wire 帧声明长度上界（通道上限＋片头上界）与片头声明的载荷上界。
     */
    @Test
    public void oversizedShardIsRejected() throws Exception {
        // 第一道：wire 帧声明长度超过完整片帧的上界，未分配即拒绝
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        output.writeInt(0x515A504C);
        output.writeByte(0);
        output.writeByte(BlueprintPlacementProtocol.KIND_UPLOAD_SHARD);
        output.write(DIGEST);
        output.writeInt(0);
        output.writeInt(BlueprintPlacementProtocol.MAX_UPLOAD_SHARD_BYTES + 65);
        output.flush();
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeShard(bytes.toByteArray()));

        // 第二道：片帧本身成形合法，但片头声明的载荷超通道上限
        byte[] payload = new byte[BlueprintPlacementProtocol.MAX_UPLOAD_SHARD_BYTES + 1];
        byte[] shardFrame = ShardHeader
            .of(0, 1, 0L, 1L, payload.length, ShardHeader.crc32(payload))
            .frame(payload);
        byte[] frame = BlueprintPlacementProtocol.encodeShard(new ShardFrame(DIGEST, 0, shardFrame));
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeShard(frame));

        // 编解码成对：自己解不了的帧也不许发出去
        assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.encodeShard(new ShardFrame(DIGEST, 0, new byte[BlueprintPlacementProtocol.MAX_UPLOAD_SHARD_BYTES + 65])));
    }

    /** 片帧畸形时解码保持 fail-fast 精确原因：坏 magic 说 magic，不许统一改写成笼统截断。 */
    @Test
    public void malformedShardFramesKeepTheirPreciseReason() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeShard(new ShardFrame(DIGEST, 0, new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }));
        try {
            BlueprintPlacementProtocol.decodeShard(frame);
            throw new AssertionError("畸形片帧未拒绝");
        } catch (IOException expected) {
            assertTrue("拒绝原因必须点名 magic：" + expected.getMessage(),
                String.valueOf(expected.getMessage()).contains("magic"));
        }
    }

    /** 上传答复往返：已收位图是断点续传的全部依据，一个位都不能错。 */
    @Test
    public void uploadStatusRoundTrips() throws Exception {
        java.util.BitSet received = new java.util.BitSet();
        received.set(0);
        received.set(3);
        received.set(52);
        byte[] frame = BlueprintPlacementProtocol.encodeUploadStatus(
            new UploadStatus(42L, UploadStatus.STATE_NEED_SHARDS, 53, received));

        assertEquals(BlueprintPlacementProtocol.KIND_UPLOAD_STATUS, BlueprintPlacementProtocol.messageKind(frame));
        UploadStatus decoded = BlueprintPlacementProtocol.decodeUploadStatus(frame);
        assertEquals(42L, decoded.getRequestId());
        assertEquals(UploadStatus.STATE_NEED_SHARDS, decoded.getState());
        assertEquals(53, decoded.getShardCount());
        assertEquals(received, decoded.received());
        assertTrue(decoded.has(3));
        assertTrue(!decoded.has(4));
    }

    /**
     * 位图里有超出声明片数的位必须拒绝：两个字段说两种话时，接收侧只信片数。
     *
     * <p>片数与位号必须挨着取（9 片 / 第 9 位）：位图长度是 {@code (片数+7)/8} 字节，位号离片数太远时
     * 会先被长度校验拒绝，那样红的就不是这条分支——用例会变成一条测别处的假防线。</p>
     */
    @Test
    public void uploadStatusRejectsBitsBeyondItsShardCount() throws Exception {
        java.util.BitSet received = new java.util.BitSet();
        received.set(9);
        byte[] frame = BlueprintPlacementProtocol.encodeUploadStatus(
            new UploadStatus(42L, UploadStatus.STATE_NEED_SHARDS, 9, received));
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeUploadStatus(frame));
    }

    /** 创建请求的 requestId 必须为正：0 是"没有请求"的哨兵，不能与真实请求混淆。 */
    @Test
    public void createRejectsNonPositiveRequestId() {
        assertThrows(IllegalArgumentException.class, ()
            -> new CreateIntent(0L, 0, 0, 0, 0, false, PlacementMode.STRICT,
                OrthogonalTransform.identity(), DIGEST, QZBP.length, 2L, 2, HEADER));
    }

    /** 计划与头部字段的构造值域：负 cell 数、非正 cellsPerShard、头部长度越界都在构造时拒绝。 */
    @Test
    public void createRejectsOutOfRangePlanFields() {
        assertThrows(IllegalArgumentException.class, ()
            -> new CreateIntent(1L, 0, 0, 0, 0, false, PlacementMode.STRICT,
                OrthogonalTransform.identity(), DIGEST, QZBP.length, -1L, 2, HEADER));
        assertThrows(IllegalArgumentException.class, ()
            -> new CreateIntent(1L, 0, 0, 0, 0, false, PlacementMode.STRICT,
                OrthogonalTransform.identity(), DIGEST, QZBP.length, 2L, 0, HEADER));
        assertThrows(IllegalArgumentException.class, ()
            -> new CreateIntent(1L, 0, 0, 0, 0, false, PlacementMode.STRICT,
                OrthogonalTransform.identity(), DIGEST, QZBP.length, 2L, 2, new byte[QZBP.length]));
    }

    // ------------------------------------------------------------------ 操作

    /** 五个操作码逐一往返；参数按操作码取用，不共用一个"万能参数块"。 */
    @Test
    public void everyOperationRoundTrips() throws Exception {
        assertEquals(
            Operation.CANCEL,
            roundTrip(OperationRequest.cancel(7L, 12L)).getOperation());
        OperationRequest remove = roundTrip(OperationRequest.remove(7L, 13L));
        assertEquals(Operation.REMOVE, remove.getOperation());
        assertEquals(13L, remove.getRequestId());
        assertEquals(Operation.REMOVE, Operation.fromCode(3));
        assertEquals(
            Operation.REEDIT,
            roundTrip(OperationRequest.of(7L, Operation.REEDIT)).getOperation());

        OperationRequest fill = roundTrip(OperationRequest.build(7L, 1234L));
        assertEquals(Operation.BUILD, fill.getOperation());
        assertEquals(7L, fill.getProjectionId());
        assertEquals(1234L, fill.getRequestId());

        OperationRequest move = roundTrip(OperationRequest.move(
            7L, 1, 2, 3));
        assertEquals(Operation.MOVE, move.getOperation());
        assertEquals(1, move.getOriginX());
        assertEquals(2, move.getOriginY());
        assertEquals(3, move.getOriginZ());
        assertEquals(12L, roundTrip(OperationRequest.cancel(7L, 12L)).getRequestId());
    }

    /** BUILD 的请求号必须为正：0 表示"没有批次"，幂等键会因此退化成"投影 id 单键"。 */
    @Test
    public void buildRequiresAPositiveRequestId() {
        assertThrows(IllegalArgumentException.class, () -> OperationRequest.build(7L, 0L));
    }

    /** CREATE 不是投影操作：客户端不能把它塞进操作帧（创建走独立的 kind）。 */
    @Test
    public void createCannotBeSentAsAnOperation() {
        assertThrows(IllegalArgumentException.class, () -> OperationRequest.of(7L, Operation.CREATE));
    }

    /** 投影 id 必须为正。 */
    @Test
    public void operationRejectsNonPositiveProjectionId() {
        assertThrows(IllegalArgumentException.class, () -> OperationRequest.cancel(0L, 1L));
    }

    // ------------------------------------------------------------------ 回执

    /** 回执往返：操作码、结果码、投影 id、创建请求 id、定位载荷。 */
    @Test
    public void receiptRoundTrips() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeReceipt(
            new Receipt(Operation.CREATE, Status.SUCCESS, 77L, 42L, ResultDetail.none()));

        assertEquals(
            BlueprintPlacementProtocol.KIND_PROJECTION_RECEIPT,
            BlueprintPlacementProtocol.messageKind(frame));
        Receipt decoded = BlueprintPlacementProtocol.decodeReceipt(frame);
        assertEquals(Operation.CREATE, decoded.getOperation());
        assertEquals(Status.SUCCESS, decoded.getStatus());
        assertEquals(77L, decoded.getProjectionId());
        assertEquals(42L, decoded.getRequestId());
        assertEquals(ResultDetail.Kind.NONE, decoded.getDetail().getKind());
        assertFalse("裸构造的回执是受理帧", decoded.isSettled());
    }

    /**
     * <b>受理帧与终态帧必须可区分</b>：填充是唯一有两帧的操作（受理 / 终态）。
     *
     * <p>没有这个标志时两帧都是"操作 + SUCCESS"的回执，客户端无法区分"已经受理"和"已经建好"——
     * 玩家会在按下按钮的瞬间看到完成提示，而真正的失败结论随后被当成重复帧丢掉。</p>
     */
    @Test
    public void receiptDistinguishesAcceptanceFromTerminal() throws Exception {
        assertFalse("填充的受理回执不是终态", receiptOf(
            Receipt.operated(Operation.BUILD, Status.SUCCESS, 9L)).isSettled());
        assertTrue("填充的终态回执必须标记为终态", receiptOf(
            Receipt.settled(Operation.BUILD, Status.NOT_ENOUGH_ITEMS, 9L, ResultDetail.none())).isSettled());
        assertTrue("创建只有一帧，它就是终态", receiptOf(
            Receipt.created(Status.SUCCESS, 9L, 3L)).isSettled());
        assertTrue("即时操作（取消）的答复就是终态", receiptOf(
            Receipt.settled(Operation.CANCEL, Status.SUCCESS, 9L, ResultDetail.none())).isSettled());
    }

    private static Receipt receiptOf(Receipt receipt) throws IOException {
        return BlueprintPlacementProtocol.decodeReceipt(BlueprintPlacementProtocol.encodeReceipt(receipt));
    }

    /** 位置级定位必须逐字回来：它是玩家唯一能自己去核对的信息。 */
    @Test
    public void receiptCarriesPositionDetail() throws Exception {
        Receipt decoded = BlueprintPlacementProtocol.decodeReceipt(BlueprintPlacementProtocol.encodeReceipt(
            new Receipt(Operation.BUILD, Status.CONFLICT, 5L, 0L, ResultDetail.position(-1, 64, -20))));

        assertEquals(ResultDetail.Kind.POSITION, decoded.getDetail().getKind());
        assertEquals(-1, decoded.getDetail().getX());
        assertEquals(64, decoded.getDetail().getY());
        assertEquals(-20, decoded.getDetail().getZ());
    }

    /**
     * <b>首失败往返</b>：原始码、阶段、坐标、期望/实际必须逐字回来。
     *
     * <p>为什么这条不能只靠服务端日志：覆盖失败保留现场时终态码仍是实际首个失败类别，
     * 「最初为什么失败」只在这份载荷里——它在 wire 上丢一个字段，实机上就永久丢一条根因。</p>
     */
    @Test
    public void receiptCarriesTheFirstFailure() throws Exception {
        ExpectedActual states = ExpectedActual.of(
            "minecraft:chest/3 te=ignored",
            "minecraft:chest/3 te=minecraft:chest#{Items:[1x minecraft:stone]}");
        Receipt decoded = receiptOf(Receipt.settled(Operation.BUILD, Status.PLACEMENT_FAILED, 7L,
            ResultDetail.failure(
                new FirstFailure(Status.CONFLICT, ProgressStage.APPLY, states), 12, 64, -30)));

        assertEquals(Status.PLACEMENT_FAILED, decoded.getStatus());
        assertEquals(ResultDetail.Kind.FAILURE, decoded.getDetail().getKind());
        assertTrue("首失败必须带坐标", decoded.getDetail().isPositioned());
        assertEquals(12, decoded.getDetail().getX());
        assertEquals(64, decoded.getDetail().getY());
        assertEquals(-30, decoded.getDetail().getZ());
        FirstFailure failure = decoded.getDetail().getFailure();
        assertEquals("终态码不得覆盖原始码", Status.CONFLICT, failure.getOriginalStatus());
        assertEquals(ProgressStage.APPLY, failure.getStage());
        assertEquals(states.getExpected(), failure.getExpectedActual().getExpected());
        assertEquals(states.getActual(), failure.getExpectedActual().getActual());
        assertFalse(failure.getExpectedActual().isTruncated());
    }

    /**
     * <b>无坐标的首失败</b>（区块供给类）也必须能区分「没有位置」与「位置是全零」。
     *
     * <p>未采集的现场必须是 {@code null}：把它当成 {@code minecraft:air} 会让「诊断不了」在玩家那儿
     * 看起来像「世界确实是空的」。</p>
     */
    @Test
    public void receiptCarriesAPositionlessFirstFailure() throws Exception {
        Receipt decoded = receiptOf(Receipt.settled(Operation.BUILD, Status.PLACEMENT_FAILED, 8L,
            ResultDetail.failure(new FirstFailure(Status.CHUNK_UNLOADED, ProgressStage.PREFLIGHT))));

        assertEquals(ResultDetail.Kind.FAILURE, decoded.getDetail().getKind());
        assertFalse(decoded.getDetail().isPositioned());
        assertNull("未采集的现场必须是 null，不是空气",
            decoded.getDetail().getFailure().getExpectedActual());
        assertEquals(Status.CHUNK_UNLOADED, decoded.getDetail().getFailure().getOriginalStatus());
        assertEquals(ProgressStage.PREFLIGHT, decoded.getDetail().getFailure().getStage());
    }

    /**
     * <b>摘要按码点裁剪，且两侧都判长度</b>：上限是防畸形帧的，不随全量蓝图 NBT 伸缩。
     *
     * <p>裁剪必须按码点累加。先 {@code substring} 再假定字节数会切开代理对或多字节序列，
     * 把内容换成替换字符，字节数也不可控。<b>不是</b>"会被严格 UTF-8 读端拒帧"——写端
     * {@code getBytes} 早已把非法序列替换掉；严格解码防的是不可信方向（外部伪造的畸形帧）。</p>
     */
    @Test
    public void expectedActualClipsSummariesOnCodePointBoundaries() throws Exception {
        StringBuilder raw = new StringBuilder();
        for (int index = 0; index < 400; index++) {
            raw.append('测'); // 每个 3 字节：400 个 = 1200 字节，远超上限
        }
        ExpectedActual states = ExpectedActual.of(raw.toString(), "minecraft:air/0 te=none");

        assertTrue("超限摘要必须标记截断", states.isTruncated());
        assertTrue("裁剪后不得超过字节上限",
            states.getExpected().getBytes(java.nio.charset.Charset.forName("UTF-8")).length
                <= ExpectedActual.MAX_SUMMARY_BYTES);
        assertTrue("裁剪必须是原串的前缀（不得切开码点）",
            raw.toString().startsWith(states.getExpected()));
        // 512 / 3 = 170.67：170 个码点占 510 字节，第 171 个会到 513 字节而越界
        assertEquals("裁剪必须停在最后一个完整码点上", 170, states.getExpected().length());
        assertFalse("未超限的一侧不得被标记", ExpectedActual.of("a", "b").isTruncated());

        Receipt decoded = receiptOf(Receipt.settled(Operation.BUILD, Status.PLACEMENT_FAILED, 1L,
            ResultDetail.failure(new FirstFailure(Status.CONFLICT, ProgressStage.APPLY, states))));
        ExpectedActual roundTripped = decoded.getDetail().getFailure().getExpectedActual();
        assertTrue(roundTripped.isTruncated());
        assertEquals(states.getExpected(), roundTripped.getExpected());
    }

    /**
     * <b>非法 UTF-16 必须在构造时规范化</b>：{@code getBytes(UTF_8)} 会把孤立代理静默写成替换字符，
     * 若不在构造时过一遍同一套编解码，"对象里的字符串"与"线上往返后的字符串"就是两个值——
     * 客户端屏幕会与服务端日志给出不同现场。
     *
     * <p>同时钉住裁剪的字节模型与写出侧一致：孤立代理按替换后的 1 字节算，而不是按码点区间猜成 3 字节——
     * 后者会把一个 511 字节（本可保留）的摘要误截并错标 {@code truncated}。</p>
     */
    @Test
    public void expectedActualNormalizesUnpairedSurrogates() throws Exception {
        String loneSurrogate = "\uD800";
        ExpectedActual single = ExpectedActual.of(loneSurrogate, null);
        assertFalse("未超限不得标截断", single.isTruncated());
        assertEquals("孤立代理必须按写出侧的实际形态规范化", "?", single.getExpected());

        StringBuilder underLimit = new StringBuilder();
        for (int index = 0; index < 510; index++) {
            underLimit.append('a');
        }
        underLimit.append(loneSurrogate);
        // **定点边界**：510 个 'a' + 替换后的 1 字节 = 511 字节，本可原样保留。
        // 旧口径把孤立代理按码点区间算 3 字节（510 + 3 = 513 > 512），会误截并错标 truncated；
        // 新口径按替换后的实际字节算，511 <= 512 原样返回。刻意不放更短的串：490 个 'a' 时两个口径
        // 都不超限（493 <= 512），那一组没有区分力。
        ExpectedActual shortEnough = ExpectedActual.of(underLimit.toString(), null);
        assertFalse("511 字节的串不得被判超限", shortEnough.isTruncated());
        assertEquals(511, shortEnough.getExpected().length());

        // 往返后逐字相等：否则客户端看到的与服务端写下的就是两个值
        Receipt decoded = receiptOf(Receipt.settled(Operation.BUILD, Status.PLACEMENT_FAILED, 1L,
            ResultDetail.failure(new FirstFailure(Status.CONFLICT, ProgressStage.APPLY, shortEnough))));
        assertEquals(shortEnough.getExpected(),
            decoded.getDetail().getFailure().getExpectedActual().getExpected());
    }

    /**
     * <b>畸形帧必须拒收</b>：未知状态位与「没有摘要却标了截断」都是自相矛盾的载荷，
     * 把它们当可信回执读下去，客户端会照着假现场给玩家提示。
     */
    @Test
    public void receiptRejectsMalformedFirstFailureFlags() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeReceipt(Receipt.settled(Operation.BUILD,
            Status.PLACEMENT_FAILED, 1L,
            ResultDetail.failure(new FirstFailure(Status.CONFLICT, ProgressStage.APPLY), 1, 2, 3)));
        // 帧头 6 + 操作码 1 + 结果码 4 + 投影 id 8 + 请求 id 8 + 观测序号 8 + 载荷形态 1 + 坐标 12 = 48
        int flagsOffset = 48;

        byte[] unknownBit = frame.clone();
        unknownBit[flagsOffset] = (byte) (unknownBit[flagsOffset] | 0x10);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeReceipt(unknownBit));

        byte[] contradiction = frame.clone();
        contradiction[flagsOffset] = (byte) (contradiction[flagsOffset] | 0x08);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeReceipt(contradiction));
    }

    /**
     * <b>单边摘要与临界长度</b>：flags 的 expected / actual 两位相互独立，长度判据必须按实际字节数算。
     *
     * <p>这些形态此前没有任何定点断言：只采到一侧时另一侧必须是"未采集"而不是空串；恰好 512 字节要原样
     * 保留、513 才截断；四字节码点与三字节一样不许被切开。</p>
     */
    @Test
    public void expectedActualKeepsSingleSidedAndBoundarySummaries() throws Exception {
        ExpectedActual actualOnly = ExpectedActual.of(null, "minecraft:stone/0 te=none");
        assertNull("没采到的一侧必须原样是 null", actualOnly.getExpected());
        assertFalse(actualOnly.isTruncated());
        Receipt decoded = receiptOf(Receipt.settled(Operation.BUILD, Status.PLACEMENT_FAILED, 2L,
            ResultDetail.failure(new FirstFailure(Status.CONFLICT, ProgressStage.APPLY, actualOnly))));
        ExpectedActual roundTripped = decoded.getDetail().getFailure().getExpectedActual();
        assertNull("单边形态往返后另一侧仍必须是 null，不能变成空串", roundTripped.getExpected());
        assertEquals(actualOnly.getActual(), roundTripped.getActual());

        StringBuilder exactly = new StringBuilder();
        for (int index = 0; index < 512; index++) {
            exactly.append('a');
        }
        ExpectedActual atLimit = ExpectedActual.of(exactly.toString(), null);
        assertFalse("恰好 512 字节必须原样保留", atLimit.isTruncated());
        assertEquals(512, atLimit.getExpected().length());

        ExpectedActual overLimit = ExpectedActual.of(exactly.toString() + "a", null);
        assertTrue("513 字节必须截断", overLimit.isTruncated());
        assertEquals(512, overLimit.getExpected().length());

        // U+20000 是四字节码点。前缀取 509 而不是 510：正确宽度 509 + 4 = 513 > 512 必须丢；
        // 若把四字节错算成三字节，509 + 3 = 512 恰好合格、整串会被保留（码点数 510，Java length 511
        // ——U+20000 占两个 UTF-16 单元；且不标截断）——于是这条断言同时钉住"整块丢弃"与"宽度算对"，
        // 用 510 则两种宽度下都会丢、没有区分力。
        StringBuilder wide = new StringBuilder();
        for (int index = 0; index < 509; index++) {
            wide.append('a');
        }
        wide.appendCodePoint(0x20000);
        ExpectedActual clippedWide = ExpectedActual.of(wide.toString(), null);
        assertTrue("含四字节码点的超限串必须标截断", clippedWide.isTruncated());
        assertEquals("四字节码点必须整块丢弃，不得切一半", 509, clippedWide.getExpected().length());
        assertEquals(509, clippedWide.getExpected()
            .getBytes(java.nio.charset.Charset.forName("UTF-8")).length);
    }

    /**
     * <b>摘要字段自身的畸形帧必须拒收</b>：非法 UTF-8 字节与超限长度都不能被宽容读进来。
     *
     * <p>宽容解码会把非法字节换成替换字符（每个 3 字节），于是一个 512 字节的帧能解出 1536 字节的字符串
     * ——读入侧的字节上限就此被绕过。这里直接改帧字节来压这两条判据，并顺带钉住未知载荷形态。</p>
     */
    @Test
    public void receiptRejectsMalformedSummaryBytes() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeReceipt(Receipt.settled(Operation.BUILD,
            Status.PLACEMENT_FAILED, 1L, ResultDetail.failure(
                new FirstFailure(Status.CONFLICT, ProgressStage.APPLY,
                    ExpectedActual.of("expected", "actual")))));
        // 布局：帧头 6 + 操作码 1 + 结果码 4 + 投影 id 8 + 请求 id 8 + 观测序号 8 + 载荷形态 1 + 坐标 12
        //      + flags 1 + 原始码 4 + 阶段码 1 + 期望长度 2 + 期望字节…
        int detailKindOffset = 35;
        int expectedLengthOffset = 54;
        int expectedBytesOffset = 56;
        assertEquals("探针位置必须落在期望摘要的首字节上", (byte) 'e', frame[expectedBytesOffset]);

        // 三组都断"为什么被拒"而不只断类型：只断 IOException 时，一次读到一半的 EOF 也能让断言保持绿
        byte[] malformed = frame.clone();
        malformed[expectedBytesOffset] = (byte) 0x80;
        IOException invalidUtf8 = assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.decodeReceipt(malformed));
        assertTrue("必须是严格 UTF-8 拒绝，而不是别的读取错误",
            invalidUtf8.getMessage().contains("not valid UTF-8"));

        // 用**原本 Kind.NONE 的短帧**改形态码：这样"误把未知形态兜成 none"时整帧恰好合法（后面没有
        // 扩展块，readFlag / requireEof 都过得去），断言才会红。若拿上面那条带 FAILURE 扩展的帧去改，
        // 误兜成 none 后会读到 flags=6 再被 readFlag 拒绝——那拒绝来自别的判据，证明不了这条守卫。
        byte[] noneFrame = BlueprintPlacementProtocol.encodeReceipt(
            new Receipt(Operation.BUILD, Status.PLACEMENT_FAILED, 1L, 0L, ResultDetail.none()));
        byte[] unknownKind = noneFrame.clone();
        unknownKind[detailKindOffset] = 9; // 载荷形态只有 0/1/2 合法
        IOException badKind = assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.decodeReceipt(unknownKind));
        assertTrue("必须是未知载荷形态被拒", badKind.getMessage().contains("detail kind"));

        // **超长长度这一组必须用"字节真的完整"的帧**：只把长度字段改大时，readFully 会因为数据不足抛
        // EOFException（同样是 IOException），于是删掉长度守卫也能让断言保持绿——那是一条没有区分力的
        // 测试（独立审查实测指出）。这里先造一个 512 字节摘要的合法帧，再把长度改成 513、补上第 513 个
        // 字节，使长度与内容自洽：删掉守卫后解码会一路成功，断言才会红。
        StringBuilder atLimit = new StringBuilder();
        for (int index = 0; index < 512; index++) {
            atLimit.append('a');
        }
        byte[] limitFrame = BlueprintPlacementProtocol.encodeReceipt(Receipt.settled(Operation.BUILD,
            Status.PLACEMENT_FAILED, 3L, ResultDetail.failure(
                new FirstFailure(Status.CONFLICT, ProgressStage.APPLY,
                    ExpectedActual.of(atLimit.toString(), "actual")))));
        byte[] oversized = new byte[limitFrame.length + 1];
        System.arraycopy(limitFrame, 0, oversized, 0, expectedBytesOffset + 512);
        oversized[expectedLengthOffset] = 0x02;
        oversized[expectedLengthOffset + 1] = 0x01; // 0x0201 = 513
        oversized[expectedBytesOffset + 512] = (byte) 'a';
        System.arraycopy(limitFrame, expectedBytesOffset + 512, oversized,
            expectedBytesOffset + 513, limitFrame.length - (expectedBytesOffset + 512));
        IOException overlong = assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.decodeReceipt(oversized));
        assertTrue("必须是长度守卫拒绝，而不是读到一半的 EOF",
            overlong.getMessage().contains("too long"));
    }

    /**
     * <b>码表稳定</b>：每个结果码的线上值唯一且被显式钉住。
     *
     * <p>未发布期间协议可以整族推翻，但"推翻"必须是一次有意识的动作——把某个码的值改掉而没人发现，
     * 后果是客户端按错误的原因给玩家提示。这条用例让改动必须同时改测试。</p>
     */
    @Test
    public void statusCodesAreExplicitAndUnique() throws Exception {
        assertEquals(0, Status.SUCCESS.getCode());
        assertEquals(1, Status.PROJECTION_NOT_FOUND.getCode());
        assertEquals(2, Status.OWNER_ONLY.getCode());
        assertEquals(3, Status.STATE_NOT_ALLOWED.getCode());
        assertEquals(4, Status.STALE_BATCH.getCode());
        List<Integer> seen = new ArrayList<Integer>();
        for (Status status : Status.values()) {
            assertTrue("结果码不得重复：" + status, !seen.contains(Integer.valueOf(status.getCode())));
            seen.add(Integer.valueOf(status.getCode()));
            assertEquals("码必须能解回自身：" + status, status, Status.fromCode(status.getCode()));
        }
    }

    /** 未知结果码必须抛，而不是猜一个最接近的。 */
    @Test
    public void unknownStatusCodesAreRejected() {
        assertThrows(IOException.class, () -> Status.fromCode(9999));
    }

    /** 操作码同样逐个钉住并保证唯一。 */
    @Test
    public void operationCodesAreExplicitAndUnique() throws Exception {
        assertEquals(0, Operation.CREATE.getCode());
        assertEquals(1, Operation.FILL.getCode());
        assertEquals(6, Operation.BUILD.getCode());
        assertEquals(2, Operation.CANCEL.getCode());
        assertEquals(Operation.REMOVE, Operation.fromCode(3));
        assertEquals(3, Operation.REMOVE.getCode());
        assertEquals(4, Operation.REEDIT.getCode());
        assertEquals(5, Operation.MOVE.getCode());
        for (Operation operation : Operation.values()) {
            assertEquals(operation, Operation.fromCode(operation.getCode()));
        }
        assertThrows(IOException.class, () -> Operation.fromCode(99));
    }

    /** 投影状态的线上码显式映射且唯一（不由枚举声明顺序决定）。 */
    @Test
    public void projectionStateCodesRoundTrip() throws Exception {
        for (ProjectionState state : ProjectionState.values()) {
            assertEquals(
                state,
                BlueprintPlacementProtocol.projectionStateOf(
                    BlueprintPlacementProtocol.projectionStateCode(state)));
        }
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.projectionStateOf(99));
    }

    // ------------------------------------------------------------------ 视图

    /** 视图往返：投影概要 + 材料读数 + 截断标志。 */
    @Test
    public void viewRoundTrips() throws Exception {
        List<ProjectionReadout.MaterialLine> materials = new ArrayList<ProjectionReadout.MaterialLine>();
        materials.add(new ProjectionReadout.MaterialLine("minecraft:stone", 0, false, 3L, 5L));
        materials.add(new ProjectionReadout.MaterialLine("minecraft:chest", 3, true, 1L, 0L));
        View view = new View(java.util.Collections.singletonList(new ProjectionReadout(
            12L, "tester", ProjectionState.BUILDING, 0, 10, 64, -20,
                new ProjectionBox(10, 64, -20, 13, 70, -17), OrthogonalTransform.identity(),
                128L, 4096L, true, materials)), 1L);

        byte[] frame = BlueprintPlacementProtocol.encodeView(view);
        assertEquals(BlueprintPlacementProtocol.KIND_PROJECTION_VIEW, BlueprintPlacementProtocol.messageKind(frame));
        View decoded = BlueprintPlacementProtocol.decodeView(frame);

        assertEquals(1, decoded.getProjections().size());
        ProjectionReadout readout = decoded.getProjections().get(0);
        assertEquals(12L, readout.getId());
        assertEquals("tester", readout.getOwnerName());
        assertEquals(ProjectionState.BUILDING, readout.getState());
        assertEquals(10, readout.getOriginX());
        assertEquals(64, readout.getOriginY());
        assertEquals(-20, readout.getOriginZ());
        // 世界范围必须往返：客户端就是靠它在世界里画「这里有一份投影」的框
        assertEquals(10, readout.getBox().getMinX());
        assertEquals(64, readout.getBox().getMinY());
        assertEquals(-20, readout.getBox().getMinZ());
        assertEquals(13, readout.getBox().getMaxX());
        assertEquals(70, readout.getBox().getMaxY());
        assertEquals(-17, readout.getBox().getMaxZ());
        assertEquals(128L, readout.getDone());
        assertEquals(4096L, readout.getTotal());
        assertTrue(readout.isTruncated());
        assertEquals(2, readout.getMaterials().size());
        assertEquals("minecraft:chest", readout.getMaterials().get(1).getName());
        assertEquals(3, readout.getMaterials().get(1).getDamage());
        assertTrue(readout.getMaterials().get(1).isNbtMatched());
        assertEquals(0L, readout.getMaterials().get(1).getHave());
    }

    /** 算不出范围的投影照旧要能往返：它是玩家资产，只是世界里画不出框。 */
    @Test
    public void aViewWithoutABoxRoundTrips() throws Exception {
        View view = new View(java.util.Collections.singletonList(new ProjectionReadout(
            3L, "tester", ProjectionState.MARKED, 0, 0, 0, 0, null, OrthogonalTransform.identity(),
                0L, 0L, false, java.util.Collections.<ProjectionReadout.MaterialLine>emptyList())), 1L);

        ProjectionReadout decoded = BlueprintPlacementProtocol
            .decodeView(BlueprintPlacementProtocol.encodeView(view))
            .getProjections()
            .get(0);

        assertNull("范围未知必须原样往返（标志位 0），不能被解码成某个框", decoded.getBox());
    }

    /** 空视图是合法状态（服务端还没被标记任何投影），必须能往返。 */
    @Test
    public void emptyViewRoundTrips() throws Exception {
        View decoded = BlueprintPlacementProtocol.decodeView(
            BlueprintPlacementProtocol.encodeView(new View(java.util.Collections.<ProjectionReadout>emptyList(), 1L)));
        assertTrue(decoded.getProjections().isEmpty());
    }

    /** 材料读数条数超上限必须在编码时拒绝：视图是低频全量帧，不能让它无限长。 */
    @Test
    public void viewRejectsTooManyMaterialLines() {
        List<ProjectionReadout.MaterialLine> materials = new ArrayList<ProjectionReadout.MaterialLine>();
        for (int index = 0; index <= BlueprintPlacementProtocol.VIEW_MAX_MATERIAL_ENTRIES; index++) {
            materials.add(new ProjectionReadout.MaterialLine("minecraft:stone", 0, false, 1L, 1L));
        }
        View view = new View(java.util.Collections.singletonList(new ProjectionReadout(
            1L, "tester", ProjectionState.MARKED, 0, 0, 0, 0, null, OrthogonalTransform.identity(),
                0L, 0L, false, materials)), 1L);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.encodeView(view));
    }

    // ------------------------------------------------------------------ 进度

    /**
     * 进度载荷<b>不含帧头</b>、有界、可丢帧。
     *
     * <p>它走 realtime 通道：可丢弃、要新鲜度，因此不能带可靠通道那套头部。长度从"必须等于某个值"
     * 改成**上界**：定长把"字段多了少了"变成两端必须同时发版，而上界只需要保证畸形帧进不来——
     * 尾随字节另有 {@code requireEof} 挡着，所以"≤ 上界"不等于接受垃圾。</p>
     *
     * <p>载荷里带的是<b>完整运行身份</b>（世代 + 投影 + 操作 + 受理序号）：没有它，客户端无法判断
     * 这一帧属于哪一次运行，上一轮迟到的帧就会被画到这一轮上。</p>
     */
    @Test
    public void progressPayloadIsBoundedAndCarriesTheRunIdentity() throws Exception {
        RunSnapshot snapshot = snapshot(9L, Operation.BUILD.getCode(), 3L,
            BlueprintPlacementProtocol.ProgressStage.FINALIZE, 512L, 4096L, RunWait.CHUNKS, 7L);
        byte[] payload = BlueprintPlacementProtocol.encodeProgressPayload(snapshot);
        assertTrue("上界是防畸形帧的硬上限",
            payload.length <= BlueprintPlacementProtocol.PROGRESS_PAYLOAD_MAX_BYTES);

        RunSnapshot decoded = BlueprintPlacementProtocol.decodeProgressPayload(payload);
        assertEquals(9L, decoded.getIdentity().getProjectionId());
        assertEquals(EPOCH, decoded.getIdentity().getEpoch());
        assertEquals(Operation.BUILD.getCode(), decoded.getIdentity().getOperation());
        assertEquals(3L, decoded.getIdentity().getAttempt());
        assertEquals(512L, decoded.getDone());
        assertEquals(4096L, decoded.getTotal());
        assertEquals(BlueprintPlacementProtocol.ProgressStage.FINALIZE, decoded.getStage());
        assertEquals(RunWait.CHUNKS, decoded.getWait());
        assertEquals(7L, decoded.getWaitedMillis());
        // 首失败只走可靠通道：可丢帧的读数里它必须是"无载荷"，绝不能悄悄带上
        assertEquals(ResultDetail.Kind.NONE, decoded.getFirstFailure().getKind());
    }

    /** 相位 / 子相位 / 等待原因 / 处理量 / 计数的非法取值都必须拒收（逐字段判据，不靠定长）。 */
    @Test
    public void progressRejectsInvalidFields() throws Exception {
        byte[] payload = BlueprintPlacementProtocol.encodeProgressPayload(snapshot(9L,
            Operation.BUILD.getCode(), 3L, BlueprintPlacementProtocol.ProgressStage.APPLY,
            2L, 10L, RunWait.NONE, 0L));
        // 布局：观测修订号 8 → 身份 24（世代 4 + 投影 8 + 操作 4 + 受理序号 8）→ 相位 32、子相位 33、
        //      段序号 34（long，Q9）、处理量 42、总量 50、等待原因 58、等待时长 59、计数 67
        //      （charged/placed/lost 各 8）、警告聚合 91（skipped 8 + warningCount 8；realtime 不带样本与故障事实）
        byte[] badPhase = payload.clone();
        badPhase[32] = (byte) 255;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(badPhase));
        byte[] badStage = payload.clone();
        badStage[33] = (byte) 255;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(badStage));
        byte[] badWait = payload.clone();
        badWait[58] = (byte) 255;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(badWait));
        byte[] negativeDone = payload.clone();
        negativeDone[42] = (byte) 0x80;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(negativeDone));
        byte[] unknownCounter = payload.clone();
        unknownCounter[67] = (byte) 0xFF;
        unknownCounter[74] = (byte) 0xFE;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(unknownCounter));

        // 构造侧同样拦：未知计数只允许 -1
        assertThrows(IllegalArgumentException.class,
            () -> new RunCounters(-2L, RunCounters.UNKNOWN, RunCounters.UNKNOWN));
        assertThrows(IllegalArgumentException.class,
            () -> new RunSnapshot(new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 1L),
                RunPhase.INSTALLING, BlueprintPlacementProtocol.ProgressStage.APPLY, -1,
                5L, 4L, RunWait.NONE, 0L, RunCounters.unknown(), ResultDetail.none(), 1L));

        for (BlueprintPlacementProtocol.ProgressStage phase : BlueprintPlacementProtocol.ProgressStage.values()) {
            RunSnapshot decoded = BlueprintPlacementProtocol.decodeProgressPayload(
                BlueprintPlacementProtocol.encodeProgressPayload(snapshot(9L, Operation.BUILD.getCode(), 3L,
                    phase, 3_000_000_000L, 4_000_000_000L, RunWait.NONE, 0L)));
            assertEquals(phase, decoded.getStage());
            assertEquals(3_000_000_000L, decoded.getDone());
            assertEquals(4_000_000_000L, decoded.getTotal());
        }
    }

    /**
     * 视图项的运行标志是<b>互斥的四选一</b>：同时声明两个分支（例如既带 run 又带 outcome）必须拒收。
     *
     * <p>只检查"未知位"是不够的——组合位会让解码器按优先级静默丢掉其中一个已声明的分支，
     * 于是"帧说自己带了什么"与"实际解出什么"分叉。</p>
     */
    @Test
    public void sixLayerDirectionsSurviveCreateViewAndRealtime() throws Exception {
        for (int a = 0; a < 3; a++) for (LayerOrder.Direction d : LayerOrder.Direction.values()) {
            LayerOrder order = new LayerOrder(a, d);
            CreateIntent intent = new CreateIntent(1L, 0, -17, 32, 15, false, PlacementMode.STRICT,
                OrthogonalTransform.identity(), new byte[32], 1L, 1L, 1, new byte[0], order);
            CreateIntent decoded = BlueprintPlacementProtocol.decodeCreate(BlueprintPlacementProtocol.encodeCreate(intent));
            assertTrue(decoded.getLayerOrder().equals(order));
            assertTrue(decoded.toCreateRequest(new byte[1]).getLayerOrder().equals(order));
            RunIdentity id = new RunIdentity(7, 1L, Operation.BUILD.getCode(), 1L);
            RunSnapshot run = new RunSnapshot(id, RunPhase.INSTALLING, null, 2147483648L, 1L, 10L,
                RunWait.NONE, 0L, RunCounters.unknown(), RunWarnings.none(), ResultDetail.none(), 2L, order, 12L);
            byte[] bytes = BlueprintPlacementProtocol.encodeProgressPayload(run);
            assertTrue(bytes.length <= BlueprintPlacementProtocol.PROGRESS_PAYLOAD_MAX_BYTES);
            RunSnapshot copy = BlueprintPlacementProtocol.decodeProgressPayload(bytes);
            assertTrue(copy.getLayerOrder().equals(order) && copy.getLayerIndex() == 12L && copy.getSegmentIndex() == 2147483648L);
            ProjectionReadout row = new ProjectionReadout(1L, "owner", ProjectionState.BUILDING, 0, -17, 32, 15,
                null, OrthogonalTransform.identity(), 1L, 10L, false, Collections.<ProjectionReadout.MaterialLine>emptyList(),
                run, null, id, true, null, 0L, BudgetStatus.UNKNOWN, 0L, 0L, 0L,
                DemandStatus.UNKNOWN, Collections.<SupplySnapshot>emptyList(), order);
            ProjectionReadout restored = BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
                new View(Collections.singletonList(row), 3L))).getProjections().get(0);
            assertTrue(restored.getLayerOrder().equals(order) && restored.getRun().getLayerIndex() == 12L);
            byte[] invalid = bytes.clone(); invalid[invalid.length - 10] = 3;
            try { BlueprintPlacementProtocol.decodeProgressPayload(invalid); throw new AssertionError("非法轴未拒绝"); }
            catch (java.io.IOException expected) { }
            invalid = bytes.clone(); invalid[invalid.length - 9] = 2;
            try { BlueprintPlacementProtocol.decodeProgressPayload(invalid); throw new AssertionError("非法方向未拒绝"); }
            catch (java.io.IOException expected) { }
            try { BlueprintPlacementProtocol.decodeProgressPayload(Arrays.copyOf(bytes, bytes.length + 1));
                throw new AssertionError("尾随字节未拒绝"); }
            catch (java.io.IOException expected) { }
        }
    }

    @Test
    public void viewRunFlagsRejectContradictoryCombinations() throws Exception {
        ProjectionReadout identityOnly = new ProjectionReadout(
            9L, "owner", ProjectionState.BUILDING, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), 0, 0, false,
            java.util.Collections.<ProjectionReadout.MaterialLine>emptyList(),
            null, null, new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 1L));
        byte[] frame = BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(identityOnly), 1L));
        // 身份是这一项的最后一段（正文 24 字节），标志位紧在它之前
        // 任务十三在 readout 末尾新增 1 字节 observation presence flag（无摘要也写 0），尾部定位整体多减 1
        int flagsAt = frame.length - 29 - 1;
        assertEquals(4, frame[flagsAt]);
        byte[] contradictory = frame.clone();
        contradictory[flagsAt] = (byte) 3; // HAS_RUN | HAS_OUTCOME：两个分支同时声明
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(contradictory));
    }

    /**
     * 观测修订号必须为正：这是一条**协议约定**——0 留给"不携带观测水位"（创建 / 拒绝 / 即时操作回执），
     * -1 留给客户端"还没有读数 / 还没收到清单"的哨兵。值域划开之后，非正值只可能是产生侧或线路错误，
     * 不需要在"真水位"与"没有水位"之间猜。（不是"0 比 -1 更旧"：0 &gt; -1。）守卫本身两侧同源。
     */
    @Test
    public void viewAndSnapshotRejectNonPositiveRevision() {
        assertThrows(IllegalArgumentException.class, () -> new View(
            java.util.Collections.<ProjectionReadout>emptyList(), 0L));
        assertThrows(IllegalArgumentException.class, () -> new View(
            java.util.Collections.<ProjectionReadout>emptyList(), -1L));
        assertThrows(IllegalArgumentException.class, () -> new RunSnapshot(
            new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 1L), RunPhase.INSTALLING,
            ProgressStage.APPLY, -1, 0L, 0L, RunWait.NONE, 0L, RunCounters.unknown(),
            ResultDetail.none(), 0L));
    }

    /**
     * <b>Q18 码表钉住：显式码值 + 取值集合都不许漂移。</b>
     *
     * <p>此前只有"遍历 values() 往返"的用例——重排码值、或把已删除的 SNAPSHOT 加回来都能全绿。
     * 本条同时钉住取值集合与每个显式码。</p>
     */
    @Test
    public void progressStageCodeTableIsPinned() {
        Set<String> names = new LinkedHashSet<String>();
        for (ProgressStage stage : ProgressStage.values()) {
            names.add(stage.name());
        }
        assertEquals("取值集合必须恰为 Q18 裁定后的十个（不得加回 SNAPSHOT / ROLLBACK_VERIFY /"
            + " ROLLBACK_NOTIFY，也不得新增 PREPARE / CHECK）",
            new LinkedHashSet<String>(Arrays.asList(
                "PREFLIGHT", "APPLY", "FINALIZE", "VERIFY", "NOTIFY", "RELEASE",
                "ROLLBACK", "ROLLBACK_FINALIZE", "REMOVE", "MOVE")),
            names);

        assertEquals(1, ProgressStage.PREFLIGHT.getCode());
        assertEquals(2, ProgressStage.APPLY.getCode());
        assertEquals(3, ProgressStage.FINALIZE.getCode());
        assertEquals(4, ProgressStage.VERIFY.getCode());
        assertEquals(5, ProgressStage.NOTIFY.getCode());
        assertEquals(6, ProgressStage.RELEASE.getCode());
        assertEquals(7, ProgressStage.ROLLBACK.getCode());
        assertEquals(8, ProgressStage.ROLLBACK_FINALIZE.getCode());
        assertEquals(9, ProgressStage.REMOVE.getCode());
        assertEquals(10, ProgressStage.MOVE.getCode());

        assertTrue("删 SNAPSHOT 后只有 PREFLIGHT 算准备相位", ProgressStage.PREFLIGHT.isPreparing());
        for (ProgressStage stage : ProgressStage.values()) {
            if (stage != ProgressStage.PREFLIGHT) {
                assertFalse(stage + " 不得再算准备相位", stage.isPreparing());
            }
        }
    }

    /** 解码侧与构造侧同源拒收：产生侧写错不能靠对端"看起来还能解"蒙过去。 */
    @Test
    public void decoderRejectsNonPositiveRevision() throws Exception {
        byte[] viewFrame = BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.<ProjectionReadout>emptyList(), 1L));
        // 帧头 6 字节之后就是整份清单的修订号（long），把它清零
        byte[] zeroed = viewFrame.clone();
        for (int i = 6; i < 14; i++) {
            zeroed[i] = 0;
        }
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(zeroed));
    }


    /** 超长载荷、空载荷与尾随字节都必须拒绝。 */
    @Test
    public void progressPayloadRejectsOverlongAndTrailingBytes() throws Exception {
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(
            new byte[BlueprintPlacementProtocol.PROGRESS_PAYLOAD_MAX_BYTES + 1]));
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(null));

        byte[] payload = BlueprintPlacementProtocol.encodeProgressPayload(snapshot(9L,
            Operation.BUILD.getCode(), 3L, BlueprintPlacementProtocol.ProgressStage.APPLY,
            2L, 10L, RunWait.NONE, 0L));
        byte[] trailing = new byte[payload.length + 1];
        System.arraycopy(payload, 0, trailing, 0, payload.length);
        assertThrows("尾随字节意味着两端对载荷长度的理解不一致", IOException.class,
            () -> BlueprintPlacementProtocol.decodeProgressPayload(trailing));
    }

    /**
     * <b>过短载荷同样必须拒绝</b>。
     *
     * <p>"改成有界"撤销的是"长度恒等于某个数"这条承诺，不是长度校验本身：字段读到一半就没了、
     * 与多出一截尾随字节一样，都说明两端对这段载荷的理解不一致。只写上界会漏掉这一半。</p>
     */
    @Test
    public void progressPayloadRejectsTruncatedBytes() throws Exception {
        byte[] payload = BlueprintPlacementProtocol.encodeProgressPayload(snapshot(9L,
            Operation.BUILD.getCode(), 3L, BlueprintPlacementProtocol.ProgressStage.APPLY,
            2L, 10L, RunWait.NONE, 0L));
        for (int keep : new int[] { 0, 1, payload.length / 2, payload.length - 1 }) {
            byte[] truncated = new byte[keep];
            System.arraycopy(payload, 0, truncated, 0, keep);
            assertThrows("截到 " + keep + " 字节仍然读得完，说明长度校验漏了", IOException.class,
                () -> BlueprintPlacementProtocol.decodeProgressPayload(truncated));
        }
    }

    /**
     * <b>同一投影连续两次同类变更必须得到不同身份</b>。
     *
     * <p>身份若退回"用填充批次号"，移除与移动（都没有批次号）的第二次运行会与第一次撞成同一个，
     * 上一次的迟到帧就又能通过客户端的归属判定。这条判据由受理序号闭合：它每次运行都唯一且为正。</p>
     */
    @Test
    public void identitiesOfConsecutiveRunsDifferByAttempt() {
        RunIdentity first = new RunIdentity(EPOCH, 9L, Operation.MOVE.getCode(), 5L);
        RunIdentity second = new RunIdentity(EPOCH, 9L, Operation.MOVE.getCode(), 6L);
        assertFalse("同一投影、同一操作的两次运行必须是不同身份", first.sameRun(second));
        assertTrue(first.sameRun(new RunIdentity(EPOCH, 9L, Operation.MOVE.getCode(), 5L)));
        assertFalse("世代不同即不是同一次会话的读数",
            first.sameRun(new RunIdentity(EPOCH + 1, 9L, Operation.MOVE.getCode(), 5L)));
        // 受理序号恒为正：0 与负数都不是合法身份
        assertThrows(IllegalArgumentException.class,
            () -> new RunIdentity(EPOCH, 9L, Operation.MOVE.getCode(), 0L));
        assertThrows(IllegalArgumentException.class,
            () -> new RunIdentity(EPOCH, 9L, Operation.MOVE.getCode(), -1L));
    }

    /**
     * <b>视图必须带上在途运行，且首失败随可靠视图完整往返</b>。
     *
     * <p>realtime 载荷刻意不带首失败（可丢帧的通道不承担"必须到达"），所以"断线重连后查询"要能拿到
     * 现场，就只能靠视图这一路——这条用例同时钉住两件事：视图里的 run 不为空，以及首失败原载荷
     * 在新消息族里往返之后仍然完整（原始码 / 阶段 / 坐标）。</p>
     */
    @Test
    public void viewCarriesTheRunSnapshotWithItsFirstFailure() throws Exception {
        RunSnapshot run = new RunSnapshot(new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L),
            RunPhase.ROLLING_BACK, BlueprintPlacementProtocol.ProgressStage.ROLLBACK_FINALIZE, 2,
            5L, 10L, RunWait.CHUNKS, 250L,
            new RunCounters(4L, RunCounters.UNKNOWN, 1L),
            ResultDetail.failure(new FirstFailure(Status.CONFLICT, ProgressStage.APPLY), 1, 64, -2), 1L);
        ProjectionReadout readout = new ProjectionReadout(
            9L, "owner", ProjectionState.BUILDING, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), 5L, 10L, false,
            java.util.Collections.<ProjectionReadout.MaterialLine>emptyList(), run);

        View decoded = BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(readout), 1L)));

        RunSnapshot shipped = decoded.getProjections().get(0).getRun();
        assertNotNull("在途运行必须随视图下发", shipped);
        assertEquals(9L, shipped.getIdentity().getProjectionId());
        assertEquals(EPOCH, shipped.getIdentity().getEpoch());
        assertEquals(Operation.BUILD.getCode(), shipped.getIdentity().getOperation());
        assertEquals(3L, shipped.getIdentity().getAttempt());
        assertEquals(RunPhase.ROLLING_BACK, shipped.getPhase());
        assertEquals(BlueprintPlacementProtocol.ProgressStage.ROLLBACK_FINALIZE, shipped.getStage());
        assertEquals(2, shipped.getSegmentIndex());
        assertEquals(RunWait.CHUNKS, shipped.getWait());
        assertEquals(250L, shipped.getWaitedMillis());
        assertEquals(4L, shipped.getCounters().getCharged());
        assertEquals(RunCounters.UNKNOWN, shipped.getCounters().getPlaced());
        assertEquals(1L, shipped.getCounters().getLost());
        FirstFailure root = shipped.getFirstFailure().getFailure();
        assertNotNull("首失败必须随可靠视图往返", root);
        assertEquals(Status.CONFLICT, root.getOriginalStatus());
        assertEquals(ProgressStage.APPLY, root.getStage());
        assertEquals(1, shipped.getFirstFailure().getX());
        assertEquals(64, shipped.getFirstFailure().getY());
        assertEquals(-2, shipped.getFirstFailure().getZ());
    }

    /** 没有在途运行时视图项的运行位必须为空，而不是伪造一个运行。 */
    @Test
    public void viewOmitsTheRunWhenNothingIsInFlight() throws Exception {
        ProjectionReadout idle = new ProjectionReadout(
            9L, "owner", ProjectionState.MARKED, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), 0L, 0L, false,
            java.util.Collections.<ProjectionReadout.MaterialLine>emptyList(), null);
        View decoded = BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(idle), 1L)));
        assertNull(decoded.getProjections().get(0).getRun());
    }

    /**
     * <b>受理帧 / 终态帧 / 拒绝帧是三类不同事件</b>：受理带身份不带终态，终态两者同源，
     * 拒绝两者都不带。混为一谈时，玩家发出一次被拒的重复填充就会以为当前运行已经结束。
     */
    @Test
    public void receiptDistinguishesAcceptanceOutcomeAndRejection() throws Exception {
        RunIdentity identity = new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L);

        Receipt accepted = receiptOf(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 9L, identity, 7L));
        assertEquals(identity, accepted.getRun());
        assertNull("受理帧没有终态", accepted.getOutcome());
        assertFalse(accepted.isSettled());

        RunOutcome outcome = new RunOutcome(identity, RunPhase.PARTIAL_ERROR, Status.PLACEMENT_FAILED,
            ResultDetail.failure(new FirstFailure(Status.CONFLICT, ProgressStage.APPLY), 1, 64, -2),
            new RunCounters(7L, RunCounters.UNKNOWN, RunCounters.UNKNOWN));
        Receipt settled = receiptOf(Receipt.settled(Operation.BUILD, 9L, outcome, 8L));
        assertEquals("终态帧的运行身份与终态同源", identity, settled.getRun());
        assertEquals(identity, settled.getOutcome().getIdentity());
        assertEquals(RunPhase.PARTIAL_ERROR, settled.getOutcome().getPhase());
        assertEquals(Status.PLACEMENT_FAILED, settled.getOutcome().getStatus());
        assertEquals(7L, settled.getOutcome().getCounters().getCharged());
        assertEquals(Status.CONFLICT,
            settled.getOutcome().getDetail().getFailure().getOriginalStatus());
        assertEquals(64, settled.getOutcome().getDetail().getY());
        assertTrue(settled.isSettled());

        Receipt rejected = receiptOf(Receipt.operated(Operation.BUILD, Status.STATE_NOT_ALLOWED, 9L));
        assertNull("被拒绝的请求不产生运行", rejected.getRun());
        assertNull(rejected.getOutcome());
    }

    /** 终态只有终态相位、且 status/detail 必须与回执同一份——两处各写一份就会同帧自相矛盾。 */
    @Test
    public void receiptAndOutcomeRejectInconsistentConstruction() {
        RunIdentity identity = new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L);
        assertThrows(IllegalArgumentException.class, () -> new RunOutcome(
            identity, RunPhase.INSTALLING, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown()));
        RunOutcome outcome = new RunOutcome(identity, RunPhase.DONE, Status.SUCCESS,
            ResultDetail.none(), RunCounters.unknown());
        // 结果码与终态不一致
        assertThrows(IllegalArgumentException.class, () -> new Receipt(
            Operation.BUILD, Status.PLACEMENT_FAILED, 9L, 0L, ResultDetail.none(), identity, outcome, true, 9L));
        // 运行身份与终态不属于同一次运行（同一投影、受理序号不同）
        assertThrows(IllegalArgumentException.class, () -> new Receipt(
            Operation.BUILD, Status.SUCCESS, 9L, 0L, ResultDetail.none(),
            new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 4L), outcome, true, 10L));
        // 运行身份属于另一份投影：产生侧当场拒绝，而不是等对端整帧丢弃
        assertThrows(IllegalArgumentException.class, () -> new Receipt(
            Operation.BUILD, Status.SUCCESS, 9L, 0L, ResultDetail.none(),
            new RunIdentity(EPOCH, 10L, Operation.BUILD.getCode(), 3L), null, false, 11L));
    }

    @Test
    public void actionCountersAndSegmentPlanningRoundTripWithoutChangingMaterialCounters() throws Exception {
        RunSnapshot snapshot = new RunSnapshot(new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L),
            RunPhase.INSTALLING, ProgressStage.APPLY, 4L, 2L, 10L, RunWait.NONE, 0L,
            new RunCounters(17L, 5L, 1L, 2L, 15L, 20L), RunWarnings.none(), ResultDetail.none(), 2L,
            null, -1L, new BuildActionCounters(3L, 4L, 1L, 5L, 2L, 6L),
            SegmentPlanState.FROZEN, 7L, true);

        RunSnapshot decoded = BlueprintPlacementProtocol.decodeProgressPayload(
            BlueprintPlacementProtocol.encodeProgressPayload(snapshot));
        assertTrue(decoded.hasActionCounters());
        assertEquals(3L, decoded.getActionCounters().getSkippedAir());
        assertEquals(4L, decoded.getActionCounters().getSkippedMatched());
        assertEquals(1L, decoded.getActionCounters().getSkippedOccupied());
        assertEquals(5L, decoded.getActionCounters().getPlaced());
        assertEquals(2L, decoded.getActionCounters().getRemovedThenPlaced());
        assertEquals(6L, decoded.getActionCounters().getFailed());
        assertEquals(SegmentPlanState.FROZEN, decoded.getSegmentPlanState());
        assertEquals(7L, decoded.getSegmentPlannedActions());
        assertTrue(decoded.isSegmentActionPlanningEnabled());
        assertEquals(17L, decoded.getCounters().getCharged());
        assertEquals(5L, decoded.getCounters().getPlaced());
        assertEquals(1L, decoded.getCounters().getLost());
        assertEquals(2L, decoded.getCounters().getRefunded());
        assertEquals(15L, decoded.getCounters().getNetConsumed());
        assertEquals(20L, decoded.getCounters().getSupplied());
    }

    @Test
    public void oldSnapshotWithoutActionExtensionKeepsMaterialCountersAndReportsUnknownStats() throws Exception {
        RunSnapshot decoded = BlueprintPlacementProtocol.decodeProgressPayload(
            BlueprintPlacementProtocol.encodeProgressPayload(new RunSnapshot(
                new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L),
                RunPhase.INSTALLING, ProgressStage.APPLY, -1L, 2L, 10L, RunWait.NONE, 0L,
                new RunCounters(4L, RunCounters.UNKNOWN, RunCounters.UNKNOWN), ResultDetail.none(), 1L)));
        assertFalse(decoded.hasActionCounters());
        assertEquals(SegmentPlanState.UNKNOWN, decoded.getSegmentPlanState());
        assertEquals(-1L, decoded.getSegmentPlannedActions());
        assertEquals(4L, decoded.getCounters().getCharged());
        assertEquals(RunCounters.UNKNOWN, decoded.getCounters().getPlaced());
        assertEquals(RunCounters.UNKNOWN, decoded.getCounters().getLost());
    }

    /** 未知计数（-1）必须与 0 区分开：界面据此显示"未统计"而不是"一个都没建成"。 */
    @Test
    public void unknownCountersStayDistinctFromZeroAcrossTheWire() throws Exception {
        RunSnapshot snapshot = new RunSnapshot(new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L),
            RunPhase.INSTALLING, BlueprintPlacementProtocol.ProgressStage.APPLY, -1, 2L, 10L,
            RunWait.NONE, 0L, new RunCounters(4L, RunCounters.UNKNOWN, RunCounters.UNKNOWN),
            ResultDetail.none(), 1L);
        RunCounters decoded = BlueprintPlacementProtocol.decodeProgressPayload(
            BlueprintPlacementProtocol.encodeProgressPayload(snapshot)).getCounters();
        assertEquals(4L, decoded.getCharged());
        assertEquals(RunCounters.UNKNOWN, decoded.getPlaced());
        assertNotEquals("未知不是 0", 0L, decoded.getPlaced());
        assertEquals(RunCounters.UNKNOWN, decoded.getLost());
    }

    /**
     * <b>RunWarnings 的模型校验（Q8）</b>：负计数拒收；样本超过上界只截断样本、不减聚合总数；
     * 超长文本按 UTF-8 字节截断且不切断多字节字符。
     */
    @Test
    public void runWarningsModelIsBoundedAndRejectsNegativeCounters() {
        assertThrows(IllegalArgumentException.class,
            () -> BlueprintPlacementProtocol.RunWarnings.of(-1L, 0L, null, null));
        assertThrows(IllegalArgumentException.class,
            () -> BlueprintPlacementProtocol.RunWarnings.of(0L, -1L, null, null));

        List<String> many = new ArrayList<String>();
        for (int index = 0; index < BlueprintPlacementProtocol.RunWarnings.MAX_SAMPLES + 5; index++) {
            many.add("sample-" + index);
        }
        BlueprintPlacementProtocol.RunWarnings bounded =
            BlueprintPlacementProtocol.RunWarnings.of(7L, 11L, many, null);
        assertEquals("样本被上界截断", BlueprintPlacementProtocol.RunWarnings.MAX_SAMPLES,
            bounded.getSamples().size());
        assertEquals("聚合总数不因样本截断而减少", 7L, bounded.getSkippedCount());
        assertEquals(11L, bounded.getWarningCount());

        StringBuilder longText = new StringBuilder();
        for (int index = 0; index < 200; index++) {
            longText.append('中');
        }
        BlueprintPlacementProtocol.RunWarnings clipped = BlueprintPlacementProtocol.RunWarnings.of(
            1L, 1L, java.util.Arrays.asList(longText.toString()), longText.toString());
        String sample = clipped.getSamples().get(0);
        assertTrue("样本必须被字节上界截断", sample.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
            <= BlueprintPlacementProtocol.RunWarnings.MAX_SAMPLE_BYTES);
        assertFalse("截断不得切断多字节字符", sample.contains("\uFFFD"));
        assertTrue("存储故障文本同样按字节截断",
            clipped.getStorageFailure().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                <= BlueprintPlacementProtocol.RunWarnings.MAX_STORAGE_FAILURE_BYTES);
        assertTrue(clipped.isPersistentlyUnreliable());
        assertFalse("没有故障时不是不可靠",
            BlueprintPlacementProtocol.RunWarnings.none().isPersistentlyUnreliable());
        assertTrue(BlueprintPlacementProtocol.RunWarnings.none().isEmpty());
    }

    /**
     * <b>可靠视图带完整 warnings（聚合 + 样本 + storageFailure），realtime 进度只带聚合两读数</b>：
     * 可丢帧的通道不承担"必须到达"的诊断。
     */
    @Test
    public void reliableChannelsCarryWarningsWhileRealtimeOnlyCarriesAggregates() throws Exception {
        BlueprintPlacementProtocol.RunWarnings warnings = BlueprintPlacementProtocol.RunWarnings.of(
            3L, 4L, java.util.Arrays.asList("drift at 1,64,-2"), "disk full");
        RunSnapshot run = new RunSnapshot(new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L),
            RunPhase.COMPLETE_WITH_SKIPS, ProgressStage.VERIFY, 0L, 8L, 8L, RunWait.NONE, 0L,
            new RunCounters(8L, 8L, 0L), warnings, ResultDetail.none(), 1L);
        ProjectionReadout readout = new ProjectionReadout(
            9L, "owner", ProjectionState.BUILDING, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), 8L, 8L, false,
            java.util.Collections.<ProjectionReadout.MaterialLine>emptyList(), run);

        RunSnapshot shipped = BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(readout), 1L)))
            .getProjections().get(0).getRun();
        assertEquals(3L, shipped.getWarnings().getSkippedCount());
        assertEquals(4L, shipped.getWarnings().getWarningCount());
        assertEquals(1, shipped.getWarnings().getSamples().size());
        assertEquals("drift at 1,64,-2", shipped.getWarnings().getSamples().get(0));
        assertEquals("disk full", shipped.getWarnings().getStorageFailure());

        RunSnapshot realtime = BlueprintPlacementProtocol.decodeProgressPayload(
            BlueprintPlacementProtocol.encodeProgressPayload(run));
        assertEquals(3L, realtime.getWarnings().getSkippedCount());
        assertEquals(4L, realtime.getWarnings().getWarningCount());
        assertTrue("realtime 不带限量样本", realtime.getWarnings().getSamples().isEmpty());
        assertNull("realtime 不带存储故障事实", realtime.getWarnings().getStorageFailure());
    }

    /** 终态 RunOutcome 也随可靠视图携带 storageFailure，可靠查询据此答"持久化不可靠"。 */
    @Test
    public void terminalOutcomeCarriesStorageFailureOnTheReliablePath() throws Exception {
        RunIdentity identity = new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L);
        RunOutcome outcome = new RunOutcome(identity, RunPhase.COMPLETE_WITH_SKIPS, Status.SUCCESS,
            ResultDetail.none(), new RunCounters(8L, 8L, 0L),
            BlueprintPlacementProtocol.RunWarnings.of(1L, 2L,
                java.util.Arrays.asList("drift"), "could not persist"));
        ProjectionReadout readout = new ProjectionReadout(
            9L, "owner", ProjectionState.MARKED, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), 8L, 8L, false,
            java.util.Collections.<ProjectionReadout.MaterialLine>emptyList(), null, outcome);

        RunOutcome shipped = BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(readout), 1L)))
            .getProjections().get(0).getOutcome();
        assertNotNull("终态必须随可靠视图下发", shipped);
        assertEquals("could not persist", shipped.getWarnings().getStorageFailure());
        assertTrue(shipped.getWarnings().isPersistentlyUnreliable());
        assertEquals("drift", shipped.getWarnings().getSamples().get(0));
    }

    /** 非法样本数与非法标志位必须在解码侧拒收（当前格式单一，不做容错读）。 */
    @Test
    public void warningsRejectIllegalSampleCountAndFlags() throws Exception {
        RunSnapshot run = new RunSnapshot(new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L),
            RunPhase.INSTALLING, ProgressStage.APPLY, 0L, 1L, 2L, RunWait.NONE, 0L,
            RunCounters.unknown(), BlueprintPlacementProtocol.RunWarnings.none(),
            ResultDetail.none(), 1L);
        ProjectionReadout readout = new ProjectionReadout(
            9L, "owner", ProjectionState.BUILDING, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), 1L, 2L, false,
            java.util.Collections.<ProjectionReadout.MaterialLine>emptyList(), run);
        byte[] frame = BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(readout), 1L));
        // 先确认干净帧可解：下面的字节偏移锚在真实布局上（warnings 块 + 无定位载荷）
        BlueprintPlacementProtocol.decodeView(frame);

        byte[] tooMany = frame.clone();
        tooMany[tooMany.length - 20] = (byte) (BlueprintPlacementProtocol.RunWarnings.MAX_SAMPLES + 1);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(tooMany));

        byte[] badFlag = frame.clone();
        badFlag[badFlag.length - 19] = (byte) 2;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(badFlag));
    }

    private static final int EPOCH = 7;

    private static RunSnapshot snapshot(long projectionId, int operation, long attempt,
        BlueprintPlacementProtocol.ProgressStage stage, long done, long total, RunWait wait, long waited) {
        return new RunSnapshot(new RunIdentity(EPOCH, projectionId, operation, attempt),
            RunPhase.INSTALLING, stage, -1, done, total, wait, waited,
            RunCounters.unknown(), ResultDetail.none(), 1L);
    }

    // ------------------------------------------------------------------ 帧校验

    /** 尾随字节必须拒绝：多出来的字节意味着两端对"这一帧有多长"理解不一致。 */
    @Test
    public void trailingBytesAreRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create());
        byte[] padded = new byte[frame.length + 1];
        System.arraycopy(frame, 0, padded, 0, frame.length);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeCreate(padded));
    }

    /** 魔数不符必须拒绝。 */
    @Test
    public void wrongMagicIsRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create());
        frame[0] = 0;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(frame));
    }

    /** 版本不符必须拒绝：未发布的"直接推翻"策略要求两端严格同版本，不做兼容分派。 */
    @Test
    public void wrongVersionIsRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create());
        frame[4] = 1;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(frame));
    }

    /** kind 不在白名单里必须拒绝。 */
    @Test
    public void unknownKindIsRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create());
        frame[5] = 99;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(frame));
        assertTrue(!BlueprintPlacementProtocol.isKnownKind(99));
        assertTrue(BlueprintPlacementProtocol.isKnownKind(BlueprintPlacementProtocol.KIND_PROJECTION_VIEW));
    }

    /** kind 与解码方法不匹配必须拒绝（拿视图帧去解创建请求）。 */
    @Test
    public void mismatchedKindIsRejected() throws Exception {
        byte[] viewFrame = BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.<ProjectionReadout>emptyList(), 1L));
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeCreate(viewFrame));
    }

    /** 比帧头还短的输入必须拒绝，而不是抛越界异常。 */
    @Test
    public void shortFrameIsRejected() {
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(new byte[] { 1, 2 }));
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(null));
    }

    // ------------------------------------------------------------------ 上限协商

    /** 上限协商两条消息往返（协商域在本次整族替换中原样保留）。 */
    @Test
    public void limitNegotiationRoundTrips() throws Exception {
        byte[] request = BlueprintPlacementProtocol.encodeLimitRequest(1 << 20);
        assertEquals(BlueprintPlacementProtocol.KIND_LIMIT_REQUEST, BlueprintPlacementProtocol.messageKind(request));
        assertEquals(1 << 20, BlueprintPlacementProtocol.decodeLimitRequest(request));

        byte[] result = BlueprintPlacementProtocol.encodeLimitResult(4096);
        assertEquals(BlueprintPlacementProtocol.KIND_LIMIT_RESULT, BlueprintPlacementProtocol.messageKind(result));
        assertEquals(4096, BlueprintPlacementProtocol.decodeLimitResult(result));
    }

    // ------------------------------------------------------------------ 能力声明

    private static CapabilityManifest declaredCapabilities(String contract) {
        java.util.Map<ContentId, Set<ContentId>> contents = new java.util.LinkedHashMap<ContentId, Set<ContentId>>();
        contents.put(ContentId.parse("minecraft:stone"), new LinkedHashSet<ContentId>(Arrays.asList(
            ContentId.parse("qz_architect:resolve"), ContentId.parse("qz_architect:transform"))));
        contents.put(ContentId.parse("minecraft:water"),
            new LinkedHashSet<ContentId>(Arrays.asList(ContentId.parse("qz_architect:fluid_source"))));
        return CapabilityManifest.of(BlueprintPlacementProtocol.protocolVersion(), contract, 42L,
            EnvironmentManifest.unknown(), contents);
    }

    /** 能力声明往返：协议版本、契约版本（含缺失）、规则代与内容 → 能力种类逐项保留。 */
    @Test
    public void capabilityDeclarationRoundTrips() throws Exception {
        CapabilityManifest declared = declaredCapabilities("1.7.10-1");
        byte[] frame = BlueprintPlacementProtocol.encodeCapabilityDeclaration(declared);
        assertEquals(BlueprintPlacementProtocol.KIND_CAPABILITY_DECLARE, BlueprintPlacementProtocol.messageKind(frame));
        assertEquals(declared, BlueprintPlacementProtocol.decodeCapabilityDeclaration(frame));

        // 契约缺失必须原样到达服务端，由协商拒绝，不能在线上被补成某个默认值
        CapabilityManifest bare = declaredCapabilities(null);
        assertEquals(bare, BlueprintPlacementProtocol.decodeCapabilityDeclaration(
            BlueprintPlacementProtocol.encodeCapabilityDeclaration(bare)));
    }

    /** 能力声明帧头：同一帧头与 kind、协议版本、无契约、规则代，随后是内容计数。 */
    private static java.io.DataOutputStream declarationPrefix(java.io.ByteArrayOutputStream bytes, byte[] valid)
        throws IOException {
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        output.write(valid, 0, 6);
        output.writeInt(BlueprintPlacementProtocol.protocolVersion());
        output.writeByte(0);
        output.writeLong(0L);
        return output;
    }

    private static void writeId(java.io.DataOutputStream output, String id) throws IOException {
        byte[] raw = id.getBytes("UTF-8");
        output.writeShort(raw.length);
        output.write(raw);
    }

    /** 条目数超出上限整帧拒绝（其后跟足合法条目，去掉上限检查就会解码成功）；尾随字节、非法标识与重复种类同样拒绝。 */
    @Test
    public void capabilityDeclarationRejectsOversizedAndMalformedFrames() throws Exception {
        byte[] valid = BlueprintPlacementProtocol.encodeCapabilityDeclaration(declaredCapabilities("1.7.10-1"));
        assertThrows(IOException.class,
            () -> BlueprintPlacementProtocol.decodeCapabilityDeclaration(Arrays.copyOf(valid, valid.length + 1)));

        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = declarationPrefix(bytes, valid);
        // 内容条目本身合法、种类都互不相同，只有种类数超限
        int kinds = BlueprintPlacementProtocol.CAPABILITY_MAX_KINDS + 1;
        output.writeInt(1);
        writeId(output, "minecraft:stone");
        output.writeShort(kinds);
        for (int index = 0; index < kinds; index++) {
            writeId(output, "qz_architect:kind_" + index);
        }
        byte[] oversizedFrame = bytes.toByteArray();
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeCapabilityDeclaration(oversizedFrame));

        java.io.ByteArrayOutputStream malformedBytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream malformed = declarationPrefix(malformedBytes, valid);
        malformed.writeInt(1);
        writeId(malformed, "no-namespace");
        malformed.writeShort(0);
        byte[] malformedFrame = malformedBytes.toByteArray();
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeCapabilityDeclaration(malformedFrame));

        java.io.ByteArrayOutputStream repeatedBytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream repeated = declarationPrefix(repeatedBytes, valid);
        repeated.writeInt(1);
        writeId(repeated, "minecraft:stone");
        repeated.writeShort(2);
        writeId(repeated, "qz_architect:resolve");
        writeId(repeated, "qz_architect:resolve");
        byte[] repeatedFrame = repeatedBytes.toByteArray();
        assertThrows("重复的能力种类整帧拒绝，不得静默去重", IOException.class,
            () -> BlueprintPlacementProtocol.decodeCapabilityDeclaration(repeatedFrame));
    }

    /** 旧裁域字节以及提前塞入的方向字段都不属于 P1 的创建帧。 */
    @Test
    public void createAndMoveRejectRemovedLayerParameters() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create());
        int digestAt = frame.length - BlueprintPlacementProtocol.DIGEST_BYTES - Long.BYTES;
        for (byte[] removed : new byte[][] {
            { 1, 1, 0, 0, 0, 2, 0, 0, 0, 5 }, { 1, 1 }
        }) {
            byte[] old = new byte[frame.length + removed.length];
            System.arraycopy(frame, 0, old, 0, digestAt);
            System.arraycopy(removed, 0, old, digestAt, removed.length);
            System.arraycopy(frame, digestAt, old, digestAt + removed.length, frame.length - digestAt);
            assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeCreate(old));
        }
        byte[] move = BlueprintPlacementProtocol.encodeOperation(OperationRequest.move(
            7L, 1, 2, 3));
        byte[] oldMove = Arrays.copyOf(move, move.length + 10);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeOperation(oldMove));
    }

    /** 预算缩减后 S > M 仍是有效读数，终结责任与各材料量不能在网络往返时丢失。 */
    @Test
    public void budgetAndClosingReadoutsRoundTripWithoutClampingSupply() throws Exception {
        java.util.UUID recipient = java.util.UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
        ProjectionReadout.MaterialLine line = new ProjectionReadout.MaterialLine(
            "minecraft:stone", 2, true, 70L, 40L, 17L, 60L, 80L, 30L, 40L);
        ProjectionReadout readout = new ProjectionReadout(
            9L, "owner", ProjectionState.CLOSING, 0, 1, 64, 2, null, OrthogonalTransform.identity(),
            0L, 0L, false, java.util.Collections.singletonList(line), null, null, null,
            true, recipient, 23L);
        byte[] frame = BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(readout), 1L));
        ProjectionReadout decoded = BlueprintPlacementProtocol.decodeView(frame).getProjections().get(0);
        assertTrue(decoded.isBudgetEnabled());
        assertEquals(recipient, decoded.getClosingRecipient());
        assertEquals(23L, decoded.getClosingRequestId());
        ProjectionReadout.MaterialLine material = decoded.getMaterials().get(0);
        assertEquals(70L, material.getRunDemand());
        assertEquals(40L, material.getBufferBalance());
        assertEquals(17L, material.getBudgetPrefix());
        assertEquals(60L, material.getBudgetTotal());
        assertEquals(80L, material.getSuppliedTotal());
        assertEquals(30L, material.getRunMissing());
        assertEquals(40L, material.getClosingOpeningBalance());
        // 终结请求号后只有无运行标志；有接收者却没有有效请求号必须拒收。
        byte[] missingRequest = frame.clone();
        java.nio.ByteBuffer.wrap(missingRequest).putLong(frame.length - 3 - Long.BYTES, 0L);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(missingRequest));
    }

    /** 未提供可信度的需求必须 UNKNOWN；材料负数仍按同一 wire 边界拒绝。 */
    @Test
    public void inactiveReadoutsStayEmptyAndRejectNegativeMaterialCounts() throws Exception {
        ProjectionReadout.MaterialLine line = new ProjectionReadout.MaterialLine("minecraft:stone", 0, false, 3L, 5L);
        ProjectionReadout readout = new ProjectionReadout(
            9L, "owner", ProjectionState.MARKED, 0, 0, 64, 0, null, OrthogonalTransform.identity(),
            0L, 0L, false, java.util.Collections.singletonList(line));
        byte[] frame = BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(readout), 1L));
        ProjectionReadout decoded = BlueprintPlacementProtocol.decodeView(frame).getProjections().get(0);
        assertFalse(decoded.isBudgetEnabled());
        assertEquals(BudgetStatus.UNKNOWN, decoded.getBudgetStatus());
        assertEquals(0L, decoded.getBudgetGeneration());
        assertEquals(0L, decoded.getBudgetScannedPrefix());
        assertEquals(0L, decoded.getBudgetExpectedVolume());
        assertNull(decoded.getClosingRecipient());
        assertEquals(0L, decoded.getClosingRequestId());
        ProjectionReadout.MaterialLine material = decoded.getMaterials().get(0);
        assertEquals(3L, material.getRunDemand());
        assertEquals(5L, material.getHave());
        assertEquals(0L, material.getBudgetPrefix());
        assertEquals(0L, material.getBudgetTotal());
        assertEquals(0L, material.getSuppliedTotal());
        assertEquals(0L, material.getRunMissing());
        assertEquals(0L, material.getClosingOpeningBalance());
        // 无运行、无终结责任时，材料向量后是预算启用/状态、三项进度，以及责任/运行标志。
        int readoutSuffixBytes = 6 + 3 * Long.BYTES;
        for (int field = 0; field < 7; field++) {
            byte[] invalid = frame.clone();
            java.nio.ByteBuffer.wrap(invalid).putLong(frame.length - readoutSuffixBytes - (field + 1) * Long.BYTES, -1L);
            assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(invalid));
        }
        byte[] trailing = Arrays.copyOf(frame, frame.length + 1);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(trailing));
    }

    /** 四态与扫描进度必须穿过真实帧；完整空材料表不能退回 UNKNOWN。 */
    @Test
    public void budgetCompletenessAndProgressRoundTripIncludingEmptyAndFailedBudgets() throws Exception {
        List<ProjectionReadout> rows = Arrays.asList(
            budgetReadout(BudgetStatus.UNKNOWN, 0L, 0L, 0L),
            budgetReadout(BudgetStatus.PARTIAL, 7L, 19L, 101L),
            budgetReadout(BudgetStatus.VALID, 8L, 101L, 101L),
            budgetReadout(BudgetStatus.FAILED, 9L, 0L, 0L),
            budgetReadout(BudgetStatus.FAILED, 10L, 19L, 101L),
            budgetReadout(BudgetStatus.VALID, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE));
        for (ProjectionReadout expected : rows) {
            View decoded = BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
                new View(java.util.Collections.singletonList(expected), 12L)));
            assertEquals(12L, decoded.getRevision());
            ProjectionReadout actual = decoded.getProjections().get(0);
            assertTrue(actual.isBudgetEnabled());
            assertEquals(expected.getBudgetStatus(), actual.getBudgetStatus());
            assertEquals(expected.getBudgetGeneration(), actual.getBudgetGeneration());
            assertEquals(expected.getBudgetScannedPrefix(), actual.getBudgetScannedPrefix());
            assertEquals(expected.getBudgetExpectedVolume(), actual.getBudgetExpectedVolume());
            assertTrue(actual.getMaterials().isEmpty());
        }
    }

    /** 入包必须拒绝未知状态、负数与自相矛盾的完整性，不能把错误状态显示成完整零预算。 */
    @Test
    public void budgetWireRejectsInvalidStatusAndProgress() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeView(new View(java.util.Collections.singletonList(
            budgetReadout(BudgetStatus.PARTIAL, 7L, 19L, 101L)), 1L));
        // 空材料、无责任、无运行：状态后为三个 long，再接责任与运行两个标志。
        // 任务十三在 readout 末尾新增 1 字节 observation presence flag（无摘要也写 0），尾部定位整体多减 1
        int statusAt = frame.length - 4 - 3 * Long.BYTES - 3 - 1;
        byte[] invalidStatus = frame.clone();
        invalidStatus[statusAt] = (byte) 255;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(invalidStatus));
        for (int field = 0; field < 3; field++) {
            byte[] negative = frame.clone();
            java.nio.ByteBuffer.wrap(negative).putLong(statusAt + 1 + field * Long.BYTES, -1L);
            assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(negative));
        }
        byte[] overrun = frame.clone();
        java.nio.ByteBuffer.wrap(overrun).putLong(statusAt + 1 + Long.BYTES, 102L);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(overrun));
        byte[] finishedPartial = frame.clone();
        java.nio.ByteBuffer.wrap(finishedPartial).putLong(statusAt + 1 + Long.BYTES, 101L);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(finishedPartial));
        byte[] prematureValid = frame.clone();
        prematureValid[statusAt] = 2;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(prematureValid));
        byte[] populatedUnknown = frame.clone();
        populatedUnknown[statusAt] = 0;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(populatedUnknown));
        byte[] missingGeneration = frame.clone();
        java.nio.ByteBuffer.wrap(missingGeneration).putLong(statusAt + 1, 0L);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeView(missingGeneration));
    }

    private static ProjectionReadout budgetReadout(BudgetStatus status, long generation, long prefix, long volume) {
        return new ProjectionReadout(9L, "owner", ProjectionState.MARKED, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), 0L, 0L, false,
            java.util.Collections.<ProjectionReadout.MaterialLine>emptyList(), null, null, null,
            true, null, 0L, status, generation, prefix, volume);
    }

    /** 同一退款账读数必须经 realtime、可靠视图与终态回执原样到达，不能只改一条 codec。 */
    @Test
    public void refundCountersRoundTripAcrossObservationChannels() throws Exception {
        RunIdentity identity = new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 3L);
        RunCounters counters = new RunCounters(8L, 5L, 3L, 3L, 5L);
        RunSnapshot run = new RunSnapshot(identity, RunPhase.INSTALLING, ProgressStage.APPLY,
            0L, 5L, 8L, RunWait.NONE, 0L, counters, ResultDetail.none(), 1L);
        byte[] progress = BlueprintPlacementProtocol.encodeProgressPayload(run);
        assertTrue(progress.length <= BlueprintPlacementProtocol.PROGRESS_PAYLOAD_MAX_BYTES);
        RunCounters realtime = BlueprintPlacementProtocol.decodeProgressPayload(progress).getCounters();
        ProjectionReadout readout = new ProjectionReadout(
            9L, "owner", ProjectionState.BUILDING, 0, 0, 64, 0, null, OrthogonalTransform.identity(),
            5L, 8L, false, java.util.Collections.<ProjectionReadout.MaterialLine>emptyList(), run);
        RunCounters reliable = BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.singletonList(readout), 1L))).getProjections().get(0).getRun().getCounters();
        RunOutcome outcome = new RunOutcome(identity, RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), counters);
        RunCounters terminal = receiptOf(Receipt.settled(Operation.BUILD, 9L, outcome, 2L)).getOutcome().getCounters();
        for (RunCounters decoded : Arrays.asList(realtime, reliable, terminal)) {
            assertEquals(8L, decoded.getCharged());
            assertEquals(5L, decoded.getPlaced());
            assertEquals(3L, decoded.getLost());
            assertEquals(3L, decoded.getRefunded());
            assertEquals(5L, decoded.getNetConsumed());
        }
        assertEquals(0L, new RunCounters(8L, 5L, 3L).getRefunded());
        assertEquals(0L, new RunCounters(8L, 5L, 3L).getNetConsumed());
        // realtime 尾部为两项警告聚合；紧前方是退款和净消费，负数一律拒绝。
        for (int field = 0; field < 3; field++) {
            byte[] invalid = progress.clone();
            java.nio.ByteBuffer.wrap(invalid).putLong(progress.length - (field + 3) * Long.BYTES, -1L);
            assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(invalid));
        }
    }

    /** 两种来源请求、拒绝帧和在途身份都显式携带模式，不从请求号推导。 */
    @Test
    public void supplyModesRoundTripAndCannotMasqueradeAsBuild() throws Exception {
        for (SupplyMode mode : SupplyMode.values()) {
            OperationRequest request = roundTrip(OperationRequest.supply(7L, 83L, mode));
            assertEquals(Operation.FILL, request.getOperation());
            assertEquals(mode, request.getSupplyMode());
            assertEquals(83L, request.getRequestId());
            Receipt rejected = receiptOf(new Receipt(Operation.FILL, Status.OWNER_ONLY, 7L, 83L,
                ResultDetail.none(), null, null, true, 0L, mode));
            assertEquals(mode, rejected.getSupplyMode());
            assertEquals(83L, rejected.getRequestId());
            RunIdentity id = new RunIdentity(EPOCH, 7L, Operation.FILL.getCode(), 4L, mode);
            RunCounters transferred = new RunCounters(0L, 0L, 0L, 0L, 0L, 30L);
            RunSnapshot run = new RunSnapshot(id, RunPhase.PREPARING, null, -1L,
                0L, 0L, RunWait.NONE, 0L, transferred, ResultDetail.none(), 2L);
            RunSnapshot decoded = BlueprintPlacementProtocol.decodeProgressPayload(
                BlueprintPlacementProtocol.encodeProgressPayload(run));
            assertTrue(id.sameRun(decoded.getIdentity()));
            assertEquals(30L, decoded.getCounters().getSupplied());
            RunOutcome done = new RunOutcome(id, RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), transferred);
            Receipt terminal = receiptOf(new Receipt(Operation.FILL, done.getStatus(), 7L, 83L,
                done.getDetail(), id, done, true, 3L, mode));
            assertEquals(30L, terminal.getOutcome().getCounters().getSupplied());
            assertEquals(mode, terminal.getSupplyMode());
        }
        byte[] invalidMode = BlueprintPlacementProtocol.encodeOperation(
            OperationRequest.supply(7L, 83L, SupplyMode.NORMAL));
        invalidMode[invalidMode.length - 1] = (byte) 255;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeOperation(invalidMode));
        assertThrows(IllegalArgumentException.class,
            () -> new RunIdentity(EPOCH, 7L, Operation.FILL.getCode(), 4L));
        assertThrows(IllegalArgumentException.class,
            () -> new RunIdentity(EPOCH, 7L, Operation.BUILD.getCode(), 4L, SupplyMode.NORMAL));
        assertFalse(new RunIdentity(EPOCH, 7L, Operation.FILL.getCode(), 4L, SupplyMode.NORMAL).sameRun(
            new RunIdentity(EPOCH, 7L, Operation.FILL.getCode(), 4L, SupplyMode.REPLENISH)));
    }

    /** 一份查询同时恢复 BUILD、等待的 NORMAL 和已完成的 REPLENISH，未知 D 不冒充零缺口。 */
    @Test
    public void viewCarriesBuildAndBothSupplyLifecycles() throws Exception {
        RunIdentity build = new RunIdentity(EPOCH, 9L, Operation.BUILD.getCode(), 1L);
        RunIdentity normal = new RunIdentity(EPOCH, 9L, Operation.FILL.getCode(), 2L, SupplyMode.NORMAL);
        RunIdentity replenish = new RunIdentity(EPOCH, 9L, Operation.FILL.getCode(), 3L, SupplyMode.REPLENISH);
        SupplySnapshot pending = new SupplySnapshot(SupplyMode.NORMAL, 31L, normal, null, null);
        RunOutcome outcome = new RunOutcome(replenish, RunPhase.DONE, Status.SUCCESS, ResultDetail.none(),
            new RunCounters(0L, 0L, 0L, 0L, 0L, 30L));
        SupplySnapshot done = new SupplySnapshot(SupplyMode.REPLENISH, 32L, replenish, null, outcome);
        for (DemandStatus demand : DemandStatus.values()) {
            ProjectionReadout row = new ProjectionReadout(9L, "owner", ProjectionState.BUILDING,
                0, 0, 64, 0, null, OrthogonalTransform.identity(), 0L, 0L, false,
                java.util.Collections.singletonList(new ProjectionReadout.MaterialLine(
                    "minecraft:stone", 0, false, 70L, 40L, 80L, 80L, 80L, 30L, 0L)),
                null, null, build, true, null, 0L, BudgetStatus.VALID, 1L, 80L, 80L,
                demand, Arrays.asList(pending, done));
            ProjectionReadout decoded = BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
                new View(java.util.Collections.singletonList(row), 4L))).getProjections().get(0);
            assertTrue(build.sameRun(decoded.getIdentity()));
            assertEquals(demand, decoded.getDemandStatus());
            assertEquals(2, decoded.getSupplies().size());
            assertNull(decoded.getSupplies().get(0).getRun());
            assertTrue(normal.sameRun(decoded.getSupplies().get(0).getIdentity()));
            assertEquals(30L, decoded.getSupplies().get(1).getOutcome().getCounters().getSupplied());
            assertEquals(70L, decoded.getMaterials().get(0).getRunDemand());
            assertEquals(30L, decoded.getMaterials().get(0).getRunMissing());
        }
        assertThrows(IllegalArgumentException.class, () -> new SupplySnapshot(
            SupplyMode.NORMAL, 31L, normal, null, outcome));
        assertThrows(IllegalArgumentException.class, () -> new Receipt(Operation.FILL, Status.SUCCESS, 9L, 31L,
            ResultDetail.none(), normal, null, false, 1L, SupplyMode.REPLENISH));
    }

    // ------------------------------------------------------------------ 工具

    private static OperationRequest roundTrip(OperationRequest request) throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeOperation(request);
        assertEquals(BlueprintPlacementProtocol.KIND_PROJECTION_OPERATION, BlueprintPlacementProtocol.messageKind(frame));
        return BlueprintPlacementProtocol.decodeOperation(frame);
    }

    private static CreateIntent intent(long totalBytes) {
        return new CreateIntent(
            42L, -1, 10, 64, -20, true, PlacementMode.SKIP_UNPLACEABLE,
            OrthogonalTransform.quarterTurnY(), DIGEST.clone(), totalBytes, 1L, 1, HEADER);
    }

    private static CreateIntent create() {
        return new CreateIntent(
            42L, -1, 10, 64, -20, true, PlacementMode.SKIP_UNPLACEABLE,
            OrthogonalTransform.quarterTurnY(), DIGEST.clone(), QZBP.length, 2L, 2, HEADER);
    }

    /**
     * 手工拼一帧创建帧，只写到计划字段为止：decode 的值域检查必须先于头部字节分配与后续读取，
     * 坏字段当场拒绝，不靠尾随字节检查兜底。
     */
    private static byte[] craftedCreate(long cellCount, int cellsPerShard, int headerLength) throws IOException {
        return craftedCreate(QZBP.length, cellCount, cellsPerShard, headerLength);
    }

    /** 同上，但声明总长也由调用方给定：用于"短帧声明巨额总长与头部"这一分配放大场景。 */
    private static byte[] craftedCreate(long totalBytes, long cellCount, int cellsPerShard, int headerLength)
        throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        output.writeInt(0x515A504C);
        output.writeByte(0);
        output.writeByte(BlueprintPlacementProtocol.KIND_PROJECTION_CREATE);
        output.writeLong(42L);
        output.writeInt(-1);
        output.writeInt(10);
        output.writeInt(64);
        output.writeInt(-20);
        output.writeByte(1);
        output.writeByte(PlacementMode.SKIP_UNPLACEABLE.getCode());
        output.write(OrthogonalTransform.quarterTurnY().toByteArray());
        output.write(DIGEST);
        output.writeLong(totalBytes);
        output.writeLong(cellCount);
        output.writeInt(cellsPerShard);
        output.writeInt(headerLength);
        output.flush();
        return bytes.toByteArray();
    }

    /** 手工拼一帧"头部字节真的存在"的创建帧：用于验证头部可信上限。 */
    private static byte[] createWithHeader(int headerLength) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        output.writeInt(0x515A504C);
        output.writeByte(0);
        output.writeByte(BlueprintPlacementProtocol.KIND_PROJECTION_CREATE);
        output.writeLong(42L);
        output.writeInt(-1);
        output.writeInt(10);
        output.writeInt(64);
        output.writeInt(-20);
        output.writeByte(1);
        output.writeByte(PlacementMode.SKIP_UNPLACEABLE.getCode());
        output.write(OrthogonalTransform.quarterTurnY().toByteArray());
        output.write(DIGEST);
        output.writeLong(2L * headerLength); // 声明总长远大于头部：值域检查放行，只有可信上限能挡
        output.writeLong(1L);
        output.writeInt(1);
        output.writeInt(headerLength);
        output.write(new byte[headerLength]);
        output.writeByte(0); // LayerOrder：轴 0
        output.writeByte(0); // 升序
        output.flush();
        return bytes.toByteArray();
    }

    private static byte[] digest() {
        byte[] bytes = new byte[BlueprintPlacementProtocol.DIGEST_BYTES];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i + 1);
        }
        return bytes;
    }
}
