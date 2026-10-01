package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.CaptureCell;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;

/** 验证 QZBP v3 保存、完整读取和轻量 header 读取共享同一语义。 */
public final class QzbpSemanticPreservationTest {
    @Test
    public void 保存重读保留来源代和未知组件() throws Exception {
        Blueprint original = SemanticBlueprintFixtures.blueprint();
        byte[] encoded = encode(original);

        Blueprint decoded = QzbpCodec.read(new ByteArrayInputStream(encoded), SemanticBlueprintFixtures.policy());

        assertEquals(original, decoded);
        assertEquals(SemanticBlueprintFixtures.source(), decoded.getSource());
        assertEquals(SemanticBlueprintFixtures.unknownComponent(),
            decoded.getCell(0).getComponents(CubicCellIndex.local(1))[0]);
    }

    @Test
    public void 保存重读保留局部缺失与忽略原因() throws Exception {
        Blueprint original = SemanticBlueprintFixtures.blueprintWithCaptureGaps();

        Blueprint decoded = QzbpCodec.read(
            new ByteArrayInputStream(encode(original)), SemanticBlueprintFixtures.policy());

        assertEquals(original, decoded);
        assertEquals(CaptureCell.Kind.UNOBSERVED,
            decoded.getCell(0).getCaptureCell(0).getKind());
        assertEquals("读取状态失败", decoded.getCell(0).getCaptureCell(0).getCause());
        assertEquals(CaptureCell.Kind.IGNORED,
            decoded.getCell(0).getCaptureCell(3).getKind());
        assertEquals("无法证明为源流体",
            decoded.getCell(0).getCaptureCell(3).getReason().getCause());
        assertEquals(SemanticBlueprintFixtures.unknownComponent(),
            decoded.getCell(0).getComponents(1)[0]);
    }

    @Test
    public void 流式读取与完整读取保留同一捕获语义() throws Exception {
        Blueprint original = SemanticBlueprintFixtures.blueprintWithCaptureGaps();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.StreamingWriter writer = QzbpCodec.streamingWriter(
            original.getHeader(), output, SemanticBlueprintFixtures.policy());
        for (long index = 0; index < original.getHeader().getCellCount(); index++) {
            writer.append(original.getCell(index));
        }
        writer.complete();

        Blueprint decoded = QzbpCodec.read(
            new ByteArrayInputStream(output.toByteArray()), SemanticBlueprintFixtures.policy());
        assertEquals(original, decoded);
    }

    @Test
    public void 轻量读取保留来源清单() throws Exception {
        Blueprint original = SemanticBlueprintFixtures.blueprint();
        BlueprintHeader header = QzbpCodec.readHeader(
            new ByteArrayInputStream(encode(original)), SemanticBlueprintFixtures.policy());

        assertEquals(original.getHeader(), header);
        assertEquals(SemanticBlueprintFixtures.source(), header.getSource());
    }

    @Test
    public void 损坏捕获记录必须拒绝() throws Exception {
        byte[] encoded = encode(SemanticBlueprintFixtures.blueprintWithCaptureGaps());
        byte[] firstCapture = captureMarker("读取状态失败", 0, 1, 1);
        byte[] secondCapture = captureMarker("无法证明为源流体", 3, 2, 2);

        assertThrows(BlueprintFormatException.class,
            () -> read(replaceByte(encoded, firstCapture, 1, 99)));
        assertThrows(BlueprintFormatException.class,
            () -> read(replaceByte(encoded, secondCapture, 2, 99)));
        assertThrows(BlueprintFormatException.class,
            () -> read(replaceByte(encoded, firstCapture, 0, 4)));
        assertThrows(BlueprintFormatException.class,
            () -> read(replaceByte(encoded, secondCapture, 0, 0)));
        assertThrows(BlueprintFormatException.class,
            () -> read(replaceBytes(encoded, secondCapture, 2, varUInt(4294967297L))));
    }

    @Test
    public void 捕获记录递归深度与嵌套载荷仍受编码策略约束() throws Exception {
        Blueprint tooDeep = SemanticBlueprintFixtures.blueprintWithObservedCapture(
            SemanticBlueprintFixtures.nestedUnknownContent(10));
        assertThrows(BlueprintFormatException.class,
            () -> QzbpCodec.write(tooDeep, new ByteArrayOutputStream(), SemanticBlueprintFixtures.policy()));

        Blueprint nestedPayload = SemanticBlueprintFixtures.blueprintWithObservedCapture(
            SemanticBlueprintFixtures.contentWithComponentPayload(8));
        BlueprintDecodePolicy limited = BlueprintDecodePolicy.builder()
            .maxDimension(Long.MAX_VALUE)
            .maxCellCount(Long.MAX_VALUE)
            .maxStringBytes(Long.MAX_VALUE)
            .maxTotalStringBytes(Long.MAX_VALUE)
            .maxTotalStates(Long.MAX_VALUE)
            .maxPropertiesPerState(Long.MAX_VALUE)
            .maxTotalProperties(Long.MAX_VALUE)
            .maxDiscreteYawSteps(Long.MAX_VALUE)
            .maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(4L)
            .maxDecompressedTileEntityPayloadBytes(Long.MAX_VALUE)
            .maxManifestEntries(Long.MAX_VALUE)
            .build();
        assertThrows(BlueprintTooLargeException.class,
            () -> QzbpCodec.write(nestedPayload, new ByteArrayOutputStream(), limited));
    }

