package club.heiqi.qz_architect.blueprint.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.StateValue;

public class DenseBlueprintCellSourceTest {

    @Test
    public void oneBlockCallsSourceOnceAndPadsTheRestWithEmpty() throws Exception {
        BlueprintHeader header = header(1, 1, 1);
        BlueprintState stone = state("test:stone");
        List<String> calls = new ArrayList<String>();
        DenseBlueprintCellSource source = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> {
            calls.add(x + "," + y + "," + z);
            return stone;
        });

        CubicCell cell = source.getCell(0);

        assertEquals(1, calls.size());
        assertEquals("0,0,0", calls.get(0));
        assertEquals(2, cell.getPaletteCount());
        assertSame(BlueprintState.empty(), cell.getPaletteState(0));
        assertEquals(stone, cell.getPaletteState(1));
        assertEquals(1, cell.getPaletteId(0, 0, 0));
        assertEquals(0, cell.getPaletteId(1, 0, 0));
        assertEquals(0, cell.getPaletteId(15, 15, 15));
    }

    @Test
    public void paletteUsesFirstAppearanceOrderAndReusesEqualStates() throws Exception {
        BlueprintState first = state("test:first");
        BlueprintState second = state("test:second");
        DenseBlueprintCellSource source = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(
            header(3, 1, 1),
            (x, y, z) -> x == 1 ? second : first);

        CubicCell cell = source.getCell(0);

        assertEquals(3, cell.getPaletteCount());
        assertEquals(first, cell.getPaletteState(1));
        assertEquals(second, cell.getPaletteState(2));
        assertEquals(1, cell.getPaletteId(0, 0, 0));
        assertEquals(2, cell.getPaletteId(1, 0, 0));
        assertEquals(1, cell.getPaletteId(2, 0, 0));
    }

    @Test
    public void canonicalCellIndexMapsToXThenZThenY() throws Exception {
        BlueprintHeader header = header(17, 17, 17);
        long[][] firstCoordinates = new long[8][];
        for (long cellIndex = 0; cellIndex < header.getCellCount(); cellIndex++) {
            final long current = cellIndex;
            DenseBlueprintCellSource source = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> {
                if (firstCoordinates[(int) current] == null) {
                    firstCoordinates[(int) current] = new long[] { x, y, z };
                }
                return BlueprintState.empty();
            });
            source.getCell(cellIndex);
        }

        assertCoordinates(firstCoordinates[0], 0, 0, 0);
        assertCoordinates(firstCoordinates[1], 16, 0, 0);
        assertCoordinates(firstCoordinates[2], 0, 0, 16);
        assertCoordinates(firstCoordinates[3], 16, 0, 16);
        assertCoordinates(firstCoordinates[4], 0, 16, 0);
        assertCoordinates(firstCoordinates[7], 16, 16, 16);
    }

    @Test
    public void fullCellSupports4096UniqueStatesWithShortIds() throws Exception {
        DenseBlueprintCellSource source = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(
            header(16, 16, 16),
            (x, y, z) -> state("test:block_" + ((y * 16L + z) * 16L + x)));

        CubicCell cell = source.getCell(0);

        assertEquals(4097, cell.getPaletteCount());
        assertFalse(cell.getPaletteState(4096).isEmpty());
        assertEquals(1, cell.getPaletteId(0));
        assertEquals(4096, cell.getPaletteId(CubicCell.VOLUME - 1));
        assertTrue(cell.getPaletteIds().usesShortBacking());
    }

    @Test
    public void sourceFailuresAndInvalidIndicesPropagate() {
        IOException failure = new IOException("source failed");
        DenseBlueprintCellSource throwing = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header(1, 1, 1), (x, y, z) -> {
            throw failure;
        });
        DenseBlueprintCellSource nullState = club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header(1, 1, 1), (x, y, z) -> null);

        assertSame(failure, assertThrows(IOException.class, () -> throwing.getCell(0)));
        assertThrows(NullPointerException.class, () -> nullState.getCell(0));
        assertThrows(IndexOutOfBoundsException.class, () -> throwing.getCell(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> throwing.getCell(1));
    }

    private static BlueprintHeader header(long sizeX, long sizeY, long sizeZ) {
        return new BlueprintHeader(ContentId.parse("test:capture"), "Capture", sizeX, sizeY, sizeZ);
    }

    private static BlueprintState state(String id) {
        return BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, ContentId.parse(id), new ContentId[0], new StateValue[0]);
    }

    private static void assertCoordinates(long[] actual, long x, long y, long z) {
        assertEquals(x, actual[0]);
        assertEquals(y, actual[1]);
        assertEquals(z, actual[2]);
    }
}
