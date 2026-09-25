package club.heiqi.qz_architect.client.render;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

public class PlacementScanContextTest {

    @Test
    public void everyOrthogonalPoseScansExactlyTheTransformedForwardAxis() {
        RegionBounds bounds = RegionBounds.at(10, 20, 30, 3, 5, 7);
        for (OrthogonalTransform transform : allTransforms()) {
            PlacementScanContext context = PlacementScanContext.from(transform, bounds);
            StateValue.Direction direction = transform.transformDirection(StateValue.Direction.NORTH);
            assertEquals(direction, context.axisDirection());
            assertEquals(expectedLayerCount(direction, bounds), context.layerCount());
            assertEquals(expectedStart(direction, bounds), context.axisStart());
            assertEquals(expectedStep(direction), context.axisStep());
            for (long layer = 0; layer < context.layerCount(); layer++) {
                assertEquals(context.axisStart() + context.axisStep() * layer,
                    context.axisCoordinate(layer));
            }
        }
        assertEquals(48, allTransforms().size());
    }

    @Test
    public void scanCoordinateStartsAtTheFirstLayerCenterForBothDirections() {
        RegionBounds bounds = RegionBounds.at(10, 20, 30, 3, 5, 7);
        for (OrthogonalTransform transform : allTransforms()) {
            PlacementScanContext context = PlacementScanContext.from(transform, bounds);
            double expectedStart = context.axisStart() + 0.5D;
            assertEquals(expectedStart, context.scanCoordinate(0.0D), 0.0D);
            assertEquals(expectedStart + context.axisStep() * context.layerCount() * 0.5D,
                context.scanCoordinate(0.5D), 0.0D);
        }
    }


    @Test
    public void symmetricBoundsStillReflectChangedPoseAxis() {
        RegionBounds bounds = RegionBounds.at(0, 0, 0, 8, 8, 8);
        PlacementScanContext north = PlacementScanContext.from(OrthogonalTransform.identity(), bounds);
        PlacementScanContext east = PlacementScanContext.from(OrthogonalTransform.quarterTurnY(), bounds);

        assertEquals(StateValue.Direction.NORTH, north.axisDirection());
        assertEquals(StateValue.Direction.EAST, east.axisDirection());
        assertEquals(8L, north.layerCount());
        assertEquals(8L, east.layerCount());
        assertEquals(north.axisStart(), bounds.maxZ());
        assertEquals(east.axisStart(), bounds.minX());
    }

    @Test
    public void normalizedPositionWrapsAndStaysWithinTheScanDomain() {
        RegionBounds bounds = RegionBounds.at(0, 0, 0, 2, 3, 4);
        PlacementScanContext context = PlacementScanContext.from(
            OrthogonalTransform.quarterTurnY(), bounds);
        long periodNanos = 2_400_000_000L;
        assertEquals(0.0D, context.normalizedPosition(0L, periodNanos), 0.0D);
        assertEquals(0.5D, context.normalizedPosition(1_200_000_000L, periodNanos), 0.0D);
        assertEquals(0.0D, context.normalizedPosition(periodNanos, periodNanos), 0.0D);
        assertTrue(context.normalizedPosition(-1L, periodNanos) >= 0.0D);
        assertTrue(context.normalizedPosition(-1L, periodNanos) < 1.0D);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNonPositiveAnimationPeriod() {
        PlacementScanContext.from(OrthogonalTransform.identity(),
            RegionBounds.at(0, 0, 0, 1, 1, 1)).normalizedPosition(0L, 0L);
    }

    private static long expectedLayerCount(StateValue.Direction direction, RegionBounds bounds) {
        switch (direction) {
            case DOWN:
            case UP:
                return bounds.sizeY();
            case NORTH:
            case SOUTH:
                return bounds.sizeZ();
            case WEST:
            case EAST:
                return bounds.sizeX();
            default:
                throw new AssertionError(direction);
        }
    }

    private static int expectedStart(StateValue.Direction direction, RegionBounds bounds) {
        switch (direction) {
            case DOWN: return bounds.maxY();
            case UP: return bounds.minY();
            case NORTH: return bounds.maxZ();
            case SOUTH: return bounds.minZ();
            case WEST: return bounds.maxX();
            case EAST: return bounds.minX();
            default: throw new AssertionError(direction);
        }
    }

    private static int expectedStep(StateValue.Direction direction) {
        switch (direction) {
            case DOWN:
            case NORTH:
            case WEST:
                return -1;
            case UP:
            case SOUTH:
            case EAST:
                return 1;
            default:
                throw new AssertionError(direction);
        }
    }

    private static Set<OrthogonalTransform> allTransforms() {
        OrthogonalTransform[] generators = {
            OrthogonalTransform.quarterTurnX(), OrthogonalTransform.quarterTurnY(),
            OrthogonalTransform.quarterTurnZ(), OrthogonalTransform.mirrorX() };
        Set<OrthogonalTransform> result = new HashSet<>();
        ArrayDeque<OrthogonalTransform> pending = new ArrayDeque<>();
        result.add(OrthogonalTransform.identity());
        pending.add(OrthogonalTransform.identity());
        while (!pending.isEmpty()) {
            OrthogonalTransform current = pending.removeFirst();
            for (OrthogonalTransform generator : generators) {
                OrthogonalTransform next = current.then(generator);
                if (result.add(next)) pending.addLast(next);
            }
        }
        return result;
    }
}
