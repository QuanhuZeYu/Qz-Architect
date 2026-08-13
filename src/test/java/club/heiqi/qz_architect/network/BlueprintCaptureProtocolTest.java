package club.heiqi.qz_architect.network;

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
            "Capture test")));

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
    }

    @Test
    public void decoderRejectsTrailingBytesAndReversedBounds() throws Exception {
        byte[] encoded = BlueprintCaptureProtocol.encodeRequest(new Request(
            1L, 0, 0, 0, 0, 1, 1, 1, "qz_architect:capture/test", "Capture"));
        byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);

        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.decodeRequest(trailing));
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 2, 0, 0, 1, 1, 1, "qz_architect:capture/test", "Capture"));
    }

    @Test
    public void statusRejectsUnknownWireValues() {
        assertThrows(IOException.class, () -> BlueprintCaptureProtocol.Status.fromWire("NOT_A_STATUS"));
    }

    @Test
    public void requestRejectsInvalidContentIdsAndMalformedUnicode() {
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, 0, 0, 0, "not-an-id", "Capture"));
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, 0, 0, 0, "qz_architect:capture/test", "\uD800"));
    }
}
