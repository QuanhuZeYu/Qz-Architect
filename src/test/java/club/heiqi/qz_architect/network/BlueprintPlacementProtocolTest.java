package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Accepted;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Cancel;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CancelRejected;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.LayerSpec;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.PreflightDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Result;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;

public class BlueprintPlacementProtocolTest {

    private static Request request(LayerSpec layer) {
        return new Request(
            7L,
            -1,
            10,
            20,
            30,
            true,
            PlacementMode.SKIP_UNPLACEABLE,
            OrthogonalTransform.quarterTurnY(),
            layer,
            new byte[] { 1, 2, 3, 4 });
    }

    @Test
    public void requestRoundTripsEveryFieldAndDefendsBytes() throws Exception {
        byte[] qzbp = { 1, 2, 3, 4 };
        Request request = new Request(
            7L, -1, 10, 20, 30, true, PlacementMode.SKIP_UNPLACEABLE,
            OrthogonalTransform.quarterTurnY(), null, qzbp);
        qzbp[0] = 99;

        byte[] frame = BlueprintPlacementProtocol.encodeRequest(request);
        Request decoded = BlueprintPlacementProtocol.decodeRequest(frame);

        assertEquals(BlueprintPlacementProtocol.KIND_JOB_REQUEST, BlueprintPlacementProtocol.messageKind(frame));
        assertEquals(7L, decoded.getRequestId());
        assertEquals(-1, decoded.getDimension());
        assertEquals(10, decoded.getOriginX());
        assertEquals(20, decoded.getOriginY());
        assertEquals(30, decoded.getOriginZ());
        assertTrue(decoded.isForce());
        assertEquals(PlacementMode.SKIP_UNPLACEABLE, decoded.getMode());
        assertEquals(OrthogonalTransform.quarterTurnY(), decoded.getTransform());
        assertNull(decoded.getLayer());
        assertArrayEquals(new byte[] { 1, 2, 3, 4 }, decoded.getQzbp());
        byte[] leaked = decoded.getQzbp();
        leaked[0] = 88;
        assertArrayEquals(new byte[] { 1, 2, 3, 4 }, decoded.getQzbp());
    }

