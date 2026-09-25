package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 打开前校验的增量内容游标：普通状态在每 cell 内只交付一次，带组件的位置逐一交付。
 * 去重只覆盖实际出现的无组件内容，不能用裸调色板替代带组件内容的校验。
 * 缓存只驻留当前 cell 的调色板大小，随 cell 切换释放，不跨加载或注册表快照复用。
 */
public final class BlueprintContentCursor {

    private static final ComponentData[] NO_COMPONENTS = new ComponentData[0];
    private final Blueprint blueprint;
    private long cellIndex;
    private CubicCell cell;
    private boolean[] visited;
    private int localIndex;
    private int componentEntry;

    public BlueprintContentCursor(Blueprint blueprint) {
        this.blueprint = Objects.requireNonNull(blueprint, "blueprint");
    }

    public boolean isDone() {
        return cellIndex >= blueprint.getCellCount();
    }

    /** @return 当前 cell 的下一个完整内容；该 cell 耗尽返回 null，让调用方检查时间预算。 */
    public BlueprintContent nextInCell() {
        while (cellIndex < blueprint.getCellCount()) {
            if (cell == null) {
                cell = blueprint.getCell(cellIndex);
                visited = new boolean[cell.getPaletteCount()];
                localIndex = 0;
                componentEntry = 0;
            }
            while (localIndex < CubicCell.VOLUME) {
                int index = localIndex++;
                int paletteId = cell.getPaletteId(index);
                BlueprintState state = cell.getPaletteState(paletteId);
                if (componentEntry < cell.getComponentPositionCount()
                    && cell.getComponentLocalIndex(componentEntry) == index) {
                    return new BlueprintContent(state, cell.getComponentsByEntry(componentEntry++));
                }
                if (!state.isEmpty() && !visited[paletteId]) {
                    visited[paletteId] = true;
                    return new BlueprintContent(state, NO_COMPONENTS);
                }
            }
            cellIndex++;
            cell = null;
            visited = null;
            return null;
        }
        return null;
    }
}
