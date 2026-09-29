package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

/** 防止组件集合化后丢失未知载荷、别名污染，以及重复身份/溢出版本从 wire 进入模型。 */
public class QzbpComponentsTest {
    private static final BlueprintState STATE = LegacyBlockStateEncoding.opaque(ContentId.parse("test:block"), 0);
    private static final SchemaRef FORMAT = new SchemaRef(ContentId.parse("test:component_format"), Integer.MAX_VALUE);

    @Test
    public void reusedCaptureArrayAndUnknownComponentsSurviveAllStoragePaths() throws Exception {
        byte[] bytes = { 1, 2, 3 };
        ComponentData a = new ComponentData(ContentId.parse("test:a"), FORMAT, "foreign format", bytes);
        ComponentData z = new ComponentData(ContentId.parse("test:z"), FORMAT, null, new byte[0]);
        bytes[0] = 99;
        ComponentData[] reused = { z, a };
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:components"), "Components", 2, 1, 1);
        DenseBlueprintCellSource source = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, q) -> STATE,
            (x, y, q) -> {
                if (x == 1) reused[0] = new ComponentData(ContentId.parse("test:b"), FORMAT, null, new byte[] { 4 });
                return reused;
            });
        CubicCell cell = source.getCell(0);
        Blueprint original = Blueprint.builder(header).append(cell).build();
        assertArrayEquals(new ComponentData[] { a, z }, cell.getComponents(0));
        assertArrayEquals(new byte[] { 1, 2, 3 }, cell.getComponents(0)[0].getPayload());
        ComponentData[] escaped = cell.getComponents(0);
        escaped[0] = z;
        assertEquals(a, cell.getComponents(0)[0]);
        assertThrows(IllegalArgumentException.class,
            () -> new BlueprintContent(STATE, new ComponentData[] { a, a }));
        assertThrows(IllegalArgumentException.class,
            () -> new BlueprintContent(BlueprintState.empty(), new ComponentData[] { a }));
        ByteArrayOutputStream whole = new ByteArrayOutputStream();
        QzbpCodec.write(original, whole);
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        QzbpCodec.StreamingWriter writer = QzbpCodec.streamingWriter(header, stream);
        writer.append(cell);
        writer.complete();
        assertArrayEquals(whole.toByteArray(), stream.toByteArray());
        assertEquals(original, QzbpCodec.read(new ByteArrayInputStream(whole.toByteArray()), BlueprintDecodePolicy.permissive()));
        try (IndexedBlueprint indexed = PlacementBlueprints.openBuild(whole.toByteArray(), BlueprintDecodePolicy.permissive())) {
            while (!indexed.isReady()) indexed.advance();
            assertEquals(cell, indexed.getCell(0));
        }
    }

    @Test
    public void duplicateComponentIdsAndOverflowVersionsAreRejected() throws Exception {
        ComponentData a = new ComponentData(ContentId.parse("test:a"), FORMAT, null, new byte[] { 1 });
        ComponentData z = new ComponentData(ContentId.parse("test:z"), FORMAT, null, new byte[] { 2 });
        byte[] encoded = encode(a, z);
        byte[] duplicate = encoded.clone();
        int idAt = locate(duplicate, "test:z");
        System.arraycopy("test:a".getBytes(StandardCharsets.UTF_8), 0, duplicate, idAt, "test:a".length());
        assertThrows(BlueprintFormatException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(duplicate), BlueprintDecodePolicy.permissive()));
        byte[] overflow = encoded.clone();
        int versionAt = locate(overflow, FORMAT.getFormatId().toString()) + FORMAT.getFormatId().toString().length();
        ByteArrayOutputStream version = new ByteArrayOutputStream();
        VarInts.writeVarUInt63(version, (long) Integer.MAX_VALUE + 1);
        System.arraycopy(version.toByteArray(), 0, overflow, versionAt, version.size());
        assertThrows(BlueprintFormatException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(overflow), BlueprintDecodePolicy.permissive()));
    }

    @Test
    public void unknownPayloadsAndSourceDescriptionsRemainBounded() throws Exception {
        byte[] encoded = encode(new ComponentData(ContentId.parse("test:a"), FORMAT,
            "a deliberately long source description", new byte[8]));
        assertThrows(BlueprintTooLargeException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(encoded), policy(7, 1024)));
        assertThrows(BlueprintTooLargeException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(encoded), policy(8, FORMAT.getFormatId().toString().length())));
    }

    @Test
    public void cellTotalAndPositionCountApplyBeforeCaptureEncodeAndDecode() throws Exception {
        ComponentData a = new ComponentData(ContentId.parse("test:a"), FORMAT, null, new byte[4]);
        ComponentData b = new ComponentData(ContentId.parse("test:b"), FORMAT, null, new byte[4]);
        for (BlueprintDecodePolicy limited : new BlueprintDecodePolicy[] {
            componentPolicy(1, 8), componentPolicy(2, 7) }) {
            BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:limits"), "L", 1, 1, 1);
            ComponentData[] components = { a, b };
            DenseBlueprintCellSource source = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> STATE,
                (x, y, z) -> components, limited);
            assertThrows(BlueprintTooLargeException.class, () -> source.getCell(0));
            CubicCell cell = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> STATE,
                (x, y, z) -> components).getCell(0);
            Blueprint blueprint = Blueprint.builder(header).append(cell).build();
            assertThrows(BlueprintTooLargeException.class,
                () -> QzbpCodec.write(blueprint, new ByteArrayOutputStream(), limited));
            byte[] encoded = encode(a, b);
            assertThrows(BlueprintTooLargeException.class,
                () -> QzbpCodec.read(new ByteArrayInputStream(encoded), limited));
        }
        byte[] encoded = encode(a, b);
        QzbpCodec.read(new ByteArrayInputStream(encoded), componentPolicy(2, 8));
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:across"), "Across", 2, 1, 1);
        DenseBlueprintCellSource across = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> STATE,
            (x, y, z) -> new ComponentData[] { a }, componentPolicy(1, 7));
        assertThrows(BlueprintTooLargeException.class, () -> across.getCell(0));
    }

    private static BlueprintDecodePolicy componentPolicy(long count, long total) {
        return BlueprintDecodePolicy.builder().maxDimension(16).maxCellCount(1)
            .maxStringBytes(1024).maxTotalStringBytes(4096).maxTotalStates(16)
            .maxPropertiesPerState(16).maxTotalProperties(64).maxDiscreteYawSteps(16)
            .maxComponentsPerPosition(count).maxCellComponentPayloadBytes(total)
            .maxTileEntityPayloadBytes(4).maxDecompressedTileEntityPayloadBytes(1024)
            .maxManifestEntries(Long.MAX_VALUE).build();
    }

    private static BlueprintDecodePolicy policy(long bytes, long stringBytes) {
        return BlueprintDecodePolicy.builder()
            .maxDimension(16).maxCellCount(1).maxStringBytes(stringBytes).maxTotalStringBytes(4096)
            .maxTotalStates(16).maxPropertiesPerState(16).maxTotalProperties(64).maxDiscreteYawSteps(16)
            .maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(bytes).maxDecompressedTileEntityPayloadBytes(1024)
            .maxManifestEntries(Long.MAX_VALUE).build();
    }

    private static byte[] encode(ComponentData... components) throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:c"), "C", 1, 1, 1);
        DenseBlueprintCellSource source = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> STATE, (x, y, z) -> components);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(Blueprint.builder(header).append(source.getCell(0)).build(), output);
        return output.toByteArray();
    }

    private static int locate(byte[] input, String value) {
        byte[] target = value.getBytes(StandardCharsets.UTF_8);
        outer: for (int i = 0; i <= input.length - target.length; i++) {
            for (int j = 0; j < target.length; j++) if (input[i + j] != target[j]) continue outer;
            return i;
        }
        throw new AssertionError("Missing wire marker: " + value);
    }
}