    @Test
    public void layerSpecIsEncodedOnlyWhenPresent() throws Exception {
        byte[] plain = BlueprintPlacementProtocol.encodeRequest(request(null));
        byte[] layered = BlueprintPlacementProtocol.encodeRequest(request(new LayerSpec(1, 2, 5)));

        // 两种帧都带 hasLayer(1)；层规格本身是 axis(1) + start(2) + end(2)
        assertEquals(5, layered.length - plain.length);
        assertNull(BlueprintPlacementProtocol.decodeRequest(plain).getLayer());
        assertEquals(new LayerSpec(1, 2, 5), BlueprintPlacementProtocol.decodeRequest(layered).getLayer());

        assertThrows(IllegalArgumentException.class, () -> new LayerSpec(3, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new LayerSpec(0, 5, 4));
        assertThrows(IllegalArgumentException.class, () -> new LayerSpec(0, -1, 4));
    }

    @Test
    public void everyResultStatusRoundTripsWithChangedCount() throws Exception {
        assertEquals(0, Status.SUCCESS.getCode());
        assertEquals(12, Status.NOT_ENOUGH_ITEMS.getCode());
        assertEquals(16, Status.CANCELLED.getCode());
        assertEquals("新增码必须追加在末尾（不复用旧码，避免旧端把新语义读成旧语义）",
            17, Status.SERVER_STORAGE_UNAVAILABLE.getCode());
        assertEquals(18, Status.values().length);
        for (Status status : Status.values()) {
            Result result = new Result(91L, status, 1234L);
            byte[] frame = BlueprintPlacementProtocol.encodeResult(result);
            Result decoded = BlueprintPlacementProtocol.decodeResult(frame);

            assertEquals(BlueprintPlacementProtocol.KIND_JOB_RESULT, BlueprintPlacementProtocol.messageKind(frame));
            assertEquals(91L, decoded.getRequestId());
            assertEquals(status, decoded.getStatus());
            assertEquals(1234L, decoded.getChangedBlocks());
            assertEquals(ResultDetail.Kind.NONE, decoded.getDetail().getKind());
            assertEquals(status, Status.fromCode(status.getCode()));
        }
    }

    @Test
    public void resultDetailRoundTripsEveryShape() throws Exception {
        Result position = new Result(5L, Status.CONFLICT, 0L, ResultDetail.position(-1, 10, 64, -20));
        ResultDetail decodedPosition = BlueprintPlacementProtocol
            .decodeResult(BlueprintPlacementProtocol.encodeResult(position)).getDetail();
        assertEquals(ResultDetail.Kind.POSITION, decodedPosition.getKind());
        assertEquals(-1, decodedPosition.getDimension());
        assertEquals(10, decodedPosition.getX());
        assertEquals(64, decodedPosition.getY());
        assertEquals(-20, decodedPosition.getZ());

        Result stage = new Result(5L, Status.PLACEMENT_FAILED, 12L, ResultDetail.stage(2));
        Result decodedStage = BlueprintPlacementProtocol.decodeResult(BlueprintPlacementProtocol.encodeResult(stage));
        assertEquals(ResultDetail.Kind.STAGE, decodedStage.getDetail().getKind());
        assertEquals(2, decodedStage.getDetail().getStage());
        assertEquals(12L, decodedStage.getChangedBlocks());

        assertThrows(IllegalArgumentException.class, () -> ResultDetail.stage(256));
    }

    @Test
    public void acceptedCancelAndRejectionRoundTrip() throws Exception {
        byte[] accepted = BlueprintPlacementProtocol.encodeAccepted(new Accepted(4L));
        assertEquals(BlueprintPlacementProtocol.KIND_JOB_ACCEPTED, BlueprintPlacementProtocol.messageKind(accepted));
        assertEquals(4L, BlueprintPlacementProtocol.decodeAccepted(accepted).getRequestId());

        byte[] cancel = BlueprintPlacementProtocol.encodeCancel(new Cancel(4L));
        assertEquals(BlueprintPlacementProtocol.KIND_CONTROL_CANCEL, BlueprintPlacementProtocol.messageKind(cancel));
        assertEquals(4L, BlueprintPlacementProtocol.decodeCancel(cancel).getRequestId());

        byte[] rejected = BlueprintPlacementProtocol.encodeCancelRejected(new CancelRejected(4L, 1));
        assertEquals(
            BlueprintPlacementProtocol.KIND_CONTROL_CANCEL_REJECTED,
            BlueprintPlacementProtocol.messageKind(rejected));
        assertEquals(1, BlueprintPlacementProtocol.decodeCancelRejected(rejected).getReason());

        assertThrows(IllegalArgumentException.class, () -> new CancelRejected(4L, 0));
        assertThrows(IllegalArgumentException.class, () -> new Cancel(0L));
    }

    @Test
    public void preflightDetailRoundTripsCapsEntriesAndRejectsLongNames() throws Exception {
        List<PreflightDetail.Entry> entries = new ArrayList<PreflightDetail.Entry>();
        entries.add(new PreflightDetail.Entry("minecraft:stone", 0, false, 3, 2));
        entries.add(new PreflightDetail.Entry("minecraft:chest", 3, true, 1, 1));
        PreflightDetail detail = new PreflightDetail(9L, 12, 4, false, entries);

        byte[] frame = BlueprintPlacementProtocol.encodePreflightDetail(detail);
        assertEquals(
            BlueprintPlacementProtocol.KIND_OBSERVATION_PREFLIGHT_DETAIL,
            BlueprintPlacementProtocol.messageKind(frame));
        PreflightDetail decoded = BlueprintPlacementProtocol.decodePreflightDetail(frame);
        assertEquals(9L, decoded.getRequestId());
        assertEquals(12, decoded.getActionableSlots());
        assertEquals(4, decoded.getUnsupportedSkipped());
        assertEquals(2, decoded.getEntries().size());
        assertEquals("minecraft:chest", decoded.getEntries().get(1).getName());
        assertEquals(3, decoded.getEntries().get(1).getDamage());
        assertTrue(decoded.getEntries().get(1).isNbtMatched());
        assertEquals(3, decoded.getEntries().get(0).getNeed());
        assertEquals(2, decoded.getEntries().get(0).getHave());

        List<PreflightDetail.Entry> tooMany = new ArrayList<PreflightDetail.Entry>();
        for (int index = 0; index <= BlueprintPlacementProtocol.PREFLIGHT_DETAIL_MAX_ENTRIES; index++) {
            tooMany.add(new PreflightDetail.Entry("minecraft:stone", 0, false, 1, 1));
        }
        assertThrows(IllegalArgumentException.class, () -> new PreflightDetail(9L, 1, 0, false, tooMany));

        char[] longName = new char[BlueprintPlacementProtocol.MATERIAL_NAME_MAX_BYTES + 1];
        Arrays.fill(longName, 'a');
        PreflightDetail overlong = new PreflightDetail(
            9L,
            1,
            0,
            false,
            Arrays.asList(new PreflightDetail.Entry(new String(longName), 0, false, 1, 1)));
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.encodePreflightDetail(overlong));

        byte[] truncatedFrame = BlueprintPlacementProtocol.encodePreflightDetail(
            new PreflightDetail(9L, 1, 0, true, entries));
        assertTrue(BlueprintPlacementProtocol.decodePreflightDetail(truncatedFrame).isTruncated());
    }

