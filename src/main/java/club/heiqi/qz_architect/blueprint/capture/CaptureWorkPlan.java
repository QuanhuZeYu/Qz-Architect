package club.heiqi.qz_architect.blueprint.capture;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.execution.WorkPlan;
import club.heiqi.qz_architect.blueprint.execution.WorkSlice;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/** 复用 header 的 cell 序与边界裁剪；工作域为蓝图局部坐标，不预建全域表。 */
public final class CaptureWorkPlan implements WorkPlan {
    private final BlueprintHeader header;
    public CaptureWorkPlan(BlueprintHeader header) { this.header = Objects.requireNonNull(header, "header"); }
    @Override public long sliceCount() { return header.getCellCount(); }
    @Override public WorkSlice slice(long ordinal) {
        long x = Math.multiplyExact(header.getCellX(ordinal), CubicCell.EDGE);
        long y = Math.multiplyExact(header.getCellY(ordinal), CubicCell.EDGE);
        long z = Math.multiplyExact(header.getCellZ(ordinal), CubicCell.EDGE);
        return new WorkSlice(ordinal, x, y, z,
            Math.min(header.getSizeX() - 1L, x + CubicCell.EDGE - 1L),
            Math.min(header.getSizeY() - 1L, y + CubicCell.EDGE - 1L),
            Math.min(header.getSizeZ() - 1L, z + CubicCell.EDGE - 1L));
    }
}
