package club.heiqi.qz_architect.blueprint.transform;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.StateValue;

public class OrthogonalTransformTest {

    @Test
    public void factoriesFreezeMinecraftQuarterTurnConvention() {
        assertTrue(OrthogonalTransform.identity().isIdentity());
        assertEquals(1, OrthogonalTransform.identity().determinant());
        assertEquals(-1, OrthogonalTransform.mirrorX().determinant());
        assertEquals(StateValue.Direction.EAST,
            OrthogonalTransform.quarterTurnY().transformDirection(StateValue.Direction.NORTH));
        assertEquals(StateValue.Direction.NORTH,
            OrthogonalTransform.quarterTurnX().transformDirection(StateValue.Direction.UP));
        assertEquals(StateValue.Direction.DOWN,
            OrthogonalTransform.quarterTurnZ().transformDirection(StateValue.Direction.EAST));

        OrthogonalTransform fourTurns = OrthogonalTransform.quarterTurnY()
            .then(OrthogonalTransform.quarterTurnY())
            .then(OrthogonalTransform.quarterTurnY())
            .then(OrthogonalTransform.quarterTurnY());
        assertTrue(fourTurns.isIdentity());
        assertEquals(StateValue.Direction.SOUTH,
            OrthogonalTransform.quarterTurnY().then(OrthogonalTransform.quarterTurnY())
                .transformDirection(StateValue.Direction.NORTH));
    }

    @Test
    public void generatorsProduceExactlyTheClosedFortyEightElementGroup() {
        Set<OrthogonalTransform> group = allTransforms();
        assertEquals(48, group.size());

        for (OrthogonalTransform first : group) {
            assertValid(first);
            assertTrue(first.determinant() == 1 || first.determinant() == -1);
            assertTrue(first.then(first.inverse()).isIdentity());
            assertTrue(first.inverse().then(first).isIdentity());
            for (OrthogonalTransform second : group) {
                assertTrue(group.contains(first.then(second)));
            }
        }
    }

    @Test
    public void everyTransformIsABijectionForAsymmetricDimensions() {
        for (OrthogonalTransform transform : allTransforms()) {
            TransformedDimensions dimensions = transform.transformDimensions(3, 2, 4);
            assertEquals(24L, Math.multiplyExact(
                Math.multiplyExact(dimensions.getSizeX(), dimensions.getSizeY()), dimensions.getSizeZ()));
            Set<String> outputs = new HashSet<>();
            for (long y = 0; y < 2; y++) {
                for (long z = 0; z < 4; z++) {
                    for (long x = 0; x < 3; x++) {
                        long[] output = transform.transformPosition(x, y, z, 3, 2, 4);
                        assertTrue(outputs.add(Arrays.toString(output)));
                        assertArrayEquals(new long[] { x, y, z },
                            transform.inversePosition(output[0], output[1], output[2], 3, 2, 4));
                    }
                }
            }
            assertEquals(24, outputs.size());
        }
    }

    @Test
    public void compositionAppliesThisBeforeNext() {
        OrthogonalTransform first = OrthogonalTransform.quarterTurnY();
        OrthogonalTransform next = OrthogonalTransform.mirrorX();
        StateValue.Direction direction = StateValue.Direction.NORTH;

        assertEquals(next.transformDirection(first.transformDirection(direction)),
            first.then(next).transformDirection(direction));
        long[] intermediate = first.transformPosition(2, 1, 3, 3, 2, 4);
        TransformedDimensions intermediateDimensions = first.transformDimensions(3, 2, 4);
        long[] expected = next.transformPosition(
            intermediate[0],
            intermediate[1],
            intermediate[2],
            intermediateDimensions.getSizeX(),
            intermediateDimensions.getSizeY(),
            intermediateDimensions.getSizeZ());
        assertArrayEquals(expected, first.then(next).transformPosition(2, 1, 3, 3, 2, 4));
    }

