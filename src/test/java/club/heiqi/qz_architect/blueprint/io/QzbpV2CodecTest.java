package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;

public class QzbpV2CodecTest {

    @Test
    public void v2RoundTripsPositionTileEntityDataAndDefendsBytes() throws Exception {
        TileEntityData data = new TileEntityData(new byte[] { 10, 0, 0, 0 });
        Blueprint blueprint = blueprint(cell(data));
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        QzbpCodec.write(blueprint, output);
        byte[] encoded = output.toByteArray();
        assertEquals(2, encoded[4]);
        Blueprint decoded = QzbpCodec.read(
            new ByteArrayInputStream(encoded),
            BlueprintDecodePolicy.permissive());

        assertEquals(blueprint, decoded);
        byte[] leaked = decoded.getCell(0).getTileEntity(0).getPayload();
        leaked[0] = 0;
        assertArrayEquals(new byte[] { 10, 0, 0, 0 }, decoded.getCell(0).getTileEntity(0).getPayload());
        byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
        assertThrows(BlueprintFormatException.class, () -> QzbpCodec.read(
            new ByteArrayInputStream(trailing), BlueprintDecodePolicy.permissive()));
    }

    @Test
    public void currentReaderRejectsV1() throws Exception {
        Blueprint blueprint = blueprint(cell(null));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(blueprint, output);
        byte[] oldVersion = output.toByteArray();
        oldVersion[4] = 1;

        assertThrows(BlueprintFormatException.class, () -> QzbpCodec.read(
            new ByteArrayInputStream(oldVersion),
            BlueprintDecodePolicy.permissive()));
    }

    @Test
    public void incrementalWriterMatchesCanonicalWholeBlueprintWriter() throws Exception {
        Blueprint blueprint = blueprint(cell(new TileEntityData(new byte[] { 10, 0, 0, 0 })));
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

    private static CubicCell cell(TileEntityData data) {
        BlueprintState state = BlueprintState.content(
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
                new TileEntityData[] { data });
    }
}
