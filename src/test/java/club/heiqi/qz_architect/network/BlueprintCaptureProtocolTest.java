package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;

public class BlueprintCaptureProtocolTest {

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
