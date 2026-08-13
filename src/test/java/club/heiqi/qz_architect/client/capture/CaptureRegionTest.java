package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class CaptureRegionTest {

    @Test
    public void reverseCornersProduceAnInclusiveRegion() {
        CaptureRegion region = CaptureRegion.between(10, 20, 30, 7, 18, 25);

        assertEquals(4L, region.sizeX());
        assertEquals(3L, region.sizeY());
        assertEquals(6L, region.sizeZ());
        assertEquals(7, region.minX());
        assertEquals(18, region.minY());
        assertEquals(25, region.minZ());
        assertEquals(10, region.maxX());
        assertEquals(20, region.maxY());
        assertEquals(30, region.maxZ());
        assertEquals(7, region.worldX(0));
        assertEquals(10, region.worldX(3));
        assertEquals(18, region.worldY(0));
        assertEquals(20, region.worldY(2));
        assertEquals(25, region.worldZ(0));
        assertEquals(30, region.worldZ(5));
    }

    @Test
    public void oneBlockRegionHasUnitDimensions() {
        CaptureRegion region = CaptureRegion.between(-1, 0, 1, -1, 0, 1);

        assertEquals(1L, region.sizeX());
        assertEquals(1L, region.sizeY());
        assertEquals(1L, region.sizeZ());
        assertEquals(-1, region.worldX(0));
        assertEquals(0, region.worldY(0));
        assertEquals(1, region.worldZ(0));
    }

    @Test
    public void negativeCoordinatesUseFloorChunkBoundaries() {
        CaptureRegion region = CaptureRegion.between(-17, 0, -16, 16, 0, 15);

        assertEquals(-2, region.minChunkX());
        assertEquals(1, region.maxChunkX());
        assertEquals(-1, region.minChunkZ());
        assertEquals(0, region.maxChunkZ());
    }

    @Test
    public void intExtremeDimensionsRemainPositiveLongs() {
        CaptureRegion region = CaptureRegion.between(
            Integer.MIN_VALUE,
            Integer.MIN_VALUE,
            Integer.MIN_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE);

        assertEquals(4_294_967_296L, region.sizeX());
        assertEquals(4_294_967_296L, region.sizeY());
        assertEquals(4_294_967_296L, region.sizeZ());
        assertEquals(Integer.MIN_VALUE, region.worldX(0));
        assertEquals(Integer.MAX_VALUE, region.worldX(4_294_967_295L));
        assertThrows(IndexOutOfBoundsException.class, () -> region.worldX(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> region.worldX(4_294_967_296L));
    }

}
