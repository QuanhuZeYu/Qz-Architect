package club.heiqi.qz_architect.integration.minecraft;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

/** 统一计价消费端；原版特殊物品与数量全部由原版内容贡献者解释。 */
public final class PlacementItemCostResolver {
    private final MinecraftContentCapabilities.Cost pricing;

    public PlacementItemCostResolver() { this(MinecraftContributions.current()); }
    public PlacementItemCostResolver(MinecraftContentRules rules) {
        Objects.requireNonNull(rules, "rules");
        pricing = rules::cost;
    }

    PlacementItemCostResolver(MinecraftContentCapabilities.Cost pricing) {
        this.pricing = Objects.requireNonNull(pricing, "pricing");
    }
    public ConversionResult<MaterialPrice> resolve(BlueprintContent content, ResolvedBlockState state) throws IOException {
        return pricing.cost(content, state);
    }
    public static ConversionResult<MaterialPrice> hostPrice(Item item, int damage, ResolvedBlockState state, ComponentData data,
        MinecraftTileEntityDataAdapter adapter, boolean container) throws IOException {
        // 即使没有可计价物品或模式要省略容器，畸形输入也必须先过可信门禁。
        NBTTagCompound nbt = tileEntityNbtForCost(state.getBlock(), state.getMetadata(), data, adapter, container);
        if (item == null) return ConversionResult.unsupported("No placement item for host content");
        return ConversionResult.supported(MaterialPrice.ofItems(java.util.Collections.singletonList(
            RequiredItemStack.of(item, damage, nbt))));
    }
    static NBTTagCompound tileEntityNbtForCost(Block block, int metadata, ComponentData data) throws IOException {
        return tileEntityNbtForCost(block, metadata, data, new MinecraftTileEntityDataAdapter(),
            club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters.isContainer(block, metadata));
    }
    static NBTTagCompound tileEntityNbtForCost(Block block, int metadata, ComponentData data,
        MinecraftTileEntityDataAdapter adapter, boolean boundContainer) throws IOException {
        adapter.validate(data);
        if (boundContainer || data == null) return null;
        // 物品需求沿用宿主原始字段，不用插件规范化字段悄悄替换材料身份。
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(data.getPayload()));
        NBTTagCompound nbt = CompressedStreamTools.read(input);
        if (input.read() != -1) throw new IOException("Blueprint TileEntity NBT has trailing bytes");
        return nbt;
    }
}
