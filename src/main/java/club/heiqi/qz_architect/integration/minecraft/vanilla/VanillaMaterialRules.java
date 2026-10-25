package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 安装物品表达变体和数量；世界中的方向、阶段与运行位不进入物品 damage。 */
public final class VanillaMaterialRules {
    private final Map<ContentId, Item> items;
    private final Map<Integer, Item> numericItems;
    private final MinecraftTileEntityDataAdapter trusted;
    public VanillaMaterialRules(Map<ContentId, Item> items) { this(items, new MinecraftTileEntityDataAdapter()); }
    public VanillaMaterialRules(Map<ContentId, Item> items, MinecraftTileEntityDataAdapter trusted) {
        this.items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
        this.trusted = java.util.Objects.requireNonNull(trusted, "trusted");
        Map<Integer, Item> numeric = new LinkedHashMap<>();
        for (Item item : items.values()) {
            int id = Item.getIdFromItem(item);
            if (id > 0) numeric.put(id, item);
        }
        numericItems = Collections.unmodifiableMap(numeric);
    }
    /** 可靠源流体按单位计价；flowing、下落和未知观察均拒绝供料。 */
    public ConversionResult<MaterialPrice> fluidPrice(FluidSourceObservation observation, long units) {
        if (observation == null) return ConversionResult.unsupported("流体观察为空");
        if (!observation.isReliableSource()) {
            String cause = observation.cause();
            return ConversionResult.unsupported(cause == null ? "非源流体不能作为供料" : cause);
        }
        String path = observation.fluid().getPath();
        if (!("water".equals(path) || "lava".equals(path))
            || !"minecraft".equals(observation.fluid().getNamespace())) {
            return ConversionResult.unsupported("原版材料规则不支持该流体: " + observation.fluid());
        }
        try {
            return ConversionResult.supported(MaterialPrice.ofFluid(new FluidRequirement(observation.fluid(), units,
                ContentId.parse("qz_architect:fluid_units"))));
        } catch (IllegalArgumentException exception) {
            return ConversionResult.unsupported(exception.getMessage());
        }
    }
    public ConversionResult<MaterialPrice> priceFluid(FluidSourceObservation observation, long units) {
        return fluidPrice(observation, units);
    }
    public ConversionResult<MaterialPrice> price(BlueprintContent content, ResolvedBlockState resolved) throws IOException {
        throw new IOException("缺少原版状态规则，拒绝按裸 metadata 计价；请重新捕获蓝图");
    }
    public ConversionResult<MaterialPrice> price(BlueprintContent content, ResolvedBlockState resolved, VanillaStateRule states)
        throws IOException {
        if (states == null) throw new IOException("缺少原版状态规则，拒绝按裸 metadata 计价；请重新捕获蓝图");
        ContentId id = content.getState().getType();
        int meta = states.metadata(content.getState());
        if (!"minecraft".equals(id.getNamespace()) || meta != resolved.getMetadata()) {
            return ConversionResult.unsupported("原版材料与有效目标状态不一致: " + id);
        }
        // 来自同一绑定快照的可信解码；不可从世界实体整包派生 BlockEntityTag 需求。
        NBTTagCompound fields = null;
        if (content.getComponentCount() != 0) {
            if (content.getComponentCount() != 1) return ConversionResult.unsupported("原版材料不接受多份组件: " + id);
            fields = trusted.readFields(content.getComponents()[0]);
            if (!fields.getString("id").equals(VanillaTileEntityRules.entityIdFor(id))) {
                return ConversionResult.unsupported("材料组件与方块身份不一致: " + id);
            }
        }
        String name = id.getPath();
        // 原版液体方块：只有可证明的源（低 3 位为 0 且无下落位）才计价，一个源方块 = 一桶 = 1000 单位，
        // 与容器供料同一口径；流动、下落与未知状态一律拒绝，绝不回落 free，也不在本规则里抛异常。
        // 捕获不规范化 flowing_* 的 0 级源，它与匹配同一源语义，按静止流体 id 计价。
        String still = name.startsWith("flowing_") ? name.substring("flowing_".length()) : name;
        if ("water".equals(still) || "lava".equals(still)) {
            ContentId fluid = ContentId.parse("minecraft:" + still);
            FluidSourceObservation.Kind kind = VanillaFluidSourceAdapter.classify(meta);
            if (kind != FluidSourceObservation.Kind.SOURCE) {
                return ConversionResult.unsupported("非源原版流体不能作为供料: " + fluid
                    + "（" + kind + "，metadata " + meta + "）");
            }
            return fluidPrice(FluidSourceObservation.source(fluid, new StateValue[] { StateValue.integer(meta) }),
                VanillaFluidContainerAdapter.BUCKET_UNITS);
        }
        VanillaStateRule paired = PairedStructureFamily.ruleFor(id);
        if (paired != null && paired.relations().groupPartner(content) != null && !paired.relations().canonicalAnchor(content)) {
            return ConversionResult.supported(MaterialPrice.free());
        }
        String itemName = itemName(name);
        if (itemName == null) return ConversionResult.unsupported("没有普通安装物品: " + id);
        Item item = items.get(ContentId.parse("minecraft:" + itemName));
        if (item == null) return ConversionResult.unsupported("安装物品未注册: minecraft:" + itemName);
        int count = name.equals("double_stone_slab") || name.equals("double_wooden_slab") ? 2
            : name.equals("snow_layer") ? meta + 1 : 1;
        if (name.equals("skull")) return skull(item, fields);
        List<RequiredItemStack> required = new ArrayList<>();
        required.add(RequiredItemStack.ofItemTag(item, damage(name, meta), count, null));
        if (name.equals("flower_pot") || name.equals("jukebox")) {
            if (fields == null) return ConversionResult.unsupported("附载物品缺少持久组件: " + id);
            ConversionResult<MaterialPrice> payload = name.equals("flower_pot") ? flower(fields) : record(fields);
            if (payload.kind() == ConversionResult.Kind.UNSUPPORTED) return ConversionResult.unsupported(payload.diagnostic());
            required.addAll(payload.value().items());
        }
        return ConversionResult.supported(MaterialPrice.ofItems(required));
    }
    private static ConversionResult<MaterialPrice> skull(Item item, NBTTagCompound fields) {
        if (fields == null || !fields.hasKey("SkullType", 1) || (fields.getByte("SkullType") & 255) > 4) {
            return ConversionResult.unsupported("头颅材料缺少合法类型");
        }
        int type = fields.getByte("SkullType") & 255;
        NBTTagCompound tag = null;
        if (type == 3) {
            if (fields.hasKey("Owner", 10)) {
                tag = new NBTTagCompound(); tag.setTag("SkullOwner", fields.getCompoundTag("Owner").copy());
            } else if (fields.hasKey("ExtraType", 8) && !fields.getString("ExtraType").isEmpty()) {
                // 原版历史字段仍由 TileEntitySkull 接受，物品端对应字符串 SkullOwner。
                tag = new NBTTagCompound(); tag.setString("SkullOwner", fields.getString("ExtraType"));
            }
        }
        return ConversionResult.supported(MaterialPrice.of(item, type, 1, tag));
    }
    private ConversionResult<MaterialPrice> flower(NBTTagCompound fields) {
        if (!fields.hasKey("Item", 3) || !fields.hasKey("Data", 3)) return ConversionResult.unsupported("花盆附载字段类型不合法");
        int id = fields.getInteger("Item"), damage = fields.getInteger("Data");
        if (id == 0) return ConversionResult.supported(MaterialPrice.free());
        Item item = numericItems.get(id);
        if (item == null || damage < 0) return ConversionResult.unsupported("花盆附载物品没有有效注册映射: " + id);
        return ConversionResult.supported(MaterialPrice.of(item, damage, 1, null));
    }
    private ConversionResult<MaterialPrice> record(NBTTagCompound fields) {
        if (fields.hasKey("RecordItem")) {
            if (!fields.hasKey("RecordItem", 10)) return ConversionResult.unsupported("唱片物品字段类型不合法");
            NBTTagCompound stack = fields.getCompoundTag("RecordItem");
            int id = stack.getShort("id"), count = stack.getByte("Count"), damage = stack.getShort("Damage");
            Item item = numericItems.get(id);
            if (!stack.hasKey("id", 2) || !stack.hasKey("Count", 1) || !stack.hasKey("Damage", 2)
                || item == null || count <= 0 || damage < 0 || (stack.hasKey("tag") && !stack.hasKey("tag", 10))) {
                return ConversionResult.unsupported("唱片附载物品没有有效注册映射或数量/数据不合法: " + id);
            }
            return ConversionResult.supported(MaterialPrice.of(item, damage, count,
                stack.hasKey("tag", 10) ? stack.getCompoundTag("tag") : null));
        }
        if (fields.hasKey("Record") && !fields.hasKey("Record", 3)) return ConversionResult.unsupported("唱片旧式物品字段类型不合法");
        int id = fields.getInteger("Record");
        if (id == 0) return ConversionResult.supported(MaterialPrice.free());
        Item item = numericItems.get(id);
        return item == null ? ConversionResult.unsupported("唱片附载物品没有有效注册映射: " + id)
            : ConversionResult.supported(MaterialPrice.of(item, 0, 1, null));
    }
    private static String itemName(String name) {
        switch (name) {
            case "air": case "water": case "flowing_water": case "lava": case "flowing_lava": case "fire":
            case "portal": case "end_portal": case "piston_extension": case "piston_head": return null;
            case "double_stone_slab": return "stone_slab";
            case "double_wooden_slab": return "wooden_slab";
            case "wheat": return "wheat_seeds";
            case "carrots": return "carrot";
            case "potatoes": return "potato";
            case "pumpkin_stem": return "pumpkin_seeds";
            case "melon_stem": return "melon_seeds";
            case "cocoa": return "dye";
            case "lit_furnace": return "furnace";
            case "lit_redstone_lamp": return "redstone_lamp";
            case "unlit_redstone_torch": return "redstone_torch";
            case "lit_redstone_ore": return "redstone_ore";
            case "powered_repeater": case "unpowered_repeater": return "repeater";
            case "powered_comparator": case "unpowered_comparator": return "comparator";
            case "standing_sign": case "wall_sign": return "sign";
            case "redstone_wire": return "redstone";
            case "tripwire": return "string";
            default: return name;
        }
    }
    private static int damage(String name, int meta) {
        switch (name) {
            case "dirt": return meta == 1 ? 0 : meta;
            case "log": case "log2": case "leaves": case "leaves2": return meta & 3;
            case "sapling": case "stone_slab": case "double_stone_slab": case "wooden_slab":
            case "double_wooden_slab": return meta & 7;
            case "quartz_block": return meta > 2 ? 2 : meta;
            case "anvil": return meta >> 2;
            case "cocoa": return 3;
            case "double_plant":
            case "planks": case "sand": case "sandstone": case "tallgrass": case "red_flower":
            case "wool": case "stonebrick": case "monster_egg": case "cobblestone_wall": case "carpet":
            case "stained_glass": case "stained_glass_pane": case "stained_hardened_clay": return meta;
            default: return 0;
        }
    }
}