    @Test
    public void directionsAxesAndMasksFollowTheMatrix() {
        OrthogonalTransform turn = OrthogonalTransform.quarterTurnY();
        assertEquals(StateValue.Direction.EAST, turn.transformDirection(StateValue.Direction.NORTH));
        assertEquals(StateValue.Direction.WEST, turn.transformDirection(StateValue.Direction.SOUTH));
        assertEquals(StateValue.Direction.NORTH, turn.transformDirection(StateValue.Direction.WEST));
        assertEquals(StateValue.Direction.SOUTH, turn.transformDirection(StateValue.Direction.EAST));
        assertEquals(StateValue.Direction.UP, turn.transformDirection(StateValue.Direction.UP));
        assertEquals(StateValue.Axis.Z, turn.transformAxis(StateValue.Axis.X));
        assertEquals(StateValue.Axis.Y, turn.transformAxis(StateValue.Axis.Y));
        assertEquals(StateValue.Axis.X, turn.transformAxis(StateValue.Axis.Z));

        int sourceMask = bit(StateValue.Direction.NORTH) | bit(StateValue.Direction.UP);
        int expectedMask = bit(StateValue.Direction.EAST) | bit(StateValue.Direction.UP);
        assertEquals(expectedMask, turn.transformDirectionMask(sourceMask));
        assertEquals(0x3F, OrthogonalTransform.mirrorZ().transformDirectionMask(0x3F));
        assertThrows(IllegalArgumentException.class, () -> turn.transformDirectionMask(0x40));
        assertThrows(NullPointerException.class, () -> turn.transformDirection(null));
        assertThrows(NullPointerException.class, () -> turn.transformAxis(null));
    }

    @Test
    public void discreteYawUsesNorthZeroAndClockwiseIndices() {
        assertEquals(4L, OrthogonalTransform.quarterTurnY().transformDiscreteYaw(16L, 0L));
        assertEquals(0L, OrthogonalTransform.quarterTurnY().transformDiscreteYaw(16L, 12L));
        assertEquals(12L, OrthogonalTransform.mirrorX().transformDiscreteYaw(16L, 4L));
        assertEquals(1L, OrthogonalTransform.mirrorX().transformDiscreteYaw(16L, 15L));
        assertThrows(IllegalArgumentException.class,
            () -> OrthogonalTransform.quarterTurnX().transformDiscreteYaw(16L, 0L));
        assertThrows(IllegalArgumentException.class,
            () -> OrthogonalTransform.identity().transformDiscreteYaw(6L, 0L));
    }

    @Test
    public void matricesAndDimensionsAreStrictImmutableValues() {
        byte[] encoded = { 1, 0, 0, 0, 1, 0, 0, 0, 1 };
        OrthogonalTransform transform = OrthogonalTransform.decode(encoded);
        encoded[0] = -1;
        assertTrue(transform.isIdentity());
        byte[] copy = transform.toByteArray();
        assertNotSame(copy, transform.toByteArray());
        copy[0] = -1;
        assertTrue(transform.isIdentity());
        assertArrayEquals(new int[] { 1, 0, 0, 0, 1, 0, 0, 0, 1 }, transform.toIntArray());
        assertEquals(1, transform.get(1, 1));
        assertEquals(1, transform.getRowMajor(8));
        assertEquals(transform, OrthogonalTransform.fromRowMajor(transform.toIntArray()));
        assertEquals(transform.hashCode(), OrthogonalTransform.identity().hashCode());
        assertFalse(transform.toString().isEmpty());

        TransformedDimensions dimensions = new TransformedDimensions(4, 3, 2);
        assertEquals(new TransformedDimensions(4, 3, 2), dimensions);
        assertEquals(dimensions.hashCode(), new TransformedDimensions(4, 3, 2).hashCode());
        assertEquals(4L, dimensions.sizeX());
        assertEquals(3L, dimensions.sizeY());
        assertEquals(2L, dimensions.sizeZ());
        assertFalse(dimensions.toString().isEmpty());
    }

