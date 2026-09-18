package club.heiqi.qz_architect.blueprint.placement;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;

/**
 * 放置游标给出的一个格：变换后的目标状态 ＋ 随附 TE 数据（变换无法表达时为「不支持」）。
 *
 * <p><b>为什么在核心</b>：这张格是<b>放置流水线的输入语义</b>（「这一格要变成什么」），不是平台细节；
 * 它此前挂在平台类 {@code integration.minecraft.TransformedPlacementCursor.Slot} 上，导致核心的
 * {@link ScopedPlacementCursor} 反过来 import 平台包——那是核心目录里唯一一条「核心 → 平台」依赖，
 * 也正是「放置流水线无法在纯 JVM 里驱动」的根因（游标类型是具体平台类，注入不了替身）。</p>
 */
public final class PlacementSlot {

    private static final PlacementSlot UNSUPPORTED = new PlacementSlot(null, null);

    private final BlueprintState state;
    private final TileEntityData tileEntityData;

    private PlacementSlot(BlueprintState state, TileEntityData tileEntityData) {
        this.state = state;
        this.tileEntityData = tileEntityData;
    }

    /**
     * @param state          变换后的目标状态
     * @param tileEntityData 随状态一起变换的 TE 数据（可为 null）
     * @return 可放置的格
     */
    public static PlacementSlot supported(BlueprintState state, TileEntityData tileEntityData) {
        if (state == null) {
            throw new IllegalArgumentException("Supported slot needs a state");
        }
        return new PlacementSlot(state, tileEntityData);
    }

    /** @return 变换无法表达该格（例如插件状态缺原版语义属性） */
    public static PlacementSlot unsupported() {
        return UNSUPPORTED;
    }

    /** @return 是否可放置 */
    public boolean isSupported() {
        return state != null;
    }

    /** @return 目标状态；不支持时抛错 */
    public BlueprintState getState() {
        if (!isSupported()) {
            throw new IllegalStateException("Unsupported slot has no target state");
        }
        return state;
    }

    /** @return 随附 TE 数据（可为 null） */
    public TileEntityData getTileEntityData() {
        return tileEntityData;
    }
}