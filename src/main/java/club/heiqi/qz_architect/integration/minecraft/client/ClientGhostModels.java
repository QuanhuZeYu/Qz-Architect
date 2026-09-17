package club.heiqi.qz_architect.integration.minecraft.client;

import club.heiqi.qz_architect.blueprint.ghost.GhostModelResolver;
import club.heiqi.qz_architect.blueprint.ghost.GhostModelResolvers;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/**
 * 客户端幽灵模型扩展点的装配点（client-only）。
 *
 * <p><b>分层</b>：注册机制在 core（{@link GhostModelResolvers}，零 MC 依赖），本类只负责把
 * <b>内置的原版形状适配</b>装成兜底贡献者，并把注册入口暴露给第三方。</p>
 *
 * <p><b>冻结时机</b>：<b>首次查询时冻结</b>——注册必须在第一次渲染预览之前完成（实践上就是加载期，
 * 第三方在自己的 preInit/init/postInit 或 IMC 处理器里注册都在窗口内）。选"首次查询"而不是某个
 * Forge 事件，是因为本仓的加载期入口在 {@code ClientProxy}，而把 freeze 锚死在某个事件上会让
 * "窗口什么时候关"依赖加载顺序——那正是扩展点要避免的"时好时坏"。</p>
 */
@SideOnly(Side.CLIENT)
public final class ClientGhostModels {

    private static final GhostModelResolvers RESOLVERS = new GhostModelResolvers();
    private static boolean vanillaRegistered;

    private ClientGhostModels() {}

    /**
     * 注册一个按内容 ID 索引的模型贡献者（第三方入口）。
     *
     * @param acceptedTypes 该贡献者负责的内容 ID（注册名形态，非空）
     * @param resolver      贡献者
     * @throws IllegalStateException 同一 ID 已有贡献者，或注册窗口已关闭（首次查询之后）
     */
    public static void register(Iterable<String> acceptedTypes, GhostModelResolver resolver) {
        RESOLVERS.register(acceptedTypes, resolver);
    }

    /**
     * 注册一个按内容 ID 索引的模型贡献者，并声明优先级。
     *
     * <p>接管<b>已被内置实现或其它插件占用</b>的内容 ID 必须走这个入口并给出更高优先级——
     * 同优先级冲突会 fail-fast（不静默覆盖）。</p>
     *
     * @param acceptedTypes 该贡献者负责的内容 ID
     * @param resolver      贡献者
     * @param priority      越大越优先
     * @throws IllegalStateException 同一 ID 上已有同优先级贡献者，或注册窗口已关闭
     */
    public static void register(Iterable<String> acceptedTypes, GhostModelResolver resolver, int priority) {
        RESOLVERS.register(acceptedTypes, resolver, priority);
    }

    /**
     * 注册一个兜底贡献者（按内容 ID 的贡献者都拒绝时才轮到它）。
     *
     * @param resolver 贡献者
     * @throws IllegalStateException 同一实例重复注册，或注册窗口已关闭
     */
    public static void registerFallback(GhostModelResolver resolver) {
        RESOLVERS.registerFallback(resolver);
    }

    /**
     * 取得装配好的模型解析器（首次调用时装内置原版兜底并冻结注册窗口）。
     *
     * @return 预览渲染应使用的解析器
     */
    public static GhostModelResolver resolvers() {
        if (!vanillaRegistered) {
            vanillaRegistered = true;
            RESOLVERS.registerFallback(new MinecraftGhostModelResolver());
            RESOLVERS.freeze();
        }
        return RESOLVERS;
    }

    /** @return 注册窗口是否已关闭 */
    public static boolean isFrozen() {
        return RESOLVERS.isFrozen();
    }

    /**
     * @return 诊断快照：内容 ID → 贡献者描述（含优先级），兜底以 {@code <fallback>} 结尾
     */
    public static java.util.Map<String, String> describe() {
        return RESOLVERS.describe();
    }
}
