package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.FailureReply;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyStage;

public class BlueprintCaptureProtocolTest {

    /**
     * 供给进度载荷必须原样往返（批次 157b 的 HUD 读数通道）。
     *
     * <p>这是「已加载 / 未加载 / 正在加载 / 总数 + 已生成 + 已读格数 + 阶段」到玩家眼前的唯一通道：
     * 字段错位在屏上只表现为数字有点怪，玩家不会报 bug——所以这里逐字段断言，并且断言<b>长度随阶段名
     * 变化</b>（载荷是变长的，写死长度就会在换阶段名时静默截断）。</p>
     */
    @Test
    public void supplyProgressRoundTripsEveryReadout() throws Exception {
        SupplyProgress progress =
            new SupplyProgress(7L, SupplyStage.GENERATING, 40L, 12L, 3L, 25L, 5L, 32L, 64L);
        byte[] payload = BlueprintCaptureProtocol.encodeProgressPayload(progress);
        assertEquals("载荷 = 8 字节 requestId + 4 字节名长 + 名 + 7×8 字节读数",
            8 + 4 + SupplyStage.GENERATING.name().length() + 56, payload.length);

        SupplyProgress decoded = BlueprintCaptureProtocol.decodeProgressPayload(payload);
        assertEquals(7L, decoded.getRequestId());
        assertEquals(SupplyStage.GENERATING, decoded.getStage());
        assertEquals(40L, decoded.getTotal());
        assertEquals(12L, decoded.getReady());
        assertEquals(3L, decoded.getLoading());
        assertEquals(25L, decoded.getWaiting());
        assertEquals(5L, decoded.getGeneratedChunks());
        assertEquals(32L, decoded.getCellsDone());
        assertEquals(64L, decoded.getCellsTotal());

        SupplyProgress reading = BlueprintCaptureProtocol.decodeProgressPayload(
            BlueprintCaptureProtocol.encodeProgressPayload(
                new SupplyProgress(1L, SupplyStage.READING_EXISTING, 1L, 0L, 0L, 1L, 0L, 0L, 1L)));
        assertEquals(SupplyStage.READING_EXISTING, reading.getStage());
        assertTrue("阶段名长度不同 ⇒ 载荷长度必须不同（写死长度会静默截断）",
            payload.length != BlueprintCaptureProtocol.encodeProgressPayload(reading).length);
    }

    /** 阶段名按名字上 wire：新增阶段时旧客户端必须解析失败，而不是把它猜成某一个已知阶段。 */
    @Test
    public void supplyStageRejectsUnknownWireValues() {
        assertThrows(IOException.class, () -> SupplyStage.fromWire("NOT_A_STAGE"));
        assertThrows(IOException.class, () -> SupplyStage.fromWire(null));
    }

