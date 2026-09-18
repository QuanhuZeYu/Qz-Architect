package club.heiqi.qz_architect.integration.minecraft;

/**
 * 测试源内的桥：把 {@code MinecraftTileEntityDataAdapter} 里包内可见的预算接缝暴露给同包用例。
 *
 * <p>生产可见性不变（不为了让测试够得着而把方法改 public）：桥只做转发，转发的是两个"纯函数"式接缝
 * ——{@code storageByteBudget(int, EffectiveLimits)} 与 {@code bindingLimit(int, EffectiveLimits)}，
 * 以及 {@code effectiveLimitsForTest()}（它本身是对生产 {@code effectiveLimits()} 的委托）。用例传一个与
 * 运行态<b>不同</b>的 wire 值调它们，从而把"预算与绑定项必须来自同一个传入值、不得内部重读运行态"钉成
 * 断言（此前把实现改回去，全量用例无一响应，独立审查实测）。</p>
 */
public final class AdapterSeamTestBridge {

    private AdapterSeamTestBridge() {}

    /** @see MinecraftTileEntityDataAdapter#storageByteBudget(int, MinecraftTileEntityDataAdapter.EffectiveLimits) */
    public static int storageByteBudget(int wireLimit, Object limits) {
        return MinecraftTileEntityDataAdapter.storageByteBudget(wireLimit,
            (MinecraftTileEntityDataAdapter.EffectiveLimits) limits);
    }

    /** @see MinecraftTileEntityDataAdapter#bindingLimit(int, MinecraftTileEntityDataAdapter.EffectiveLimits) */
    public static String bindingLimit(int wireLimit, Object limits) {
        return MinecraftTileEntityDataAdapter.bindingLimit(wireLimit,
            (MinecraftTileEntityDataAdapter.EffectiveLimits) limits);
    }

    /**
     * @param limits 接缝返回的限额对象
     * @return 深度上限的来源描述（用于分辨"运行态键"与"实例固定值"这两种来源）
     */
    public static String depthBinding(Object limits) {
        return ((MinecraftTileEntityDataAdapter.EffectiveLimits) limits).depthBinding();
    }
}
