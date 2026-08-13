package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;

/** Random and canonical linear access over the logical blueprint AABB, excluding cell padding. */
public final class BlueprintStateCursor {

    private final Blueprint blueprint;
    private final BlueprintHeader header;
    private final long volume;

    public BlueprintStateCursor(Blueprint blueprint) {
        this.blueprint = Objects.requireNonNull(blueprint, "blueprint");
        header = blueprint.getHeader();
        try {
            volume = Math.multiplyExact(Math.multiplyExact(header.getSizeX(), header.getSizeZ()), header.getSizeY());
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Blueprint logical volume exceeds long range", exception);
        }
    }

    public long getVolume() {
        return volume;
    }

    public long localX(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex % header.getSizeX();
    }

    public long localZ(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex / header.getSizeX() % header.getSizeZ();
    }

    public long localY(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex / header.getSizeX() / header.getSizeZ();
    }

    public BlueprintState getState(long linearIndex) {
        return getState(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    public BlueprintState getState(long localX, long localY, long localZ) {
        return cellAt(localX, localY, localZ).getState(
            (int) (localX % CubicCell.EDGE),
            (int) (localY % CubicCell.EDGE),
            (int) (localZ % CubicCell.EDGE));
    }

    public TileEntityData getTileEntityData(long linearIndex) {
        return getTileEntityData(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    public TileEntityData getTileEntityData(long localX, long localY, long localZ) {
        CubicCell cell = cellAt(localX, localY, localZ);
        return cell.getTileEntity(CubicCell.localIndex(
            (int) (localX % CubicCell.EDGE),
            (int) (localY % CubicCell.EDGE),
            (int) (localZ % CubicCell.EDGE)));
    }

    private CubicCell cellAt(long localX, long localY, long localZ) {
        requireCoordinate(localX, header.getSizeX(), "x");
        requireCoordinate(localY, header.getSizeY(), "y");
        requireCoordinate(localZ, header.getSizeZ(), "z");

        long cellX = localX / CubicCell.EDGE;
        long cellY = localY / CubicCell.EDGE;
        long cellZ = localZ / CubicCell.EDGE;
        long cellIndex = (cellY * header.getCellCountZ() + cellZ) * header.getCellCountX() + cellX;
        return blueprint.getCell(cellIndex);
    }

    private void requireLinearIndex(long linearIndex) {
        if (linearIndex < 0 || linearIndex >= volume) {
            throw new IndexOutOfBoundsException("Blueprint linear index: " + linearIndex);
        }
    }

    private static void requireCoordinate(long coordinate, long size, String axis) {
        if (coordinate < 0 || coordinate >= size) {
            throw new IndexOutOfBoundsException("Blueprint local " + axis + " coordinate: " + coordinate);
        }
    }
}