    /** 畸形载荷必须响亮拒绝：截断、尾随字节、未知阶段名都不能被当成一次有效读数画到 HUD 上。 */
    @Test
    public void supplyProgressRejectsMalformedPayloads() throws Exception {
        byte[] payload = BlueprintCaptureProtocol.encodeProgressPayload(
            new SupplyProgress(1L, SupplyStage.READING_EXISTING, 4L, 0L, 0L, 4L, 0L, 0L, 4L));
        byte[] truncated = Arrays.copyOf(payload, payload.length - 1);
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeProgressPayload(null));
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeProgressPayload(truncated));

        byte[] trailing = Arrays.copyOf(payload, payload.length + 1);
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeProgressPayload(trailing));

        byte[] renamed = renameStage(payload, "NOT_A_STAGE");
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeProgressPayload(renamed));
    }

    /**
     * 编码器对 null 的契约必须与解码器对称：两边都给 {@code IOException}。
     *
     * <p>第 79 路 F79-6 实测：本方法原先抛未检查的 {@code NullPointerException}，而
     * {@code decodeProgressPayload(null)} 抛 {@code IOException}——同一对入口对同一种坏输入给出两种异常
     * 类型，调用方按 javadoc 写 catch 就会漏掉一个。这是 F78-12 在解码侧修过、编码侧没修的同类不对称。</p>
     */
    @Test
    public void encoderRejectsNullWithTheSameExceptionTypeAsTheDecoder() {
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.encodeProgressPayload(null));
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeProgressPayload(null));
    }

    /**
     * 读数<b>当前</b>只校验非负、不设上界——本条把这条<b>已知现状</b>钉住，而不是宣布它是正确行为。
     *
     * <p>第 79 路 F79-5 实测：七个读数全填 {@code Long.MAX_VALUE} 会被当成有效载荷接受（随后
     * {@code CaptureSupplyReadout} 会算出并画出一个 16 位数的「预计剩余」）。当时判定为可选的
     * <b>理由</b>是：契约只承诺拒绝畸形、不承诺拒绝荒谬；合理量级由选定决定（世界边界 ±30M 格对应
     * 约 1.4×10^13 个区块列），协议层再设一个上界就是第二份真源；而能发这种载荷的只有本模组自己的
     * 服务端。</p>
     *
     * <p><b>这条用例的名字与断言都要按「现状」读</b>：将来若要加上界（例如把读数与 {@code total} 做
     * 交叉校验），改这里的断言是对的，<b>不需要</b>为了保持本用例通过而放弃上界。</p>
     */
    @Test
    public void readoutsCurrentlyHaveNoUpperBound() throws Exception {
        long max = Long.MAX_VALUE;
        SupplyProgress absurd = new SupplyProgress(1L, SupplyStage.GENERATING, max, max, 0L, 0L, max, max, max);
        SupplyProgress decoded = BlueprintCaptureProtocol.decodeProgressPayload(
            BlueprintCaptureProtocol.encodeProgressPayload(absurd));
        assertEquals("现状：非负即合法，不设上界（要加上界时请连本条一起改，别反过来迁就它）",
            max, decoded.getTotal());
    }

    /** 负读数必须被构造器拒绝：它们是「记账出错」的信号，不该被当成一次有效进度发出去。 */
    @Test
    public void supplyProgressRejectsNegativeCountersAndMissingStage() {
        assertThrows(IllegalArgumentException.class, () -> new SupplyProgress(
            1L, SupplyStage.GENERATING, 4L, -1L, 0L, 4L, 0L, 0L, 4L));
        assertThrows(IllegalArgumentException.class, () -> new SupplyProgress(
            1L, null, 4L, 0L, 0L, 4L, 0L, 0L, 4L));
    }

    /**
     * 把载荷里的阶段名换成另一个名字（只用于畸形帧用例）。
     *
     * <p>重新拼一遍而不是改字节：阶段名带长度前缀，改字节长度就得改前缀，直接重建更不容易写错。</p>
     */
    private static byte[] renameStage(byte[] payload, String name) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        java.io.DataInputStream input = new java.io.DataInputStream(new java.io.ByteArrayInputStream(payload));
        output.writeLong(input.readLong());
        int nameLength = input.readInt();
        byte[] nameBytes = name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        output.writeInt(nameBytes.length);
        output.write(nameBytes);
        byte[] rest = new byte[payload.length - 12 - nameLength];
        input.readFully(rest);
        output.write(rest);
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * 失败回执的 wire 形态（批次 157）：无位置时就是状态名，有位置时是「状态名 + 三个整数」。
     *
     * <p>这是玩家能看到「是哪一块出的问题」的<b>唯一通道</b>——回执正文写错，客户端就只剩通用兜底
     * 文案，实机那次「只能翻日志才知道是 CHUNK_UNLOADED」会原样复发。</p>
     */
    @Test
    public void failureReplyRoundTripsWithAndWithoutPosition() throws Exception {
        assertEquals("CHUNK_READ_FAILED",
            BlueprintCaptureProtocol.encodeFailure(Status.CHUNK_READ_FAILED, ResultDetail.none()));

        FailureReply plain = BlueprintCaptureProtocol.decodeFailure("CHUNK_READ_FAILED");
        assertEquals(Status.CHUNK_READ_FAILED, plain.getStatus());
        assertEquals(ResultDetail.Kind.NONE, plain.getDetail().getKind());

        assertEquals("CHUNK_LOAD_TIMEOUT 1200 64 -340",
            BlueprintCaptureProtocol.encodeFailure(
                Status.CHUNK_LOAD_TIMEOUT, ResultDetail.position(1200, 64, -340)));

        FailureReply positioned = BlueprintCaptureProtocol.decodeFailure("CHUNK_LOAD_TIMEOUT 1200 64 -340");
        assertEquals(Status.CHUNK_LOAD_TIMEOUT, positioned.getStatus());
        assertEquals(ResultDetail.Kind.POSITION, positioned.getDetail().getKind());
        assertEquals(1200, positioned.getDetail().getX());
        assertEquals(64, positioned.getDetail().getY());
        assertEquals(-340, positioned.getDetail().getZ());
    }

    /** 畸形正文必须响亮拒绝：宁可收成网络失败，也不要把半截坐标当成有效位置显示给玩家。 */
    @Test
    public void failureReplyRejectsMalformedBodies() {
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeFailure(null));
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeFailure("   "));
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeFailure("NOT_A_STATUS"));
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeFailure("CHUNK_READ_FAILED 1 2"));
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeFailure("CHUNK_READ_FAILED 1 2 3 4"));
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeFailure("CHUNK_READ_FAILED a b c"));
    }

    /**
     * 每个失败码都必须有网络错误码。
     *
     * <p>第 78 路 F78-7 实测：把四个新码的映射全改成 200，全仓 643 例零反应——而漏一个码会在回执组装时
     * 抛 {@code IllegalArgumentException}，把一次本可读懂的拒绝变成服务端内部错误。</p>
     */
    @Test
    public void everyFailureStatusHasANetworkErrorCode() {
        Map<Status, Integer> expected = new EnumMap<Status, Integer>(Status.class);
        expected.put(Status.INVALID_REQUEST, Integer.valueOf(400));
        expected.put(Status.OWNER_ONLY, Integer.valueOf(403));
        expected.put(Status.WORLD_CHANGED, Integer.valueOf(409));
        expected.put(Status.CHUNK_UNLOADED, Integer.valueOf(409));
        expected.put(Status.CHUNK_LOAD_TIMEOUT, Integer.valueOf(409));
        expected.put(Status.CHUNK_READ_FAILED, Integer.valueOf(409));
        expected.put(Status.CHUNK_BUDGET_EXCEEDED, Integer.valueOf(409));
        expected.put(Status.CAPTURE_FAILED, Integer.valueOf(500));
        expected.put(Status.NETWORK_FAILED, Integer.valueOf(500));

        // 遍历而非逐条硬列：第 79 路 M16 实测——给 Status 加第 10 个成员后整树编译通过、661 例全绿，
        // 而新码会在回执组装时落进 default 抛 IAE，把一次本可读懂的拒绝变成服务端内部错误。
        for (Status status : Status.values()) {
            if (status == Status.SUCCESS) {
                assertThrows("SUCCESS 不是失败码，不得有网络错误码",
                    IllegalArgumentException.class, () -> BlueprintCaptureProtocol.errorCode(Status.SUCCESS));
                continue;
            }
            assertTrue("新增失败码 " + status + " 必须在映射表里表态", expected.containsKey(status));
            assertEquals("状态码 " + status + " 的网络错误码与声明不符",
                expected.get(status).intValue(), BlueprintCaptureProtocol.errorCode(status));
        }
        assertEquals("映射表不得留下已删除状态码的陈旧条目",
            Status.values().length - 1, expected.size());
    }

    /** SUCCESS 不能当失败回执：它没有失败语义，编码出来会让客户端把成功读成失败。 */
    @Test
    public void successIsNeverEncodedAsAFailureReply() {
        assertThrows(IllegalArgumentException.class,
            () -> BlueprintCaptureProtocol.encodeFailure(Status.SUCCESS, ResultDetail.none()));
    }

    @Test
    public void requestRoundTripsAllAuthorityAndIdentityFields() throws Exception {
        Request decoded = BlueprintCaptureProtocol.decodeRequest(BlueprintCaptureProtocol.encodeRequest(new Request(
            7L,
            -1,
            -30,
            4,
            -20,
            50,
            200,
            70,
            "qz_architect:capture/test",
            "Capture test",
            5L,
            2L,
            3L)));

        assertEquals(7L, decoded.getRequestId());
        assertEquals(-1, decoded.getDimension());
        assertEquals(-30, decoded.getMinX());
        assertEquals(4, decoded.getMinY());
        assertEquals(-20, decoded.getMinZ());
        assertEquals(50, decoded.getMaxX());
        assertEquals(200, decoded.getMaxY());
        assertEquals(70, decoded.getMaxZ());
        assertEquals("qz_architect:capture/test", decoded.getBlueprintId());
        assertEquals("Capture test", decoded.getBlueprintName());
        assertEquals("原点必须原样往返", 5L, decoded.getOriginX());
        assertEquals(2L, decoded.getOriginY());
        assertEquals(3L, decoded.getOriginZ());
    }

    @Test
    public void decoderRejectsTrailingBytesAndReversedBounds() throws Exception {
        byte[] encoded = BlueprintCaptureProtocol.encodeRequest(new Request(
            1L, 0, 0, 0, 0, 1, 1, 1, "qz_architect:capture/test", "Capture", 0L, 0L, 0L));
        byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);

        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeRequest(trailing));
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 2, 0, 0, 1, 1, 1, "qz_architect:capture/test", "Capture", 0L, 0L, 0L));
        assertThrows("原点越出选区必须当场拒绝", IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, 1, 1, 1, "qz_architect:capture/test", "Capture", 2L, 0L, 0L));
    }

    @Test
    public void statusRejectsUnknownWireValues() {
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.Status.fromWire("NOT_A_STATUS"));
    }

    /**
     * <b>捕获元数据 v2 的往返与版本自洽</b>（第 70 路 R70-I2）：元数据是本区间唯一的 wire 变更（回执带
     * 服务端生成的蓝图 id，下载改按 id 进行），此前连 encode → decode 的自洽对拍都没有——encode 不写 id
     * 或 decode 把 id 读成常量时，真实链路上所有回执当场坏掉，而仓内用例全绿。
     */
    @Test
    public void captureMetadataRoundTripsTheBlueprintIdAndVersion() throws Exception {
        byte[] digest = new byte[32];
        for (int index = 0; index < digest.length; index++) {
            digest[index] = (byte) (index * 7 + 1);
        }
        byte[] header = new byte[] { 0x51, 0x5A, 0x42, 0x50, 1, 2, 3, 4 };
        byte[] frame = BlueprintCaptureProtocol.encodeMetadata(
            new BlueprintCaptureProtocol.CaptureMetadata(77L, "bp-往返-中文-123", 3, digest, header));

        assertEquals("元数据帧版本必须与解码端一致", 2, frame[4]);
        BlueprintCaptureProtocol.CaptureMetadata decoded = BlueprintCaptureProtocol.decodeMetadata(frame);
        assertEquals(77L, decoded.getRequestId());
        assertEquals("蓝图 id 必须原样往返（下载与续传的身份）", "bp-往返-中文-123", decoded.getBlueprintId());
        assertEquals(3, decoded.getShardCount());
        assertArrayEquals(digest, decoded.getDigest());
        assertArrayEquals(header, decoded.getHeaderBytes());

        byte[] trailing = Arrays.copyOf(frame, frame.length + 1);
        assertThrows("尾随字节必须拒绝", IOException.class,
            () -> BlueprintCaptureProtocol.decodeMetadata(trailing));
        byte[] oldVersion = frame.clone();
        oldVersion[4] = 1;
        assertThrows("版本不符必须拒绝（v1 元数据没有蓝图 id）", IOException.class,
            () -> BlueprintCaptureProtocol.decodeMetadata(oldVersion));
    }

    @Test
    public void requestRejectsInvalidContentIdsAndMalformedUnicode() {
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, 0, 0, 0, "not-an-id", "Capture", 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, 0, 0, 0, "qz_architect:capture/test", "\uD800", 0L, 0L, 0L));
    }
}
