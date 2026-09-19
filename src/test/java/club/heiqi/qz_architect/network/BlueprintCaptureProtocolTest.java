package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;

public class BlueprintCaptureProtocolTest {

    @Test
    public void shardRequestsRoundTripAndAreRecognisableByMagic() throws Exception {
        byte[] frame = BlueprintCaptureProtocol.encodeShardRequest(
            new BlueprintCaptureProtocol.ShardRequest(42L, 3));
        assertTrue("片请求必须能被魔数识别", BlueprintCaptureProtocol.isShardRequest(frame));
        assertFalse("捕获请求不得被误判为片请求", BlueprintCaptureProtocol.isShardRequest(
            BlueprintCaptureProtocol.encodeRequest(new Request(
                1L, 0, 0, 0, 0, 15, 15, 15, "qz_architect:capture/test", "name", 0L, 0L, 0L))));

        BlueprintCaptureProtocol.ShardRequest decoded = BlueprintCaptureProtocol.decodeShardRequest(frame);
        assertEquals(42L, decoded.getRequestId());
        assertEquals(3, decoded.getShardIndex());
    }

    @Test
    public void malformedShardRequestsAreRejected() throws Exception {
        assertThrows(IOException.class,
            () -> BlueprintCaptureProtocol.decodeShardRequest(new byte[] { 1, 2, 3 }));
        byte[] frame = BlueprintCaptureProtocol.encodeShardRequest(
            new BlueprintCaptureProtocol.ShardRequest(1L, 0));
        byte[] trailing = new byte[frame.length + 1];
        System.arraycopy(frame, 0, trailing, 0, frame.length);
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeShardRequest(trailing));
        byte[] badMagic = frame.clone();
        badMagic[0] = (byte) 0x7F;
        assertFalse("魔数不符不得被识别为片请求", BlueprintCaptureProtocol.isShardRequest(badMagic));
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

    @Test
    public void requestRejectsInvalidContentIdsAndMalformedUnicode() {
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, 0, 0, 0, "not-an-id", "Capture", 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, 0, 0, 0, "qz_architect:capture/test", "\uD800", 0L, 0L, 0L));
    }
}
