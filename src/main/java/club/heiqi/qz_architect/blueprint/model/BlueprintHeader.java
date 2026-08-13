package club.heiqi.qz_architect.blueprint.model;

import java.util.Objects;

/** Immutable local-AABB blueprint metadata and derived cell dimensions. */
public final class BlueprintHeader {

    private final ContentId id;
    private final String name;
    private final long sizeX;
    private final long sizeY;
    private final long sizeZ;
    private final long cellCountX;
    private final long cellCountY;
    private final long cellCountZ;
    private final long cellCount;

    public BlueprintHeader(ContentId id, String name, long sizeX, long sizeY, long sizeZ) {
        this.id = Objects.requireNonNull(id, "id");
        StateValue.requireStrictUnicode(name, "name");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Blueprint name must not be empty");
        }
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            throw new IllegalArgumentException("Blueprint dimensions must be positive");
        }
        this.name = name;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        cellCountX = cellCountForDimension(sizeX);
        cellCountY = cellCountForDimension(sizeY);
        cellCountZ = cellCountForDimension(sizeZ);
        try {
            cellCount = Math.multiplyExact(Math.multiplyExact(cellCountX, cellCountZ), cellCountY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Derived blueprint cell count exceeds long range", exception);
        }
    }

    public ContentId getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public long getSizeX() {
        return sizeX;
    }

    public long getSizeY() {
        return sizeY;
    }

    public long getSizeZ() {
        return sizeZ;
    }

    public long getCellCountX() {
        return cellCountX;
    }

    public long getCellCountY() {
        return cellCountY;
    }

    public long getCellCountZ() {
        return cellCountZ;
    }

    public long getCellCount() {
        return cellCount;
    }

    public long getCellX(long cellIndex) {
        requireCellIndex(cellIndex);
        return cellIndex % cellCountX;
    }

    public long getCellZ(long cellIndex) {
        requireCellIndex(cellIndex);
        return cellIndex / cellCountX % cellCountZ;
    }

    public long getCellY(long cellIndex) {
        requireCellIndex(cellIndex);
        return cellIndex / cellCountX / cellCountZ;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof BlueprintHeader)) {
            return false;
        }
        BlueprintHeader that = (BlueprintHeader) other;
        return sizeX == that.sizeX
            && sizeY == that.sizeY
            && sizeZ == that.sizeZ
            && id.equals(that.id)
            && name.equals(that.name);
    }

    @Override
    public int hashCode() {
        int result = 31 * id.hashCode() + name.hashCode();
        result = 31 * result + hashLong(sizeX);
        result = 31 * result + hashLong(sizeY);
        result = 31 * result + hashLong(sizeZ);
        return result;
    }

    @Override
    public String toString() {
        return id + " (" + sizeX + 'x' + sizeY + 'x' + sizeZ + ')';
    }

    private static long cellCountForDimension(long size) {
        return (size - 1) / CubicCell.EDGE + 1;
    }

    private static int hashLong(long value) {
        return (int) (value ^ value >>> 32);
    }

    private void requireCellIndex(long cellIndex) {
        if (cellIndex < 0 || cellIndex >= cellCount) {
            throw new IndexOutOfBoundsException("Cell index: " + cellIndex);
        }
    }
}
