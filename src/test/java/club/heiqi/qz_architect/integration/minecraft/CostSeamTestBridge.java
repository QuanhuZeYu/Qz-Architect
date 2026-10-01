package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;

/** 测试成本策略只控制物品观察；NBT组装调用与宿主贡献者相同的生产函数。 */
public final class CostSeamTestBridge {
    private CostSeamTestBridge() {}
    /** null 明确声明该夹具免材料，不冒充“缺少注册物品即可免费”的生产规则。 */
    public static PlacementItemCostResolver resolverWithItem(Item item) {
        if (item == null) return new PlacementItemCostResolver((content, state) -> ConversionResult.supported(MaterialPrice.free()));
        return resolverWithLookup((block, metadata) -> item);
    }
    public static PlacementItemCostResolver resolverWithPrice(MaterialPrice price) {
        return new PlacementItemCostResolver((content, state) -> ConversionResult.supported(price));
    }
    public static PlacementItemCostResolver resolverWithLookup(java.util.function.BiFunction<Block, Integer, Item> lookup) {
        MinecraftTileEntityDataAdapter components = new MinecraftTileEntityDataAdapter();
        return new PlacementItemCostResolver((content, state) -> {
            if (state.getBlock() == net.minecraft.init.Blocks.air) return ConversionResult.supported(MaterialPrice.free());
            return PlacementItemCostResolver.hostPrice(lookup.apply(state.getBlock(), state.getMetadata()),
                state.getBlock().damageDropped(state.getMetadata()), state, content.getComponent(ComponentData.BLOCK_ENTITY),
                components, club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters.isContainer(state.getBlock(), state.getMetadata()));
        });
    }
    public static NBTTagCompound tileEntityNbtForCost(Block block, int metadata, ComponentData data) throws IOException {
        return PlacementItemCostResolver.tileEntityNbtForCost(block, metadata, data);
    }
    public static NBTTagCompound resolveTileEntityNbt(Block block, int metadata, Item item, ComponentData data) throws Exception {
        MaterialPrice price = resolverWithItem(item).resolve(new BlueprintContent(
            LegacyBlockStateEncoding.opaque(ContentId.parse("test:cost"), metadata),
            data == null ? new ComponentData[0] : new ComponentData[] { data }), new ResolvedBlockState(block, metadata)).value();
        return price.isFree() ? null : price.items().get(0).getTileEntityNbt();
    }
}
