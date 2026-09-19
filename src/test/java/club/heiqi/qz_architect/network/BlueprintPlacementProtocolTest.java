package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerSpan;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.OperationRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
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

    // ------------------------------------------------------------------ 版本

    /**
     * <b>未发布 ⇒ 版本常量保持 0</b>（用户 2026-09-18 裁定，已写入 AGENTS.md）。
     *
     * <p>断言方式取帧里的版本字节而不是读私有常量：这样它同时证明"版本真的在线上帧里"，
     * 而不是只证明某个字段等于 0。</p>
     */
    @Test
    public void versionByteStaysZeroBeforeRelease() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create(null));
        assertEquals("帧头第 5 字节是版本", 0, frame[4] & 0xFF);
    }

    // ------------------------------------------------------------------ 创建

    /** 创建请求往返：蓝图字节、锚点、模式、姿态、层规格都要逐字回来。 */
    @Test
    public void createRoundTrips() throws Exception {
        CreateRequest request = create(new LayerSpan(1, 2, 5));
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(request);

        assertEquals(
            BlueprintPlacementProtocol.KIND_PROJECTION_CREATE,
            BlueprintPlacementProtocol.messageKind(frame));
        CreateRequest decoded = BlueprintPlacementProtocol.decodeCreate(frame);
        assertEquals(42L, decoded.getRequestId());
        assertEquals(-1, decoded.getDimension());
        assertEquals(10, decoded.getOriginX());
        assertEquals(64, decoded.getOriginY());
        assertEquals(-20, decoded.getOriginZ());
        assertTrue(decoded.isForce());
        assertEquals(PlacementMode.SKIP_UNPLACEABLE, decoded.getMode());
        assertEquals(OrthogonalTransform.quarterTurnY(), decoded.getTransform());
        assertEquals(new LayerSpan(1, 2, 5), decoded.getLayer());
        assertArrayEquals(QZBP, decoded.getQzbp());
    }

    /** 未指定层规格必须解成 null（"满域"与"层 0..0"是两回事）。 */
    @Test
    public void createWithoutLayerDecodesToNullLayer() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create(null));
        assertNull(BlueprintPlacementProtocol.decodeCreate(frame).getLayer());
    }

    /** 层规格自身拒绝非法区间：轴必须 0..2、起点非负、终点不小于起点。 */
    @Test
    public void layerSpanRejectsInvalidRanges() {
        assertThrows(IllegalArgumentException.class, () -> new LayerSpan(3, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new LayerSpan(0, 5, 4));
        assertThrows(IllegalArgumentException.class, () -> new LayerSpan(0, -1, 4));
        assertEquals(new LayerSpan(2, 0, 0), new LayerSpan(2, 0, 0));
    }

    /** 创建请求的 requestId 必须为正：0 是"没有请求"的哨兵，不能与真实请求混淆。 */
    @Test
    public void createRejectsNonPositiveRequestId() {
        assertThrows(IllegalArgumentException.class, ()
            -> new CreateRequest(0L, 0, 0, 0, 0, false, PlacementMode.STRICT,
                OrthogonalTransform.identity(), null, QZBP));
    }

    // ------------------------------------------------------------------ 操作

    /** 五个操作码逐一往返；参数按操作码取用，不共用一个"万能参数块"。 */
    @Test
    public void everyOperationRoundTrips() throws Exception {
        assertEquals(
            Operation.CANCEL,
            roundTrip(OperationRequest.of(7L, Operation.CANCEL)).getOperation());
        assertEquals(
            Operation.REMOVE,
            roundTrip(OperationRequest.of(7L, Operation.REMOVE)).getOperation());
        assertEquals(
            Operation.REEDIT,
            roundTrip(OperationRequest.of(7L, Operation.REEDIT)).getOperation());

        OperationRequest fill = roundTrip(OperationRequest.fill(7L, 1234L));
        assertEquals(Operation.FILL, fill.getOperation());
        assertEquals(7L, fill.getProjectionId());
        assertEquals(1234L, fill.getBatchId());

        OperationRequest move = roundTrip(OperationRequest.move(
            7L, 1, 2, 3, OrthogonalTransform.quarterTurnX(), new LayerSpan(0, 1, 1)));
        assertEquals(Operation.MOVE, move.getOperation());
        assertEquals(1, move.getOriginX());
        assertEquals(2, move.getOriginY());
        assertEquals(3, move.getOriginZ());
        assertEquals(OrthogonalTransform.quarterTurnX(), move.getTransform());
        assertEquals(new LayerSpan(0, 1, 1), move.getLayer());
    }

    /** FILL 的批次号必须为正：0 表示"没有批次"，幂等键会因此退化成"投影 id 单键"。 */
    @Test
    public void fillRequiresAPositiveBatchId() {
        assertThrows(IllegalArgumentException.class, () -> OperationRequest.fill(7L, 0L));
    }

    /** CREATE 不是投影操作：客户端不能把它塞进操作帧（创建走独立的 kind）。 */
    @Test
    public void createCannotBeSentAsAnOperation() {
        assertThrows(IllegalArgumentException.class, () -> OperationRequest.of(7L, Operation.CREATE));
    }

    /** 投影 id 必须为正。 */
    @Test
    public void operationRejectsNonPositiveProjectionId() {
        assertThrows(IllegalArgumentException.class, () -> OperationRequest.of(0L, Operation.CANCEL));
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
            Receipt.operated(Operation.FILL, Status.SUCCESS, 9L)).isSettled());
        assertTrue("填充的终态回执必须标记为终态", receiptOf(
            Receipt.settled(Operation.FILL, Status.NOT_ENOUGH_ITEMS, 9L, ResultDetail.none())).isSettled());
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
            new Receipt(Operation.FILL, Status.CONFLICT, 5L, 0L, ResultDetail.position(-1, 64, -20))));

        assertEquals(ResultDetail.Kind.POSITION, decoded.getDetail().getKind());
        assertEquals(-1, decoded.getDetail().getX());
        assertEquals(64, decoded.getDetail().getY());
        assertEquals(-20, decoded.getDetail().getZ());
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
        assertEquals(2, Operation.CANCEL.getCode());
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
            12L, "tester", ProjectionState.BUILDING, 0, 10, 64, -20, OrthogonalTransform.identity(),
                new LayerSpan(1, 2, 5), 128L, 4096L, true, materials)));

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
        // layer 的**非空取值**必须往返：第 58 路变异 M5d 实测，解码消费了字节却传 null 也能全绿
        //（原先这条用例只用 layer=null，非空取值没有任何防线）。
        assertEquals(new LayerSpan(1, 2, 5), readout.getLayer());
        assertEquals(128L, readout.getDone());
        assertEquals(4096L, readout.getTotal());
        assertTrue(readout.isTruncated());
        assertEquals(2, readout.getMaterials().size());
        assertEquals("minecraft:chest", readout.getMaterials().get(1).getName());
        assertEquals(3, readout.getMaterials().get(1).getDamage());
        assertTrue(readout.getMaterials().get(1).isNbtMatched());
        assertEquals(0L, readout.getMaterials().get(1).getHave());
    }

    /** 空视图是合法状态（服务端还没被标记任何投影），必须能往返。 */
    @Test
    public void emptyViewRoundTrips() throws Exception {
        View decoded = BlueprintPlacementProtocol.decodeView(
            BlueprintPlacementProtocol.encodeView(new View(java.util.Collections.<ProjectionReadout>emptyList())));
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
            1L, "tester", ProjectionState.MARKED, 0, 0, 0, 0, OrthogonalTransform.identity(), null,
                0L, 0L, false, materials)));
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.encodeView(view));
    }

    // ------------------------------------------------------------------ 进度

    /**
     * 进度载荷<b>不含帧头</b>、长度固定。
     *
     * <p>它走 realtime 通道：可丢弃、要新鲜度，因此不能带可靠通道那套头部；固定长度让接收侧
     * 一眼能判出损坏帧。</p>
     */
    @Test
    public void progressPayloadIsFixedSizeAndHeaderless() throws Exception {
        byte[] payload = BlueprintPlacementProtocol.encodeProgressPayload(new Progress(9L, 512L, 4096L));
        assertEquals(BlueprintPlacementProtocol.PROGRESS_PAYLOAD_BYTES, payload.length);
        assertEquals(24, payload.length);

        Progress decoded = BlueprintPlacementProtocol.decodeProgressPayload(payload);
        assertEquals(9L, decoded.getProjectionId());
        assertEquals(512L, decoded.getDone());
        assertEquals(4096L, decoded.getTotal());
    }

    /** 长度不符的进度载荷必须拒绝（它没有帧头，长度是唯一的自描述）。 */
    @Test
    public void progressPayloadRejectsWrongLength() {
        assertThrows(IOException.class, ()
            -> BlueprintPlacementProtocol.decodeProgressPayload(new byte[BlueprintPlacementProtocol.PROGRESS_PAYLOAD_BYTES - 1]));
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(null));
    }

    // ------------------------------------------------------------------ 帧校验

    /** 尾随字节必须拒绝：多出来的字节意味着两端对"这一帧有多长"理解不一致。 */
    @Test
    public void trailingBytesAreRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create(null));
        byte[] padded = new byte[frame.length + 1];
        System.arraycopy(frame, 0, padded, 0, frame.length);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeCreate(padded));
    }

    /** 魔数不符必须拒绝。 */
    @Test
    public void wrongMagicIsRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create(null));
        frame[0] = 0;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(frame));
    }

    /** 版本不符必须拒绝：未发布的"直接推翻"策略要求两端严格同版本，不做兼容分派。 */
    @Test
    public void wrongVersionIsRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create(null));
        frame[4] = 1;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(frame));
    }

    /** kind 不在白名单里必须拒绝。 */
    @Test
    public void unknownKindIsRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeCreate(create(null));
        frame[5] = 99;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(frame));
        assertTrue(!BlueprintPlacementProtocol.isKnownKind(99));
        assertTrue(BlueprintPlacementProtocol.isKnownKind(BlueprintPlacementProtocol.KIND_PROJECTION_VIEW));
    }

    /** kind 与解码方法不匹配必须拒绝（拿视图帧去解创建请求）。 */
    @Test
    public void mismatchedKindIsRejected() throws Exception {
        byte[] viewFrame = BlueprintPlacementProtocol.encodeView(
            new View(java.util.Collections.<ProjectionReadout>emptyList()));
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

    // ------------------------------------------------------------------ 工具

    private static OperationRequest roundTrip(OperationRequest request) throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeOperation(request);
        assertEquals(BlueprintPlacementProtocol.KIND_PROJECTION_OPERATION, BlueprintPlacementProtocol.messageKind(frame));
        return BlueprintPlacementProtocol.decodeOperation(frame);
    }

    private static CreateRequest create(LayerSpan layer) {
        return new CreateRequest(
            42L, -1, 10, 64, -20, true, PlacementMode.SKIP_UNPLACEABLE,
            OrthogonalTransform.quarterTurnY(), layer, QZBP.clone());
    }
}
