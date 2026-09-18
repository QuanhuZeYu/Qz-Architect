package club.heiqi.qz_architect.integration.minecraft;

/**
 * 测试源内的桥：把 {@code MinecraftTileEntityDataAdapter} 里包内可见的预算接缝暴露给同包用例。
 *
 * <p>生产可见性不变（不为了让测试够得着而把方法改 public）：桥只做转发，且只转发那两个"纯函数"式接缝
 * ——{@code storageByteBudget(wireLimit, limits)} 与 {@code bindingLimit(wireLimit, limits)}。用例通过它
 * 传一个与运行态不同的 wire 值，从而把"预算与绑定项必须来自同一个传入值、不得内部重读运行态"这条
 * 不变量钉成断言（此前改回去全量用例无一响应，独立审查实测）。</p>
 */
public final class AdapterSeamTestBridge {

    private AdapterSeamTestBridge() {}

    /** @return 当前运行态路径的限额对象（{@code [depth, bytes]} + 来源） */
    public static Object runtimeLimits() {
        return MinecraftTileEntityDataAdapter.runtimeLimitsForTest();
    }

    /** @see MinecraftTileEntityDataAdapter#storageByteBudget(int, Object) 语义：min(wire, limits.bytes) */
    public static int storageByteBudget(int wireLimit, Object limits) {
        return MinecraftTileEntityDataAdapter.storageByteBudget(wireLimit,
            (MinecraftTileEntityDataAdapter.EffectiveLimits) limits);
    }

    /** @return 写出预算"被谁绑住"的来源描述 */
    public static String bindingLimit(int wireLimit, Object limits) {
        return MinecraftTileEntityDataAdapter.bindingLimit(wireLimit,
            (MinecraftTileEntityDataAdapter.EffectiveLimits) limits);
    }
}
