package club.heiqi.qz_architect.blueprint.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldDomain;

public class PlacementPrimitivesTest {

    @Test
    public void boundsPreserveInclusiveDimensionsCentersAndWorldLimits() {
        RegionBounds bounds = RegionBounds.at(-1, 10, 15, 17, 3, 18);

        assertEquals(-1, bounds.minX());
        assertEquals(15, bounds.maxX());
        assertEquals(12, bounds.maxY());
        assertEquals(32, bounds.maxZ());
        assertEquals(17L, bounds.sizeX());
        assertEquals(3L, bounds.sizeY());
        assertEquals(18L, bounds.sizeZ());
        assertEquals(7.5D, bounds.centerX(), 0.0D);
        assertEquals(11.5D, bounds.centerY(), 0.0D);
        assertEquals(24.0D, bounds.centerZ(), 0.0D);
        assertEquals(-1, MinecraftWorldDomain.minChunkX(bounds));
        assertEquals(0, MinecraftWorldDomain.maxChunkX(bounds));
        assertEquals(0, MinecraftWorldDomain.minChunkZ(bounds));
        assertEquals(2, MinecraftWorldDomain.maxChunkZ(bounds));

        RegionBounds moved = bounds.move(2, -3, 4);
        assertEquals(1, moved.minX());
        assertEquals(7, moved.minY());
        assertEquals(19, moved.minZ());
        assertEquals(bounds.sizeX(), moved.sizeX());
        assertEquals(bounds.sizeY(), moved.sizeY());
        assertEquals(bounds.sizeZ(), moved.sizeZ());

        assertThrows(IllegalArgumentException.class, () -> MinecraftWorldDomain.at(
            MinecraftWorldDomain.MAX_WORLD_XZ, 0, 0, 2, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> MinecraftWorldDomain.at(0, 255, 0, 1, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> MinecraftWorldDomain.current().requireContains(
            RegionBounds.at(MinecraftWorldDomain.MIN_WORLD_XZ, 0, 0, 1, 1, 1).move(-1, 0, 0)));
    }

    @Test
    public void geometryUsesTheSuppliedDomainAndRejectsArithmeticOverflow() {
        RegionBounds tall = RegionBounds.at(0, -64, 0, 1, 384, 1);
        WorldDomain otherHost = new WorldDomain(RegionBounds.at(-100, -128, -100, 201, 640, 201), 7);
        assertSame(tall, otherHost.requireContains(tall));
        assertThrows(IllegalArgumentException.class, () -> MinecraftWorldDomain.current().requireContains(tall));
        assertThrows(IllegalArgumentException.class, () -> RegionBounds.at(1, 0, 0, Long.MAX_VALUE, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> RegionBounds.at(Integer.MAX_VALUE, 0, 0, 2, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> RegionBounds.at(Integer.MIN_VALUE, 0, 0, 1, 1, 1).move(-1, 0, 0));
        assertEquals(1L, RegionBounds.at(Integer.MAX_VALUE, 0, 0, 1, 1, 1).sizeX());
    }

    @Test
    public void initialBoundsAreInFrontWithFeetAlignedToTheBottom() {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:front"), "Front", 3, 4, 5);
        RegionBounds bounds = MinecraftWorldDomain.inFrontOf(10.5D, 64.75D, 20.5D, 0.0F, header);

        assertEquals(64, bounds.minY());
        assertEquals(3L, bounds.sizeX());
        assertEquals(4L, bounds.sizeY());
        assertEquals(5L, bounds.sizeZ());
        assertEquals(10.5D, bounds.centerX(), 0.0D);
        assertEquals(25.5D, bounds.centerZ(), 0.0D);
    }

    @Test
    public void cursorUsesXThenZThenYAndNeverNeedsCellPadding() throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:cursor"), "Cursor", 17, 2, 17);
        BlueprintState first = state("first");
        BlueprintState second = state("second");
        BlueprintState third = state("third");
        BlueprintState fourth = state("fourth");
        Blueprint blueprint = Blueprint.builder(header)
            .append(cellWith(first, 0, 0, 0))
            .append(cellWith(second, 0, 0, 0))
            .append(cellWith(third, 0, 0, 0))
            .append(cellWith(fourth, 0, 0, 0))
            .build();
        BlueprintStateCursor cursor = new BlueprintStateCursor(blueprint);

        assertEquals(17L * 2L * 17L, cursor.getVolume());
        assertEquals(16L, cursor.localX(16));
        assertEquals(1L, cursor.localZ(17));
        assertEquals(1L, cursor.localY(17L * 17L));
        assertSame(first, cursor.getState(linear(0, 0, 0)));
        assertSame(second, cursor.getState(linear(16, 0, 0)));
        assertSame(third, cursor.getState(linear(0, 0, 16)));
        assertSame(fourth, cursor.getState(linear(16, 0, 16)));
        assertSame(BlueprintState.empty(), cursor.getState(linear(15, 1, 15)));
        assertThrows(IndexOutOfBoundsException.class, () -> cursor.getState(cursor.getVolume()));
        assertThrows(IndexOutOfBoundsException.class, () -> cursor.getState(17, 0, 0));
    }

    @Test
    public void placementDecodeRequiresOneBoundedCompleteQzbpFrame() throws Exception {
        Blueprint blueprint = Blueprint.builder(
            new BlueprintHeader(ContentId.parse("test:decode"), "Decode", 1, 1, 1))
            .append(emptyCell())
            .build();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(blueprint, output);
        byte[] encoded = output.toByteArray();

        assertEquals(blueprint, PlacementBlueprints.decode(encoded));
        byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
        assertThrows(BlueprintFormatException.class, () -> PlacementBlueprints.decode(trailing));
        assertThrows(BlueprintFormatException.class, () -> PlacementBlueprints.decode(new byte[0]));
    }

    private static long linear(int x, int y, int z) {
        return ((long) y * 17L + z) * 17L + x;
    }

    private static BlueprintState state(String path) {
        return BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse("test:" + path),
            new ContentId[0],
            new StateValue[0]);
    }

    private static CubicCell cellWith(BlueprintState state, int x, int y, int z) {
        int contentIndex = CubicCell.localIndex(x, y, z);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == contentIndex ? 1 : 0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze());
    }

    private static CubicCell emptyCell() {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
    }
}
