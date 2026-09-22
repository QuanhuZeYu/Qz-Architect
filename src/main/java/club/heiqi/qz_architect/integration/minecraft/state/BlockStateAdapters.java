package club.heiqi.qz_architect.integration.minecraft.state;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/**
 * 方块状态适配的注册与查询中心（common 侧）。
 *
 * <p><b>自顶向下的分工</b>：{@link AdapterRegistry} 只提供"按索引键查贡献者"的通用机制；
 * 本类才是<b>这一层的语义入口</b>——它知道索引键是蓝图状态的类型（{@link ContentId}），
 * 知道没有贡献者时该给出什么结论（未适配，不猜），并且是唯一允许决定"谁先谁后"的地方。</p>
 *
 * <p><b>索引策略</b>：先按 {@code state.getType()} 精确命中索引；未命中再问兜底贡献者槽位。
 * 原版语义<b>不</b>占用兜底槽位——它由 {@code LegacyBlockStateAdapter} 在"无人接管"时直接兜底，
 * 这样"原版必须先注册才能工作"的隐式依赖不存在，第三方仍可独占兜底槽位。</p>
 *
 * <p><b>动态化</b>：注册在加载期完成，之后 {@link #freeze()} 关闭窗口；索引是惰性快照，
 * 内容 ID 集合变化时调 {@link #invalidate()} 重建。</p>
 */
public final class BlockStateAdapters {

    private static final AdapterRegistry<BlockStateAdapter> REGISTRY = AdapterRegistry.create("block-state");

    private BlockStateAdapters() {}

    /**
     * 注册一个按内容 ID 索引的状态适配插件。
     *
     * @param acceptedTypes 该插件负责的内容 ID（注册名形态，非空）
     * @param adapter       插件实例
     * @throws IllegalStateException 同一 ID 已有贡献者，或注册窗口已关闭
     */
    public static void register(Iterable<String> acceptedTypes, BlockStateAdapter adapter) {
        REGISTRY.register(acceptedTypes, adapter);
    }

    /**
     * 注册一个按内容 ID 索引的状态适配插件，并声明优先级。
     *
     * <p><b>接管原版方块就走这个入口</b>：整合包常见诉求是"给某个<b>原版</b>方块换行为"（箱子 /
     * 熔炉的 TE 处理等）。同 ID 默认优先级下不允许两个贡献者（避免静默覆盖导致"时好时坏"），
     * 但显式声明的更高优先级就是"我要接管这个 ID"的明示意图——不写优先级就接管不了，写了才算说清楚。</p>
     *
     * @param acceptedTypes 该插件负责的内容 ID（注册名形态，非空）
     * @param adapter       插件实例
     * @param priority      越大越优先；同 ID 上取最高者
     * @throws IllegalStateException 同一 ID 上已有同优先级贡献者，或注册窗口已关闭
     */
    public static void register(Iterable<String> acceptedTypes, BlockStateAdapter adapter, int priority) {
        REGISTRY.register(acceptedTypes, adapter, priority);
    }

    /** @return 默认优先级（不写优先级即用这个） */
    public static int defaultPriority() {
        return club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry.DEFAULT_PRIORITY;
    }

    /**
     * 注册一个兜底状态适配插件（没有更具体贡献者时使用）。
     *
     * @param adapter 插件实例
     * @throws IllegalStateException 同一实例重复注册，或注册窗口已关闭
     */
    public static void registerFallback(BlockStateAdapter adapter) {
        REGISTRY.registerFallback(adapter);
    }

    /** 关闭注册窗口（加载期末调用）；之后任何注册抛错。幂等。 */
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
     * 解析一个蓝图状态。
     *
     * @param state 非空状态
     * @return 支持时给出方块与 metadata；没有贡献者时返回 {@link BlockStateAdapter.Result#unsupported()}
     * @throws IOException 状态损坏（由贡献者抛出）
     */
    public static BlockStateAdapter.Result resolve(BlueprintState state) throws IOException {
        BlockStateAdapter.Result result = resolveIfRegistered(state);
        // 没有贡献者 → 未适配：如实回报，绝不猜一个近似方块
        return result == null ? BlockStateAdapter.Result.unsupported() : result;
    }

    /**
     * 解析一个蓝图状态，但<b>只在有贡献者时</b>返回结果。
     *
     * <p>与 {@link #resolve} 的区别是"无人接管"的表示：这里返回 {@code null}，让调用方决定回落策略。
     * 原版适配器正是这样用的——它自己就是那个"没人接管时的实现"，因此必须能区分
     * 「没有插件管这个 ID」与「插件明确说不支持」：前者应回落到原版语义，后者必须如实回报未适配，
     * 否则一个只接管少数 ID 的插件会把其余方块全部变成"不可放置"。</p>
     *
     * @param state 非空状态
     * @return 有贡献者时的解析结果；无贡献者时 {@code null}
     * @throws IOException 状态损坏（由贡献者抛出）
     */
    public static BlockStateAdapter.Result resolveIfRegistered(BlueprintState state) throws IOException {
        if (state == null || state.isEmpty()) {
            throw new IllegalArgumentException("Only non-empty blueprint states can be resolved");
        }
        BlockStateAdapter adapter = REGISTRY.lookup(state.getType().toString());
        if (adapter == null) {
            return null;
        }
        // 已接管内容 ID 的贡献者不支持此格式时，必须保留拒绝，不能视为无人接管。
        if (!adapter.supportsSchema(state.getSchema())) {
            return BlockStateAdapter.Result.unsupported();
        }
        BlockStateAdapter.Result result = adapter.resolve(state);
        return result == null ? BlockStateAdapter.Result.unsupported() : result;
    }

    /**
     * 诊断快照：当前注册了哪些状态适配。
     *
     * <p>这是"尽可能动态化"的可验证形态——用户能通过指令 / 日志看见注册表里到底有什么，
     * 而不是只能靠读代码推断。</p>
     *
     * @return 内容 ID → 贡献者描述（有序、不可变）
     */
    public static List<String> describe() {
        List<String> lines = new ArrayList<String>();
        for (java.util.Map.Entry<String, String> entry : REGISTRY.describe().entrySet()) {
            lines.add(entry.getKey() + " -> " + entry.getValue());
        }
        return java.util.Collections.unmodifiableList(lines);
    }
}
