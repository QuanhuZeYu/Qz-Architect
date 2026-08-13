package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Result;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

public class BlueprintPlacementProtocolTest {

    @Test
    public void requestRoundTripsEveryFieldAndDefendsBytes() throws Exception {
        byte[] qzbp = { 1, 2, 3, 4 };
        Request request = new Request(
            7L, -1, 10, 20, 30, true, PlacementMode.SKIP_UNPLACEABLE,
            OrthogonalTransform.quarterTurnY(), qzbp);
        qzbp[0] = 99;

        byte[] frame = BlueprintPlacementProtocol.encodeRequest(request);
        Request decoded = BlueprintPlacementProtocol.decodeRequest(frame);

        assertEquals(BlueprintPlacementProtocol.KIND_REQUEST, BlueprintPlacementProtocol.messageKind(frame));
        assertEquals(7L, decoded.getRequestId());
        assertEquals(-1, decoded.getDimension());
        assertEquals(10, decoded.getOriginX());
        assertEquals(20, decoded.getOriginY());
        assertEquals(30, decoded.getOriginZ());
        assertTrue(decoded.isForce());
        assertEquals(PlacementMode.SKIP_UNPLACEABLE, decoded.getMode());
        assertEquals(OrthogonalTransform.quarterTurnY(), decoded.getTransform());
        assertArrayEquals(new byte[] { 1, 2, 3, 4 }, decoded.getQzbp());
        byte[] leaked = decoded.getQzbp();
        leaked[0] = 88;
        assertArrayEquals(new byte[] { 1, 2, 3, 4 }, decoded.getQzbp());
    }

    @Test
    public void everyResultStatusRoundTripsWithChangedCount() throws Exception {
        assertEquals(16, Status.NOT_ENOUGH_ITEMS.getCode());
        assertEquals(17, Status.ADVENTURE_DENIED.getCode());
        assertEquals(18, Status.BLUEPRINT_TOO_LARGE.getCode());
        assertEquals(19, Status.MALFORMED_BLUEPRINT.getCode());
        for (Status status : Status.values()) {
            Result result = new Result(91L, status, 1234L);
            byte[] frame = BlueprintPlacementProtocol.encodeResult(result);
            Result decoded = BlueprintPlacementProtocol.decodeResult(frame);

            assertEquals(BlueprintPlacementProtocol.KIND_RESULT, BlueprintPlacementProtocol.messageKind(frame));
            assertEquals(91L, decoded.getRequestId());
            assertEquals(status, decoded.getStatus());
            assertEquals(1234L, decoded.getChangedBlocks());
            assertEquals(status, Status.fromCode(status.getCode()));
        }
    }

    @Test
    public void strictDecoderRejectsHeaderDirectionFlagsLengthsAndTrailingBytes() throws Exception {
        byte[] valid = BlueprintPlacementProtocol.encodeRequest(
            new Request(1L, 0, 1, 2, 3, false, PlacementMode.STRICT,
                OrthogonalTransform.identity(), new byte[] { 9 }));

        byte[] badMagic = valid.clone();
        badMagic[0] ^= 1;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 3;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badVersion));

        byte[] badDirection = valid.clone();
        badDirection[5] = BlueprintPlacementProtocol.KIND_RESULT;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badDirection));

        byte[] badForce = valid.clone();
        badForce[30] = 2;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badForce));

        byte[] badLength = valid.clone();
        Arrays.fill(badLength, 41, 45, (byte) 0);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badLength));

        byte[] badMatrix = valid.clone();
        badMatrix[32] = 0;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badMatrix));

        byte[] zeroRequestId = valid.clone();
        Arrays.fill(zeroRequestId, 6, 14, (byte) 0);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(zeroRequestId));

        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(trailing));
        assertThrows(IOException.class, () -> Status.fromCode(255));
    }

    @Test
    public void constructorsRejectInvalidSemanticValues() {
        assertThrows(IllegalArgumentException.class, () -> new Request(
            0L, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.identity(), new byte[] { 1 }));
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.identity(), new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Result(1L, Status.SUCCESS, -1L));
    }
}
