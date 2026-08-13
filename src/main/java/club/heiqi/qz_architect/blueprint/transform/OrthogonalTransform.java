package club.heiqi.qz_architect.blueprint.transform;

import java.util.Arrays;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.StateValue;

/**
 * Immutable three-dimensional signed permutation matrix.
 *
 * <p>Minecraft coordinates are +X east, +Y up, and +Z south. Qz quarter turns have fixed gameplay
 * semantics: X maps up to north, Y maps north to east, and Z maps east to down.
 */
public final class OrthogonalTransform {

    private static final int MATRIX_LENGTH = 9;
    private static final int DIRECTION_MASK = 0x3F;

    private static final OrthogonalTransform IDENTITY = new OrthogonalTransform(new byte[] {
        1, 0, 0,
        0, 1, 0,
        0, 0, 1 });
    private static final OrthogonalTransform QUARTER_TURN_X = new OrthogonalTransform(new byte[] {
        1, 0, 0,
        0, 0, 1,
        0, -1, 0 });
    private static final OrthogonalTransform QUARTER_TURN_Y = new OrthogonalTransform(new byte[] {
        0, 0, -1,
        0, 1, 0,
        1, 0, 0 });
    private static final OrthogonalTransform QUARTER_TURN_Z = new OrthogonalTransform(new byte[] {
        0, 1, 0,
        -1, 0, 0,
        0, 0, 1 });
    private static final OrthogonalTransform MIRROR_X = new OrthogonalTransform(new byte[] {
        -1, 0, 0,
        0, 1, 0,
        0, 0, 1 });
    private static final OrthogonalTransform MIRROR_Y = new OrthogonalTransform(new byte[] {
        1, 0, 0,
        0, -1, 0,
        0, 0, 1 });
    private static final OrthogonalTransform MIRROR_Z = new OrthogonalTransform(new byte[] {
        1, 0, 0,
        0, 1, 0,
        0, 0, -1 });

    private final byte[] matrix;

    public OrthogonalTransform(byte[] rowMajor) {
        Objects.requireNonNull(rowMajor, "rowMajor");
        if (rowMajor.length != MATRIX_LENGTH) {
            throw new IllegalArgumentException("Orthogonal transform must contain exactly 9 elements");
        }
        this.matrix = rowMajor.clone();
        validate(this.matrix);
    }

    public OrthogonalTransform(int[] rowMajor) {
        Objects.requireNonNull(rowMajor, "rowMajor");
        if (rowMajor.length != MATRIX_LENGTH) {
            throw new IllegalArgumentException("Orthogonal transform must contain exactly 9 elements");
        }
        this.matrix = new byte[MATRIX_LENGTH];
        for (int index = 0; index < MATRIX_LENGTH; index++) {
            int value = rowMajor[index];
            if (value < -1 || value > 1) {
                throw new IllegalArgumentException("Matrix elements must be -1, 0, or 1");
            }
            matrix[index] = (byte) value;
        }
        validate(this.matrix);
    }

    public OrthogonalTransform(
        int m00,
        int m01,
        int m02,
        int m10,
        int m11,
        int m12,
        int m20,
        int m21,
        int m22) {
        this(new int[] { m00, m01, m02, m10, m11, m12, m20, m21, m22 });
    }

    public static OrthogonalTransform decode(byte[] rowMajor) {
        return new OrthogonalTransform(rowMajor);
    }

    public static OrthogonalTransform fromRowMajor(byte[] rowMajor) {
        return new OrthogonalTransform(rowMajor);
    }

    public static OrthogonalTransform fromRowMajor(int[] rowMajor) {
        return new OrthogonalTransform(rowMajor);
    }

    public static OrthogonalTransform identity() {
        return IDENTITY;
    }

    public static OrthogonalTransform quarterTurnX() {
        return QUARTER_TURN_X;
    }

    public static OrthogonalTransform quarterTurnY() {
        return QUARTER_TURN_Y;
    }

    public static OrthogonalTransform quarterTurnZ() {
        return QUARTER_TURN_Z;
    }

    public static OrthogonalTransform mirrorX() {
        return MIRROR_X;
    }

    public static OrthogonalTransform mirrorY() {
        return MIRROR_Y;
    }

    public static OrthogonalTransform mirrorZ() {
        return MIRROR_Z;
    }

    public int get(int row, int column) {
        if (row < 0 || row >= 3 || column < 0 || column >= 3) {
            throw new IndexOutOfBoundsException("Matrix row and column must be in [0, 3)");
        }
        return matrix[row * 3 + column];
    }

