package club.heiqi.qz_architect.integration.minecraft.te;

import java.util.Map;

import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;

/**
 * TE 编解码扩展点的注册与查询中心（common 侧）。
 *
 * <p><b>与其它扩展点同构</b>：同一个 {@link AdapterRegistry} 机制、同样的索引键（内容 ID）、同样的
 * fail-fast 与优先级通道、同样的显式冻结窗口。索引键是<b>实体 id</b>（payload 里原版
 * {@code id} 字段），不是方块注册名——同一个方块在不同状态下可能换成不同的实体类型，实体 id 才是
 * "这份数据是谁写的"的直接答案。</p>
 *
 * <p><b>无人接管即原版行为</b>：{@link #lookup} 返回 null 时调用方直接按原版 NBT 处理（不做任何
 * 字段级加工）。本扩展点<b>没有内置贡献者</b>——原版行为在这里就是通用机制本身，见
 * {@link TileEntityCodec} 的类注释。</p>
 *
 * <p><b>冻结</b>：与其它扩展点同批在加载完成（{@code FMLLoadCompleteEvent}）关闭注册窗口，
 * 见 {@code CommonProxy#loadComplete}。</p>
 */
public final class TileEntityCodecs {

    private static final AdapterRegistry<TileEntityCodec> REGISTRY =
        AdapterRegistry.create("tile-entity-codec", TileEntityCodec::id);

    private TileEntityCodecs() {}

    /** 整次内容规则装配使用同一冻结 NBT 能力集合。 */
    public static AdapterRegistry<TileEntityCodec> bind() { return REGISTRY.bind(TileEntityCodec::bind); }
    public static long revision() { return REGISTRY.revision(); }

    /**
     * 注册一个按实体 id 索引的编解码插件（默认优先级）。
     *
     * @param acceptedTileEntityIds 该插件负责的实体 id（非空）
     * @param codec                 插件实例
     * @throws IllegalStateException    同一实体 id 上已有同优先级贡献者，或注册窗口已关闭
     * @throws IllegalArgumentException 入参为空
     */
    public static void register(Iterable<String> acceptedTileEntityIds, TileEntityCodec codec) {
        REGISTRY.register(acceptedTileEntityIds, codec);
    }

    /**
     * 注册一个按实体 id 索引的编解码插件，并声明优先级。
     *
     * <p>接管<b>已被别的贡献者占用</b>的实体 id 必须走这个入口并给出更高优先级——同优先级冲突
     * fail-fast，不静默覆盖。</p>
     *
     * @param acceptedTileEntityIds 该插件负责的实体 id
     * @param codec                 插件实例
     * @param priority              越大越优先
     * @throws IllegalStateException    同一实体 id 上已有同优先级贡献者，或注册窗口已关闭
     * @throws IllegalArgumentException 入参为空
     */
    public static void register(Iterable<String> acceptedTileEntityIds, TileEntityCodec codec, int priority) {
        REGISTRY.register(acceptedTileEntityIds, codec, priority);
    }

    /**
     * 注册一个兜底编解码插件（没有按实体 id 命中时使用）。
     *
     * <p>兜底会看到<b>所有</b>未被按 id 接管的实体，适合整合包级统一处理（例如"所有机器都不恢复
     * 内部物品"）。按 id 的显式注册优先于兜底。</p>
     *
     * @param codec 插件实例
     * @throws IllegalStateException 同一实例重复注册，或注册窗口已关闭
     */
    public static void registerFallback(TileEntityCodec codec) {
        REGISTRY.registerFallback(codec);
    }

    /** 关闭注册窗口（加载完成时调用，见 {@code CommonProxy#loadComplete}）。幂等。 */
    public static void freeze() {
        REGISTRY.freeze();
    }

    /** @return 注册窗口是否已关闭 */
    public static boolean isFrozen() {
        return REGISTRY.isFrozen();
    }

    /** 让惰性索引失效（实体 id 集合变化后调用）。 */
    public static void invalidate() {
        REGISTRY.invalidate();
    }

    /**
     * 查询某个实体 id 的编解码插件。
     *
     * @param tileEntityId payload 里的实体 id
     * @return 插件；无人接管时为 null（调用方按原版行为处理）
     */
    public static TileEntityCodec lookup(String tileEntityId) {
        return REGISTRY.lookup(tileEntityId);
    }

    /**
     * 诊断快照：当前注册了哪些编解码插件。
     *
     * @return 实体 id → 贡献者描述（有序、不可变），兜底以 {@code <fallback>} 结尾
     */
    public static Map<String, String> describe() {
        return REGISTRY.describe();
    }
}
