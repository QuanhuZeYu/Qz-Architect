package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** Random and canonical linear access over the logical blueprint AABB, excluding cell padding. */
public final class BlueprintStateCursor {

    private final CellSource blueprint;
    private final BlueprintHeader header;
    private final long volume;

    public BlueprintStateCursor(CellSource blueprint) {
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

    /** @throws java.io.IOException 来源按需读取失败 */
    public BlueprintState getState(long linearIndex) throws java.io.IOException {
        return getState(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    /** @throws java.io.IOException 来源按需读取失败 */
    public BlueprintState getState(long localX, long localY, long localZ) throws java.io.IOException {
        return cellAt(localX, localY, localZ).getState(
            (int) (localX % CubicCell.EDGE),
            (int) (localY % CubicCell.EDGE),
            (int) (localZ % CubicCell.EDGE));
    }

    /** @throws java.io.IOException 来源按需读取失败 */
    public ComponentData[] getComponents(long linearIndex) throws java.io.IOException {
        return getComponents(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    /** @throws java.io.IOException 来源按需读取失败 */
    public ComponentData[] getComponents(long localX, long localY, long localZ) throws java.io.IOException {
        CubicCell cell = cellAt(localX, localY, localZ);
        return cell.getComponents(CubicCell.localIndex(
            (int) (localX % CubicCell.EDGE),
            (int) (localY % CubicCell.EDGE),
            (int) (localZ % CubicCell.EDGE)));
    }

    public BlueprintContent getContent(long linearIndex) throws java.io.IOException {
        return getContent(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    public BlueprintContent getContent(long x, long y, long z) throws java.io.IOException {
        return new BlueprintContent(getState(x, y, z), getComponents(x, y, z));
    }

    private CubicCell cellAt(long localX, long localY, long localZ) throws java.io.IOException {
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
