package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.ComponentData;

public class QzbpV2CodecTest {

    @Test
    public void v2RoundTripsPositionTileEntityDataAndDefendsBytes() throws Exception {
        ComponentData data = new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, new byte[] { 10, 0, 0, 0 });
        Blueprint blueprint = blueprint(cell(data));
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        QzbpCodec.write(blueprint, output);
        byte[] encoded = output.toByteArray();
        assertEquals("第 5 字节是格式版本（magic 之后）", 3, encoded[4]);
        Blueprint decoded = QzbpCodec.read(
            new ByteArrayInputStream(encoded),
            BlueprintDecodePolicy.permissive());

        assertEquals(blueprint, decoded);
        byte[] leaked = decoded.getCell(0).getComponents(0)[0].getPayload();
        leaked[0] = 0;
        assertArrayEquals(new byte[] { 10, 0, 0, 0 }, decoded.getCell(0).getComponents(0)[0].getPayload());
        byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
        assertThrows(BlueprintFormatException.class, () -> QzbpCodec.read(
            new ByteArrayInputStream(trailing), BlueprintDecodePolicy.permissive()));
    }

    /**
     * 旧格式版本必须被明确拒绝（实验阶段不背兼容包袱）：v1/v2 都没有放置原点字段，
     * 读进来只能"猜"一个锚点，那是静默行为分叉，所以直接报不支持的版本。
     */
    @Test
    public void currentReaderRejectsOlderFormatVersions() throws Exception {
        Blueprint blueprint = blueprint(cell(null));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(blueprint, output);
        byte[] current = output.toByteArray();

        for (byte older : new byte[] { 1, 2 }) {
            byte[] oldVersion = Arrays.copyOf(current, current.length);
            oldVersion[4] = older;
            assertThrows("版本 " + older + " 必须被拒绝", BlueprintFormatException.class, () -> QzbpCodec.read(
                new ByteArrayInputStream(oldVersion),
                BlueprintDecodePolicy.permissive()));
        }
    }

    /** 放置原点必须原样往返，且不影响 cell 区（只有 header 变长）。 */
    @Test
    public void headerRoundTripsPlacementOrigin() throws Exception {
        BlueprintHeader header = new BlueprintHeader(
            ContentId.parse("test:origin"), "Origin", 5, 6, 7, 4L, 5L, 6L);
        Blueprint blueprint = Blueprint.builder(header).append(emptyCell()).build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        QzbpCodec.write(blueprint, output);
        Blueprint decoded = QzbpCodec.read(
            new ByteArrayInputStream(output.toByteArray()),
            BlueprintDecodePolicy.permissive());

        assertEquals(4L, decoded.getHeader().getOriginX());
        assertEquals(5L, decoded.getHeader().getOriginY());
        assertEquals(6L, decoded.getHeader().getOriginZ());
        assertEquals(blueprint, decoded);
    }

    private static CubicCell emptyCell() {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
    }

    @Test
    public void incrementalWriterMatchesCanonicalWholeBlueprintWriter() throws Exception {
        Blueprint blueprint = blueprint(cell(new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, new byte[] { 10, 0, 0, 0 })));
        ByteArrayOutputStream whole = new ByteArrayOutputStream();
        ByteArrayOutputStream incremental = new ByteArrayOutputStream();

        QzbpCodec.write(blueprint, whole);
        QzbpCodec.StreamingWriter writer = QzbpCodec.streamingWriter(blueprint.getHeader(), incremental);
        writer.append(blueprint.getCell(0));
        writer.complete();

        assertArrayEquals(whole.toByteArray(), incremental.toByteArray());
        assertThrows(IllegalStateException.class, () -> writer.append(blueprint.getCell(0)));
    }

    private static Blueprint blueprint(CubicCell cell) {
        return Blueprint.builder(new BlueprintHeader(ContentId.parse("test:tile"), "Tile", 1, 1, 1))
            .append(cell)
            .build();
    }

    private static CubicCell cell(ComponentData data) {
        BlueprintState state = BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse("test:block"),
            new ContentId[0],
            new StateValue[0]);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == 0 ? 1 : 0);
        }
        return data == null
            ? new CubicCell(new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze())
            : new CubicCell(
                new BlueprintState[] { BlueprintState.empty(), state },
                ids.freeze(),
                new int[] { 0 },
                new ComponentData[][] { { data } });
    }
}
