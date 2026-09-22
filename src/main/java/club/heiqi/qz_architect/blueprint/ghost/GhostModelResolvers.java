package club.heiqi.qz_architect.blueprint.ghost;

import java.util.List;

import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;

/**
 * 幽灵模型扩展点的<b>注册式实现</b>：按内容 ID 命中的贡献者优先，之后依次尝试兜底贡献者。
 *
 * <p><b>复用既有抽象</b>：{@link GhostModelResolver} 与 {@link GhostModelContext} 本来就是
 * "给一个格子、画出四边形网格或明确拒绝"的契约，因此扩展点直接落在它们之上——不另造上下文、
 * 不把客户端类型搬进 core（core 因此保持零 MC 依赖）；注册机制复用
 * {@link AdapterRegistry}，不写第二套注册表。</p>
 *
 * <p><b>顺序语义</b>：先按 {@code state.getType()} 精确命中；未命中或该贡献者拒绝时，再按注册顺序
 * 问兜底（内置原版形状适配是兜底之一，第三方兜底排在其后）。全部拒绝即返回"未适配"
 * （上层如实计数并画洋红线框）。</p>
 *
 * <p><b>可注册数量无上限</b>：按内容 ID 建索引，查询是 O(1) 命中 + 兜底顺序扫描；加插件不需要改核心
 * 代码（用户 2026-09-17 裁定的"无上限添加适配"）。</p>
 */
public final class GhostModelResolvers implements GhostModelResolver {

    private final AdapterRegistry<GhostModelResolver> registry;

    public GhostModelResolvers() { registry = AdapterRegistry.create("ghost-model"); }

    private GhostModelResolvers(AdapterRegistry<GhostModelResolver> registry) { this.registry = registry; }

    /** 为一次预览装配独立模型闭包，复用既有索引与兜底顺序。 */
    public GhostModelResolvers bind(java.util.function.Function<GhostModelResolver, GhostModelResolver> binder) {
        return new GhostModelResolvers(registry.bind(binder));
    }

    /**
     * 注册一个按内容 ID 索引的模型贡献者。
     *
     * @param acceptedTypes 该贡献者负责的内容 ID（注册名形态，非空）
     * @param resolver      贡献者
     * @throws IllegalStateException    同一 ID 已有贡献者（不静默覆盖），或注册窗口已关闭
     * @throws IllegalArgumentException 入参为空
     */
    public void register(Iterable<String> acceptedTypes, GhostModelResolver resolver) {
        registry.register(acceptedTypes, resolver);
    }

    /**
     * 注册一个按内容 ID 索引的模型贡献者，并声明优先级。
     *
     * <p>接管<b>已被内置实现或其它插件占用</b>的 ID（最常见的是原版方块）必须显式给出更高优先级：
     * 同 ID 同优先级会 fail-fast，因为静默覆盖在同一整合包里表现为"时好时坏"。</p>
     *
     * @param acceptedTypes 该贡献者负责的内容 ID
     * @param resolver      贡献者
     * @param priority      越大越优先；同 ID 上取最高者
     * @throws IllegalStateException 同一 ID 上已有同优先级贡献者，或注册窗口已关闭
     */
    public void register(Iterable<String> acceptedTypes, GhostModelResolver resolver, int priority) {
        registry.register(acceptedTypes, resolver, priority);
    }

    /** @return 默认优先级（不写优先级即用这个） */
    public static int defaultPriority() {
        return AdapterRegistry.DEFAULT_PRIORITY;
    }

    /**
     * 注册一个兜底贡献者（按内容 ID 的贡献者都拒绝时才轮到它）。
     *
     * <p>内置原版形状适配通过这个入口注册——它要处理"注册表里任意原版方块"，无法预先枚举内容 ID。</p>
     *
     * @param resolver 贡献者
     * @throws IllegalStateException 同一实例重复注册，或注册窗口已关闭
     */
    public void registerFallback(GhostModelResolver resolver) {
        registry.registerFallback(resolver);
    }

    /** 关闭注册窗口（加载期末调用）。幂等。 */
    public void freeze() {
        registry.freeze();
    }

    /** @return 注册窗口是否已关闭 */
    public boolean isFrozen() {
        return registry.isFrozen();
    }

    /** 让惰性索引失效（内容 ID 集合变化后调用）。 */
    public void invalidate() {
        registry.invalidate();
    }

    /**
     * @return 诊断快照：内容 ID → 贡献者描述（有序、不可变），兜底以 {@code <fallback>} 结尾
     */
    public java.util.Map<String, String> describe() {
        return registry.describe();
    }

    @Override
    public boolean append(GhostModelContext context, GhostMesh.Builder output) {
        GhostModelResolver indexed = registry.lookup(context.getState().getType().toString());
        if (indexed != null && indexed.append(context, output)) {
            return true;
        }
        // 兜底要按顺序逐个问：AdapterRegistry.lookup 只返回第一个兜底，而模型解析必须在
        // "第一个兜底也拒绝"时继续问后面的（内置原版排第一，第三方兜底在后）
        List<GhostModelResolver> fallbacks = registry.fallbacks();
        for (int index = 0; index < fallbacks.size(); index++) {
            if (fallbacks.get(index).append(context, output)) {
                return true;
            }
        }
        return false;
    }
}
