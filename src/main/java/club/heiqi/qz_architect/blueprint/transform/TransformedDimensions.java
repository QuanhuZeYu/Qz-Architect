package club.heiqi.qz_architect.blueprint.transform;

/** Immutable positive dimensions after an orthogonal transform. */
public final class TransformedDimensions {

    private final long sizeX;
    private final long sizeY;
    private final long sizeZ;

    public TransformedDimensions(long sizeX, long sizeY, long sizeZ) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            throw new IllegalArgumentException("Transformed dimensions must be positive");
        }
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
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

    public long sizeX() {
        return sizeX;
    }

    public long sizeY() {
        return sizeY;
    }

    public long sizeZ() {
        return sizeZ;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof TransformedDimensions)) {
            return false;
        }
        TransformedDimensions that = (TransformedDimensions) other;
        return sizeX == that.sizeX && sizeY == that.sizeY && sizeZ == that.sizeZ;
    }

    @Override
    public int hashCode() {
        int result = Long.hashCode(sizeX);
        result = 31 * result + Long.hashCode(sizeY);
        result = 31 * result + Long.hashCode(sizeZ);
        return result;
    }

    @Override
    public String toString() {
        return "TransformedDimensions{" + sizeX + " x " + sizeY + " x " + sizeZ + '}';
    }
}
