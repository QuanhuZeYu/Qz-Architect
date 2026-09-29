package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

/** 防止格式身份在调色板去重、流式写入或索引读取中丢失，以及恶意版本缩窄溢出。 */
public class QzbpSchemaTest {

    private static final ContentId FORMAT = ContentId.parse("test:state_format");
    private static final ContentId TYPE = ContentId.parse("test:block");

    @Test
    public void distinctSchemasSurvivePaletteStreamingAndIndexedRoundTrip() throws Exception {
        BlueprintState[] states = {
            state(new SchemaRef(FORMAT, 0)),
            state(new SchemaRef(FORMAT, Integer.MAX_VALUE)),
            state(new SchemaRef(ContentId.parse("test:other_format"), 0)) };
        Set<BlueprintState> unique = new HashSet<BlueprintState>();
        for (BlueprintState state : states) unique.add(state);
        assertEquals(3, unique.size());
        assertNotEquals(states[0], states[1]);
        assertEquals(states[0], state(new SchemaRef(ContentId.parse(FORMAT.toString()), 0)));
        assertEquals(states[0].hashCode(), state(new SchemaRef(FORMAT, 0)).hashCode());
        assertSame(BlueprintState.empty(), BlueprintState.empty());
        assertThrows(IllegalArgumentException.class, () -> new SchemaRef(FORMAT, -1));
        assertThrows(NullPointerException.class, () -> new SchemaRef(null, 0));
        assertThrows(NullPointerException.class, () -> state(null));

        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:schemas"), "Schemas", states.length, 1, 1);
        DenseBlueprintCellSource cells = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> states[(int) x],
            (x, y, z) -> new club.heiqi.qz_architect.blueprint.model.ComponentData[0]);
        Blueprint original = Blueprint.builder(header).append(cells.getCell(0)).build();
        assertEquals(states.length + 1, original.getCell(0).getPaletteCount());
        ByteArrayOutputStream whole = new ByteArrayOutputStream();
        QzbpCodec.write(original, whole);
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        QzbpCodec.StreamingWriter writer = QzbpCodec.streamingWriter(header, stream);
        writer.append(cells.getCell(0));
        writer.complete();
        assertArrayEquals(whole.toByteArray(), stream.toByteArray());
        assertEquals(original, QzbpCodec.read(new ByteArrayInputStream(stream.toByteArray()),
            BlueprintDecodePolicy.permissive()));
        try (IndexedBlueprint indexed = PlacementBlueprints.openBuild(whole.toByteArray(),
            BlueprintDecodePolicy.permissive())) {
            while (!indexed.isReady()) indexed.advance();
            assertEquals(original.getCell(0), indexed.getCell(0));
        }
    }

    @Test
    public void malformedAndOverflowingSchemaVersionsAreRejected() throws Exception {
        for (long overflow : new long[] { (long) Integer.MAX_VALUE + 1, 1L << 32, Long.MAX_VALUE }) {
            ByteArrayOutputStream version = new ByteArrayOutputStream();
            VarInts.writeVarUInt63(version, overflow);
            rejectVersion(version.toByteArray());
        }
        rejectVersion(new byte[] { (byte) 0x80, 0 });
        rejectVersion(new byte[] { (byte) 0x80 });
        rejectVersion(new byte[] { (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff,
            (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 1 });
    }

    @Test
    public void schemaIdentifiersConsumeSingleAndTotalStringBudgets() throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("t:b"), "N", 1, 1, 1);
        DenseBlueprintCellSource cells = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> state(new SchemaRef(FORMAT, 0)),
            (x, y, z) -> new club.heiqi.qz_architect.blueprint.model.ComponentData[0]);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(Blueprint.builder(header).append(cells.getCell(0)).build(), output);
        byte[] encoded = output.toByteArray();
        long formatBytes = FORMAT.toString().getBytes(StandardCharsets.UTF_8).length;
        long total = header.getId().toString().getBytes(StandardCharsets.UTF_8).length
            + header.getName().getBytes(StandardCharsets.UTF_8).length
            + formatBytes + TYPE.toString().getBytes(StandardCharsets.UTF_8).length;
        BlueprintDecodePolicy exact = stringPolicy(formatBytes, total);
        QzbpCodec.read(new ByteArrayInputStream(encoded), exact);
        assertThrows(BlueprintTooLargeException.class, () -> QzbpCodec.read(new ByteArrayInputStream(encoded),
            stringPolicy(formatBytes - 1, total)));
        assertThrows(BlueprintTooLargeException.class, () -> QzbpCodec.read(new ByteArrayInputStream(encoded),
            stringPolicy(formatBytes, total - 1)));
    }

    private static BlueprintDecodePolicy stringPolicy(long single, long total) {
        return BlueprintDecodePolicy.builder().maxDimension(Long.MAX_VALUE).maxCellCount(Long.MAX_VALUE)
            .maxStringBytes(single).maxTotalStringBytes(total).maxTotalStates(Long.MAX_VALUE)
            .maxPropertiesPerState(Long.MAX_VALUE).maxTotalProperties(Long.MAX_VALUE)
            .maxDiscreteYawSteps(Long.MAX_VALUE).maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(Integer.MAX_VALUE)
            .maxDecompressedTileEntityPayloadBytes(Integer.MAX_VALUE)
            .maxManifestEntries(Long.MAX_VALUE).build();
    }

    private static BlueprintState state(SchemaRef schema) {
        return BlueprintState.content(schema, TYPE, new ContentId[0], new StateValue[0]);
    }

    private static void rejectVersion(byte[] version) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpBinaryCodec.writeLatestHeader(new BlueprintHeader(ContentId.parse("test:bad"), "Bad", 1, 1, 1),
            output, BlueprintDecodePolicy.defaultPolicy());
        VarInts.writeVarUInt63(output, 2);
        byte[] format = FORMAT.toString().getBytes(StandardCharsets.UTF_8);
        VarInts.writeVarUInt63(output, format.length);
        output.write(format);
        output.write(version);
        // 在版本字段处截断；检查错误类型及原因，避免仅由后续缺失的状态体造成假通过。
        BlueprintFormatException failure = assertThrows(BlueprintFormatException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(output.toByteArray()), BlueprintDecodePolicy.permissive()));
        org.junit.Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("schema version")
            || failure.getMessage().contains("VarUInt63"));
    }
}
