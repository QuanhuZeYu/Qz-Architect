package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.lang.reflect.Constructor;

import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 测试源内的桥：把「计价链路里包内可见的接缝」暴露给 {@code ...minecraft.gate} 包的用例。
 *
 * <p><b>为什么需要它</b>：门控注册表是进程级单例、冻结窗口只在加载期——只有 {@code ContainerGateAdaptersTest}
 * 能在冻结前注册贡献者，可它不在同一个包里。把生产判据改成 public 等于为测试放宽 API，因此在测试源里
 * 放一层桥：生产可见性不变，链路仍可被承重用例覆盖。</p>
 *
 * <p><b>与反射注入的分工</b>：本桥走<b>生产提供的注入口</b>（{@code PlacementItemCostResolver(ItemLookup)}、
 * 包内可见），只用反射构造包内可见的 {@code ResolvedBlockState}——依赖的是生产 API 的可见性，生产代码里
 * 没有为测试开的口子；<b>不</b>用反射直接改生产字段，那样会把"注入口是否被调用"这条接线一起绕过。
 * 清场类的工作（回滚进程级门控状态）另见 {@code GateStateTestBridge}，那是纯测试夹具，不参与判据。</p>
 */
public final class CostSeamTestBridge {

    private CostSeamTestBridge() {}

    /**
     * 构造一个"每个方块都有该物品形态"的计价器。
     *
     * <p>纯 JVM 里没有物品注册表，生产计价器对任何方块都返回 null（免费），于是"要不要为这一格计费"
     * 这类判据在仓内根本走不到——把物品形态交给调用方注入，判据才有防线。</p>
     *
     * @param item 所有方块的物品形态（非 null）
     * @return 计价器
     */
    public static PlacementItemCostResolver resolverWithItem(Item item) {
        return new PlacementItemCostResolver((block, metadata) -> item);
    }

    public static PlacementItemCostResolver resolverWithLookup(java.util.function.BiFunction<Block, Integer, Item> lookup) {
        return new PlacementItemCostResolver((block, metadata) -> lookup.apply(block, metadata));
    }

    /** @see PlacementItemCostResolver#tileEntityNbtForCost(Block, int, ComponentData) */
    public static NBTTagCompound tileEntityNbtForCost(Block block, int metadata, ComponentData data)
        throws IOException {
        return PlacementItemCostResolver.tileEntityNbtForCost(block, metadata, data);
    }

    /**
     * 跑<b>完整的</b> {@code resolve} 并把结果里的 TE NBT 取出来（没有需求时为 null）。
     *
     * <p>物品形态由调用方注入（{@link PlacementItemCostResolver.ItemLookup}），因此不需要已初始化的
     * 原版物品注册表；这样"状态 → metadata → 门控 → 需求堆"这条<b>调用点</b>链路才有防线——独立审查
     * 的变异实测过：在调用点把 metadata 写死、或整段绕开判据，全量用例曾全绿。</p>
     *
     * @param block    目标方块
     * @param metadata 目标 metadata
     * @param item     注入的物品形态（非 null，否则提前返回免费分支）
     * @param data     蓝图 TE NBT
     * @return 需求堆携带的 TE NBT；受门控 / 无需求时为 null
     */
    public static NBTTagCompound resolveTileEntityNbt(Block block, int metadata, Item item, ComponentData data)
        throws Exception {
        PlacementItemCostResolver resolver = new PlacementItemCostResolver((queried, queriedMetadata) -> item);
        Constructor<ResolvedBlockState> constructor =
            ResolvedBlockState.class.getDeclaredConstructor(Block.class, int.class);
        constructor.setAccessible(true);
        ResolvedBlockState state = constructor.newInstance(block, Integer.valueOf(metadata));
        MaterialPrice price = resolver.resolve(new club.heiqi.qz_architect.blueprint.model.BlueprintContent(
            club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding.opaque(
                club.heiqi.qz_architect.blueprint.model.ContentId.parse("test:cost"), metadata),
            data == null ? new ComponentData[0] : new ComponentData[] { data }), state).value();
        return price.isFree() ? null : price.items().get(0).getTileEntityNbt();
    }
}
