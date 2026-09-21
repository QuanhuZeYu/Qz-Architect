package club.heiqi.qz_architect.integration.minecraft.material;

import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;

/**
 * 材料成本扩展点的注册与查询中心（common 侧）。
 *
 * <p><b>与状态适配同构</b>：同一个 {@link AdapterRegistry} 机制、同样的索引键（内容 ID）、
 * 同样的 fail-fast 与优先级通道、同样的显式冻结窗口——扩展点只是"谁来贡献"不同，机制不重复实现。</p>
 *
 * <p><b>索引键是方块的内容 ID</b>（{@code ResolvedState} 的方块注册名）：插件按注册名声明自己负责
 * 哪些方块。没有贡献者时返回 null，由调用方回落到原版计价表——这与状态适配的"无人接管即回落原版"
 * 是同一套取舍。</p>
 */
public final class MaterialCostAdapters {

    private static final AdapterRegistry<MaterialCostAdapter> REGISTRY =
        AdapterRegistry.create("material-cost");

    private MaterialCostAdapters() {}

    /**
     * 注册一个按方块注册名索引的计价插件（默认优先级）。
     *
     * @param acceptedTypes 该插件负责的方块注册名（非空）
     * @param adapter       插件实例
     * @throws IllegalStateException    同一注册名上已有同优先级贡献者，或注册窗口已关闭
     * @throws IllegalArgumentException 入参为空
     */
    public static void register(Iterable<String> acceptedTypes, MaterialCostAdapter adapter) {
        REGISTRY.register(acceptedTypes, adapter);
    }

    /**
     * 注册一个按方块注册名索引的计价插件，并声明优先级。
     *
     * <p>同优先级冲突 fail-fast，不静默覆盖；但因为<b>原版映射表不在本注册表里</b>（它是无人接管
     * 时的回落分支，不是贡献者），所以按默认优先级注册一个原版方块<b>不会冲突</b>，直接生效。
     * 需要更高优先级的场景是"同一 ID 上已有别的贡献者"（此时必须显式声明接管）。</p>
     *
     * @param acceptedTypes 该插件负责的方块注册名
     * @param adapter       插件实例
     * @param priority      越大越优先
     * @throws IllegalStateException    同一注册名上已有同优先级贡献者，或注册窗口已关闭
     * @throws IllegalArgumentException 入参为空
     */
    public static void register(Iterable<String> acceptedTypes, MaterialCostAdapter adapter, int priority) {
        REGISTRY.register(acceptedTypes, adapter, priority);
    }

    /**
     * 注册一个兜底计价插件（没有按注册名命中时使用）。
     *
     * <p><b>兜底会接管全部未被按名接管的方块，包括所有原版方块</b>：原版映射表（草→泥土、
     * 双台阶→单台阶、门/床/告示牌重映射、点燃变体、"无物品形态即免费"等）不在本注册表里，它是
     * "无人接管"时的回落分支；一旦有兜底，凡是能查到计价请求的方块都不再走这条回落分支
     * （唯一的例外是<b>连 Forge 注册名都没有</b>的方块——那种方块查不到插件，生产中不可达）。
     * 因此注册兜底等于<b>整包自定义计价</b>，请确认这是想要的语义。</p>
     *
     * <p>可以有多个兜底，但查询只返回<b>第一个</b>；第二条及之后不会生效（诊断快照会把它们
     * 全部列出，便于发现"注册了却没用上"）。</p>
     *
     * @param adapter 插件实例
     * @throws IllegalStateException 同一实例重复注册，或注册窗口已关闭
     */
    public static void registerFallback(MaterialCostAdapter adapter) {
        REGISTRY.registerFallback(adapter);
    }

    /** 关闭注册窗口（加载期末调用）。幂等。 */
    public static void freeze() {
        REGISTRY.freeze();
    }

    /** @return 注册窗口是否已关闭 */
    public static boolean isFrozen() {
        return REGISTRY.isFrozen();
    }

    /** 运行期变化水位；不可当作跨重启内容签名。 */
    public static long revision() {
        return REGISTRY.revision();
    }

    /** 规则、配置和贡献映射的稳定摘要；存在未签名贡献时返回 null。 */
    public static String semanticFingerprint() {
        return REGISTRY.semanticFingerprint();
    }

    /** 让惰性索引与语义摘要失效；内容、规则或有效配置改变后必须调用。 */
    public static void invalidate() {
        REGISTRY.invalidate();
    }

    /**
     * 查询某个方块注册名的计价插件。
     *
     * @param blockRegistryName 方块注册名
     * @return 插件；无人接管时为 null（调用方回落原版计价）
     */
    public static MaterialCostAdapter lookup(String blockRegistryName) {
        return REGISTRY.lookup(blockRegistryName);
    }

    /**
     * 诊断快照：当前注册了哪些计价插件。
     *
     * @return 注册名 → 贡献者描述（有序、不可变），兜底以 {@code <fallback>} 结尾
     */
    public static java.util.Map<String, String> describe() {
        return REGISTRY.describe();
    }
}