    @Test
    public void progressPayloadIsFixedSize() throws Exception {
        Progress progress = new Progress(3L, 2, 100L, 4096L);
        byte[] payload = BlueprintPlacementProtocol.encodeProgressPayload(progress);

        assertEquals(25, payload.length);
        assertEquals(BlueprintPlacementProtocol.PROGRESS_PAYLOAD_BYTES, payload.length);
        Progress decoded = BlueprintPlacementProtocol.decodeProgressPayload(payload);
        assertEquals(3L, decoded.getRequestId());
        assertEquals(2, decoded.getStage());
        assertEquals(100L, decoded.getDone());
        assertEquals(4096L, decoded.getTotal());

        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeProgressPayload(Arrays.copyOf(payload, 24)));
        assertThrows(IllegalArgumentException.class, () -> new Progress(3L, 256, 0L, 0L));
    }

    @Test
    public void strictDecoderRejectsHeaderDirectionFlagsLengthsAndTrailingBytes() throws Exception {
        byte[] valid = BlueprintPlacementProtocol.encodeRequest(
            new Request(1L, 0, 1, 2, 3, false, PlacementMode.STRICT,
                OrthogonalTransform.identity(), null, new byte[] { 9 }));

        byte[] badMagic = valid.clone();
        badMagic[0] ^= 1;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 3;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badVersion));

        byte[] badKind = valid.clone();
        badKind[5] = (byte) BlueprintPlacementProtocol.KIND_JOB_RESULT;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badKind));

        byte[] unknownKind = valid.clone();
        unknownKind[5] = 99;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.messageKind(unknownKind));

        byte[] badForce = valid.clone();
        badForce[30] = 2;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badForce));

        byte[] badLayerFlag = valid.clone();
        badLayerFlag[41] = 2;
        assertThrows(IOException.class, () -> BlueprintPlacementProtocol.decodeRequest(badLayerFlag));

        byte[] badLength = valid.clone();
        Arrays.fill(badLength, 42, 46, (byte) 0);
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
            0L, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.identity(), null, new byte[] { 1 }));
        assertThrows(IllegalArgumentException.class, () -> new Request(
            1L, 0, 0, 0, 0, false, PlacementMode.STRICT, OrthogonalTransform.identity(), null, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Result(1L, Status.SUCCESS, -1L));
        assertThrows(IllegalArgumentException.class, () -> new Accepted(0L));
    }
}