    @Test
    public void 捕获载荷预算在整个cell上共享且写侧同源() throws Exception {
        BlueprintDecodePolicy shared = cellPayloadBudget(1000L);

        Blueprint fits = SemanticBlueprintFixtures.blueprintWithObservedCaptures(
            SemanticBlueprintFixtures.contentWithComponentPayload(400),
            SemanticBlueprintFixtures.contentWithComponentPayload(400));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(fits, output, shared);
        Blueprint decoded = QzbpCodec.read(new ByteArrayInputStream(output.toByteArray()), shared);
        assertEquals(2, decoded.getCell(0).getCapturePositionCount());

        Blueprint exceeds = SemanticBlueprintFixtures.blueprintWithObservedCaptures(
            SemanticBlueprintFixtures.contentWithComponentPayload(600),
            SemanticBlueprintFixtures.contentWithComponentPayload(600));
        assertThrows("超出 cell 预算的捕获载荷必须在写出该 cell 的途中拒绝，不得产出可读回的成品文件",
            BlueprintTooLargeException.class,
            () -> QzbpCodec.write(exceeds, new ByteArrayOutputStream(), shared));
    }

    @Test
    public void 清单超过写侧限额时在本地拒绝() throws Exception {
        BlueprintDecodePolicy limited = policy(
            BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES, 0L);

        assertThrows(BlueprintTooLargeException.class,
            () -> QzbpCodec.write(SemanticBlueprintFixtures.blueprint(), new ByteArrayOutputStream(), limited));
    }

    private static BlueprintDecodePolicy cellPayloadBudget(long cellPayloadBytes) {
        return policy(cellPayloadBytes, BlueprintDecodePolicy.DEFAULT_MAX_MANIFEST_ENTRIES);
    }

    private static BlueprintDecodePolicy policy(long cellPayloadBytes, long manifestEntries) {
        return BlueprintDecodePolicy.builder()
            .maxDimension(BlueprintDecodePolicy.DEFAULT_MAX_DIMENSION)
            .maxCellCount(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COUNT)
            .maxStringBytes(BlueprintDecodePolicy.DEFAULT_MAX_STRING_BYTES)
            .maxTotalStringBytes(BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_STRING_BYTES)
            .maxTotalStates(BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_STATES)
            .maxPropertiesPerState(BlueprintDecodePolicy.DEFAULT_MAX_PROPERTIES_PER_STATE)
            .maxTotalProperties(BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_PROPERTIES)
            .maxDiscreteYawSteps(BlueprintDecodePolicy.DEFAULT_MAX_DISCRETE_YAW_STEPS)
            .maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(cellPayloadBytes)
            .maxTileEntityPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_TILE_ENTITY_PAYLOAD_BYTES)
            .maxDecompressedTileEntityPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES)
            .maxManifestEntries(manifestEntries)
            .build();
    }

    @Test
    public void 截断载荷必须拒绝而不是产生半成品() throws Exception {
        byte[] encoded = encode(SemanticBlueprintFixtures.blueprint());
        byte[] truncated = new byte[encoded.length - 1];
        System.arraycopy(encoded, 0, truncated, 0, truncated.length);

        try {
            QzbpCodec.read(new ByteArrayInputStream(truncated), SemanticBlueprintFixtures.policy());
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage() != null);
            return;
        }
        throw new AssertionError("截断 QZBP 应拒绝");
    }

    private static Blueprint read(byte[] encoded) throws IOException {
        return QzbpCodec.read(new ByteArrayInputStream(encoded), SemanticBlueprintFixtures.policy());
    }

    private static byte[] captureMarker(String cause, int localIndex, int cellKind, int reasonKind) {
        byte[] causeBytes = cause.getBytes(StandardCharsets.UTF_8);
        int causeLengthOffset = cellKind == 1 ? 2 : 3;
        byte[] marker = new byte[causeLengthOffset + causeBytes.length + 1];
        marker[0] = (byte) localIndex;
        marker[1] = (byte) cellKind;
        if (cellKind == 2) marker[2] = (byte) reasonKind;
        marker[causeLengthOffset] = (byte) causeBytes.length;
        System.arraycopy(causeBytes, 0, marker, causeLengthOffset + 1, causeBytes.length);
        return marker;
    }

    private static byte[] replaceByte(byte[] source, byte[] marker, int offset, int value) {
        int position = indexOf(source, marker);
        assertTrue("未找到捕获 wire marker", position >= 0);
        byte[] result = source.clone();
        result[position + offset] = (byte) value;
        return result;
    }

    private static byte[] replaceBytes(byte[] source, byte[] marker, int offset, byte[] replacement) {
        int position = indexOf(source, marker);
        assertTrue("未找到捕获 wire marker", position >= 0);
        int start = position + offset;
        byte[] result = new byte[source.length - 1 + replacement.length];
        System.arraycopy(source, 0, result, 0, start);
        System.arraycopy(replacement, 0, result, start, replacement.length);
        System.arraycopy(source, start + 1, result, start + replacement.length,
            source.length - start - 1);
        return result;
    }

    private static byte[] varUInt(long value) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        while ((value & ~0x7FL) != 0L) {
            output.write((int) ((value & 0x7FL) | 0x80L));
            value >>>= 7;
        }
        output.write((int) value);
        return output.toByteArray();
    }

    private static int indexOf(byte[] source, byte[] target) {
        for (int start = 0; start <= source.length - target.length; start++) {
            if (Arrays.equals(target, Arrays.copyOfRange(source, start, start + target.length))) return start;
        }
        return -1;
    }

    private static byte[] encode(Blueprint blueprint) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(blueprint, output, SemanticBlueprintFixtures.policy());
        return output.toByteArray();
    }

    /** 保持测试中的局部坐标含义集中，避免把 volume 排列细节散到断言中。 */
    private static final class CubicCellIndex {
        private static int local(int index) { return index; }
    }
}