    @Test
    public void malformedMatricesDimensionsAndCoordinatesAreRejected() {
        assertThrows(NullPointerException.class, () -> new OrthogonalTransform((byte[]) null));
        assertThrows(IllegalArgumentException.class, () -> new OrthogonalTransform(new byte[8]));
        assertThrows(IllegalArgumentException.class,
            () -> new OrthogonalTransform(new int[] { 2, 0, 0, 0, 1, 0, 0, 0, 1 }));
        assertThrows(IllegalArgumentException.class,
            () -> new OrthogonalTransform(new int[] { 1, 1, 0, 0, 0, 1, 0, 0, 1 }));
        assertThrows(IllegalArgumentException.class,
            () -> new OrthogonalTransform(new int[] { 1, 0, 0, 1, 0, 0, 0, 1, 0 }));
        assertThrows(IndexOutOfBoundsException.class, () -> OrthogonalTransform.identity().get(3, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> OrthogonalTransform.identity().getRowMajor(9));
        assertThrows(IllegalArgumentException.class,
            () -> OrthogonalTransform.identity().transformDimensions(0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TransformedDimensions(1, -1, 1));
        assertThrows(IndexOutOfBoundsException.class,
            () -> OrthogonalTransform.identity().transformPosition(-1, 0, 0, 1, 1, 1));
        assertThrows(IndexOutOfBoundsException.class,
            () -> OrthogonalTransform.identity().transformPosition(1, 0, 0, 1, 1, 1));
        assertThrows(IndexOutOfBoundsException.class,
            () -> OrthogonalTransform.mirrorX().inversePosition(3, 0, 0, 3, 2, 4));
    }

    @Test
    public void maximumLongDimensionDoesNotOverflowMirroredPosition() {
        long[] transformed = OrthogonalTransform.mirrorX()
            .transformPosition(0, 0, 0, Long.MAX_VALUE, 1, 1);
        assertArrayEquals(new long[] { Long.MAX_VALUE - 1L, 0, 0 }, transformed);
        assertArrayEquals(new long[] { 0, 0, 0 }, OrthogonalTransform.mirrorX()
            .inversePosition(transformed[0], transformed[1], transformed[2], Long.MAX_VALUE, 1, 1));
    }

    private static Set<OrthogonalTransform> allTransforms() {
        OrthogonalTransform[] generators = {
            OrthogonalTransform.quarterTurnX(),
            OrthogonalTransform.quarterTurnY(),
            OrthogonalTransform.quarterTurnZ(),
            OrthogonalTransform.mirrorX() };
        Set<OrthogonalTransform> result = new HashSet<>();
        ArrayDeque<OrthogonalTransform> pending = new ArrayDeque<>();
        result.add(OrthogonalTransform.identity());
        pending.add(OrthogonalTransform.identity());
        while (!pending.isEmpty()) {
            OrthogonalTransform current = pending.removeFirst();
            for (OrthogonalTransform generator : generators) {
                OrthogonalTransform next = current.then(generator);
                if (result.add(next)) {
                    pending.addLast(next);
                }
            }
        }
        return result;
    }

    private static void assertValid(OrthogonalTransform transform) {
        for (int row = 0; row < 3; row++) {
            int nonZero = 0;
            for (int column = 0; column < 3; column++) {
                int value = transform.get(row, column);
                assertTrue(value >= -1 && value <= 1);
                if (value != 0) {
                    nonZero++;
                }
            }
            assertEquals(1, nonZero);
        }
        for (int column = 0; column < 3; column++) {
            int nonZero = 0;
            for (int row = 0; row < 3; row++) {
                if (transform.get(row, column) != 0) {
                    nonZero++;
                }
            }
            assertEquals(1, nonZero);
        }
    }

    private static int bit(StateValue.Direction direction) {
        return 1 << direction.getCode();
    }
}
