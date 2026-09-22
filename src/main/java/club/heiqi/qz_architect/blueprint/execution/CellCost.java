package club.heiqi.qz_architect.blueprint.execution;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/**
 * 阶段保留的逻辑字节成本，覆盖数组、字符串及模型节点，不冒称特定 JVM 的精确堆大小。
 * 编码预算另外预留输入成本的副本空间和输出增长峰值；计数用精确算术，溢出不得绕过限制。
 */
public final class CellCost {
    public static final long BASE = 128L + 32L * CubicCell.VOLUME;
    private CellCost() {}
    private static long add(long a, long b) { return Math.addExact(a, b); }
    private static long text(String value) { return value == null ? 0L : add(128L, Math.multiplyExact(4L, value.length())); }
    private static long id(ContentId value) { return add(128L, Math.multiplyExact(2L, text(value.toString()))); }
    private static long schema(SchemaRef value) { return add(128L, id(value.getFormatId())); }
    public static long state(BlueprintState state) {
        if (state.isEmpty()) return 0L;
        long total = add(128L, add(schema(state.getSchema()), id(state.getType())));
        for (int i = 0; i < state.getPropertyCount(); i++) {
            StateValue value = state.getPropertyValue(i);
            total = add(total, add(256L, id(state.getPropertyKey(i))));
            if (value.getKind() == StateValue.Kind.TOKEN) total = add(total, text(value.getToken()));
        }
        return total;
    }
    public static long component(ComponentData data) {
        return add(128L, add(data.size(), add(id(data.getId()), add(schema(data.getSchema()), text(data.getSourceFormat())))));
    }
    public static long cell(CubicCell cell) {
        long total = BASE;
        for (int i = 0; i < cell.getPaletteCount(); i++) total = add(total, state(cell.getPaletteState(i)));
        for (int i = 0; i < cell.getComponentPositionCount(); i++) {
            for (int j = 0; j < cell.getComponentCountByEntry(i); j++) {
                total = add(total, add(128L, component(cell.getComponentByEntry(i, j))));
            }
        }
        return total;
    }
}