    public int getRowMajor(int index) {
        if (index < 0 || index >= MATRIX_LENGTH) {
            throw new IndexOutOfBoundsException("Matrix index must be in [0, 9)");
        }
        return matrix[index];
    }

    public byte[] toByteArray() {
        return matrix.clone();
    }

    public int[] toIntArray() {
        int[] result = new int[MATRIX_LENGTH];
        for (int index = 0; index < MATRIX_LENGTH; index++) {
            result[index] = matrix[index];
        }
        return result;
    }

    /** Returns the composition which applies this transform first and {@code next} second. */
    public OrthogonalTransform then(OrthogonalTransform next) {
        Objects.requireNonNull(next, "next");
        int[] result = new int[MATRIX_LENGTH];
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                int value = 0;
                for (int inner = 0; inner < 3; inner++) {
                    value = Math.addExact(
                        value,
                        Math.multiplyExact(next.get(row, inner), get(inner, column)));
                }
                result[row * 3 + column] = value;
            }
        }
        return new OrthogonalTransform(result);
    }

    public OrthogonalTransform inverse() {
        int[] result = new int[MATRIX_LENGTH];
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                result[row * 3 + column] = get(column, row);
            }
        }
        return new OrthogonalTransform(result);
    }

    public int determinant() {
        return get(0, 0) * (get(1, 1) * get(2, 2) - get(1, 2) * get(2, 1))
            - get(0, 1) * (get(1, 0) * get(2, 2) - get(1, 2) * get(2, 0))
            + get(0, 2) * (get(1, 0) * get(2, 1) - get(1, 1) * get(2, 0));
    }

    public boolean isIdentity() {
        return equals(IDENTITY);
    }

    public TransformedDimensions transformDimensions(long sizeX, long sizeY, long sizeZ) {
        long[] sizes = requireDimensions(sizeX, sizeY, sizeZ);
        return new TransformedDimensions(
            sizes[sourceAxis(0)],
            sizes[sourceAxis(1)],
            sizes[sourceAxis(2)]);
    }

    public long[] transformPosition(long x, long y, long z, long sizeX, long sizeY, long sizeZ) {
        long[] sizes = requireDimensions(sizeX, sizeY, sizeZ);
        long[] coordinates = { x, y, z };
        requireCoordinates(coordinates, sizes);
        long[] result = new long[3];
        for (int row = 0; row < 3; row++) {
            int source = sourceAxis(row);
            result[row] = get(row, source) > 0
                ? coordinates[source]
                : Math.subtractExact(Math.subtractExact(sizes[source], 1L), coordinates[source]);
        }
        return result;
    }

    public long[] inversePosition(long x, long y, long z, long sizeX, long sizeY, long sizeZ) {
        TransformedDimensions transformed = transformDimensions(sizeX, sizeY, sizeZ);
        return inverse().transformPosition(
            x,
            y,
            z,
            transformed.getSizeX(),
            transformed.getSizeY(),
            transformed.getSizeZ());
    }

    public StateValue.Direction transformDirection(StateValue.Direction direction) {
        Objects.requireNonNull(direction, "direction");
        int[] vector = directionVector(direction);
        int transformedX = transformVectorComponent(0, vector);
        int transformedY = transformVectorComponent(1, vector);
        int transformedZ = transformVectorComponent(2, vector);
        return vectorDirection(transformedX, transformedY, transformedZ);
    }

    public StateValue.Axis transformAxis(StateValue.Axis axis) {
        Objects.requireNonNull(axis, "axis");
        int source = axis.getCode();
        for (int row = 0; row < 3; row++) {
            if (get(row, source) != 0) {
                return StateValue.Axis.fromCode(row);
            }
        }
        throw new AssertionError("Validated matrix lost an axis");
    }

    public int transformDirectionMask(int mask) {
        if ((mask & ~DIRECTION_MASK) != 0) {
            throw new IllegalArgumentException("Direction mask may only use bits 0 through 5");
        }
        int result = 0;
        for (StateValue.Direction direction : StateValue.Direction.values()) {
            if ((mask & 1 << direction.getCode()) != 0) {
                StateValue.Direction transformed = transformDirection(direction);
                result |= 1 << transformed.getCode();
            }
        }
        return result;
    }

    /** Transforms a clockwise yaw whose index zero points north. */
    public long transformDiscreteYaw(long stepCount, long index) {
        if (stepCount <= 0 || stepCount % 4L != 0L || index < 0 || index >= stepCount) {
            throw new IllegalArgumentException("Discrete yaw must have a valid quarter-divisible step count and index");
        }
        if (transformDirection(StateValue.Direction.UP) != StateValue.Direction.UP) {
            throw new IllegalArgumentException("Discrete yaw cannot represent a transformed vertical axis");
        }
        long quarter = stepCount / 4L;
        long northIndex = horizontalYawIndex(transformDirection(StateValue.Direction.NORTH), quarter);
        long eastIndex = horizontalYawIndex(transformDirection(StateValue.Direction.EAST), quarter);
        long orientation = Math.floorMod(eastIndex - northIndex, stepCount) == quarter ? 1L : -1L;
        if (orientation > 0L) {
            return northIndex >= stepCount - index
                ? northIndex - (stepCount - index)
                : northIndex + index;
        }
        return northIndex >= index ? northIndex - index : stepCount - (index - northIndex);
    }

    @Override
    public boolean equals(Object other) {
        return this == other
            || other instanceof OrthogonalTransform
                && Arrays.equals(matrix, ((OrthogonalTransform) other).matrix);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(matrix);
    }

    @Override
    public String toString() {
        return "OrthogonalTransform" + Arrays.toString(matrix);
    }

    private int sourceAxis(int outputAxis) {
        for (int source = 0; source < 3; source++) {
            if (get(outputAxis, source) != 0) {
                return source;
            }
        }
        throw new AssertionError("Validated matrix lost an axis");
    }

    private int transformVectorComponent(int row, int[] vector) {
        int result = 0;
        for (int column = 0; column < 3; column++) {
            result = Math.addExact(result, Math.multiplyExact(get(row, column), vector[column]));
        }
        return result;
    }

    private static long[] requireDimensions(long sizeX, long sizeY, long sizeZ) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            throw new IllegalArgumentException("Source dimensions must be positive");
        }
        return new long[] { sizeX, sizeY, sizeZ };
    }

    private static void requireCoordinates(long[] coordinates, long[] sizes) {
        for (int axis = 0; axis < 3; axis++) {
            if (coordinates[axis] < 0 || coordinates[axis] >= sizes[axis]) {
                throw new IndexOutOfBoundsException("Position is outside the source dimensions");
            }
        }
    }

    private static int[] directionVector(StateValue.Direction direction) {
        switch (direction) {
            case DOWN:
                return new int[] { 0, -1, 0 };
            case UP:
                return new int[] { 0, 1, 0 };
            case NORTH:
                return new int[] { 0, 0, -1 };
            case SOUTH:
                return new int[] { 0, 0, 1 };
            case WEST:
                return new int[] { -1, 0, 0 };
            case EAST:
                return new int[] { 1, 0, 0 };
            default:
                throw new AssertionError(direction);
        }
    }

    private static StateValue.Direction vectorDirection(int x, int y, int z) {
        if (x == 1 && y == 0 && z == 0) {
            return StateValue.Direction.EAST;
        }
        if (x == -1 && y == 0 && z == 0) {
            return StateValue.Direction.WEST;
        }
        if (x == 0 && y == 1 && z == 0) {
            return StateValue.Direction.UP;
        }
        if (x == 0 && y == -1 && z == 0) {
            return StateValue.Direction.DOWN;
        }
        if (x == 0 && y == 0 && z == 1) {
            return StateValue.Direction.SOUTH;
        }
        if (x == 0 && y == 0 && z == -1) {
            return StateValue.Direction.NORTH;
        }
        throw new AssertionError("Validated matrix produced a non-direction vector");
    }

    private static long horizontalYawIndex(StateValue.Direction direction, long quarter) {
        switch (direction) {
            case NORTH: return 0L;
            case EAST: return quarter;
            case SOUTH: return quarter * 2L;
            case WEST: return quarter * 3L;
            default: throw new IllegalArgumentException("Yaw direction is not horizontal: " + direction);
        }
    }

    private static void validate(byte[] matrix) {
        int[] columnCounts = new int[3];
        for (int row = 0; row < 3; row++) {
            int rowCount = 0;
            for (int column = 0; column < 3; column++) {
                byte value = matrix[row * 3 + column];
                if (value < -1 || value > 1) {
                    throw new IllegalArgumentException("Matrix elements must be -1, 0, or 1");
                }
                if (value != 0) {
                    rowCount++;
                    columnCounts[column]++;
                }
            }
            if (rowCount != 1) {
                throw new IllegalArgumentException("Each matrix row must contain exactly one non-zero element");
            }
        }
        for (int count : columnCounts) {
            if (count != 1) {
                throw new IllegalArgumentException("Each matrix column must contain exactly one non-zero element");
            }
        }
    }
}
