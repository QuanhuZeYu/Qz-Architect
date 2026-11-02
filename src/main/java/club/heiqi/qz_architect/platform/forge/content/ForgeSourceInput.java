package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Family;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;

/** 新捕获与已有 SOURCE 共用输入投影；历史数字身份缺少来源映射时明确保留缺口。 */
public final class ForgeSourceInput implements ContentSemantics.InputMapper {

    public static final String COMPLETE = "semantic_complete";

    @Override
    public boolean accepts(ContentRecord record) {
        return ForgeBeaconReplacement.legacy(record)
            || ContentRecord.SOURCE.equals(record.ref.partition) && "forge:block_source".equals(record.contract)
            || ContentRecord.ENTRY.equals(record.ref.partition) && !SemanticFields.flag(record.value, COMPLETE)
                && (club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.kind(record.contract) != null
                    || MalisisDoorsContracts.contract(record.contract) != null
                    || record.contract.equals("gregtech:basic_machine"))
            || ContentRecord.ENTRY.equals(record.ref.partition) && record.contract.equals("minecraft:beacon")
                && (SemanticFields.get(record.value, "beacon_primary") == null
                    || SemanticFields.get(record.value, "beacon_secondary") == null);
    }

    @Override
    public String sourceContract(ContentRecord record) {
        if (!ContentRecord.ENTRY.equals(record.ref.partition)) return null;
        String identity = record.contract;
        Definition definition = MalisisDoorsContracts.contract(identity);
        return identity.equals("minecraft:flower_pot") || identity.equals("minecraft:skull")
            || identity.equals("minecraft:noteblock") || identity.equals("minecraft:beacon")
            || identity.equals("gregtech:basic_machine")
            || ForgeBeaconReplacement.legacy(record) || definition != null ? "forge:creative_block_source" : null;
    }

    @Override
    public boolean acceptsBudget(ContentRecord record) {
        return accepts(record) || source(record) != null;
    }

    @Override
    public long projectedBytes(ContentRecord record) throws IOException {
        SemanticValue value = source(record), data = SemanticFields.get(value, "data"),
            raw = SemanticFields.get(data, "raw");
        if (raw == null) return record.value.memoryBytes();
        long projected = ForgeSemanticNbt.projectedBytes(raw.bytes());
        return Math.addExact(record.value.memoryBytes(), projected);
    }

    @Override
    public ContentRecord project(ContentRecord record, ContentRecord sourceContext) throws IOException {
        if (ContentRecord.ENTRY.equals(record.ref.partition)) {
            if (ForgeBeaconReplacement.legacy(record)) return ForgeBeaconReplacement.project(
                record, sourceContext == null ? null : source(sourceContext), sourceContext == null ? null : tag(source(sourceContext)));
            if (SemanticFields.flag(record.value, COMPLETE)) return record.contract.equals("minecraft:beacon")
                ? new ContentRecord(record.ref, record.contract, ForgeBeaconEffects.normalize(record.value)) : record;
            NBTTagCompound data = sourceContext == null ? null : tag(source(sourceContext));
            SemanticValue state = extras(record.contract, record.value, data, false, 0, 0, 0);
            if (sourceContract(record) != null && sourceContext == null) state = gap(state, "旧正式记录缺少完整来源配置");
            return new ContentRecord(
                record.ref,
                record.contract,
                SemanticFields.with(state, COMPLETE, SemanticValue.bool(true)));
        }
        SemanticValue source = source(record);
        if (source == null) return record;
        String identity = SemanticFields.text(source, "identity");
        int metadata = SemanticFields.integer(source, "metadata", -1);
        if (identity == null || metadata < 0) throw new IOException("来源缺少方块身份或状态：" + record.ref);
        Definition definition = identity.startsWith("malisisdoors:") ? MalisisDoorsContracts.source(identity) : null;
        String contract = definition == null ? identity : definition.contract;
        NBTTagCompound data = tag(source);
        if (ForgeBeaconReplacement.source(source, metadata, data)) contract = ForgeBeaconReplacement.CONTRACT;
        SemanticValue state = decode(contract.equals(ForgeBeaconReplacement.CONTRACT) ? contract : identity, metadata, definition != null);
        state = extras(contract, state, data, false, 0, 0, 0);
        if (ContentRecord.SOURCE.equals(record.ref.partition) && data != null && data.hasKey("id", 8)) {
            VanillaSpatialContracts.Kind kind = VanillaSpatialContracts.kind(contract);
            String type = data.getString("id");
            // 旧来源以自身实体类型声明配置载体，目标原版契约与姿态保持不变。
            if (kind == VanillaSpatialContracts.Kind.DOOR && type.equals("doorTileEntity")
                || kind == VanillaSpatialContracts.Kind.TRAPDOOR && type.equals("trapDoorTileEntity"))
                state = doorConfiguration(state, data);
        }
        return new ContentRecord(
            new RecordRef(ContentRecord.ENTRY, record.ref.id),
            contract,
            SemanticFields.with(state, COMPLETE, SemanticValue.bool(true)));
    }

    public static SemanticValue observe(String contract, int metadata, NBTTagCompound data) throws IOException {
        Definition definition = MalisisDoorsContracts.contract(contract);
        String identity = definition == null ? contract : definition.identity;
        SemanticValue state = extras(contract, decode(identity, metadata, definition != null), data, true, 0, 0, 0);
        return SemanticFields.with(state, COMPLETE, SemanticValue.bool(true));
    }

    public static SemanticValue capture(ForgeCaptureSource.Cell cell) throws IOException {
        Definition definition = MalisisDoorsContracts.source(cell.identity);
        boolean malisis = definition != null && cell.implementation != null
            && cell.implementation.startsWith("net.malisis.doors.");
        String contract = malisis ? definition.contract : ForgeBeaconReplacement.contract(cell);
        SemanticValue state = decode(contract.equals(ForgeBeaconReplacement.CONTRACT) ? contract : cell.identity, cell.metadata, malisis);
        state = extras(
            contract,
            state,
            cell.nbt == null ? null : NbtSnapshot.decode(cell.nbt),
            true,
            cell.x,
            cell.y,
            cell.z);
        if (cell.nbt != null) {
            NBTTagCompound data = NbtSnapshot.decode(cell.nbt);
            if (data.hasKey("Items", 9) && cell.inventorySlots >= 0) {
                SemanticValue inventory = InventoryCapture.ordinary(data, "Items", "Slot", cell.inventorySlots);
                if (inventory == null) state = gap(state, "普通库存未能完整命名化");
                else state = SemanticFields.with(state, "ordinary_inventory", inventory);
            }
        }
        if (contract.equals("minecraft:chest") || contract.equals("minecraft:trapped_chest"))
            state = SemanticFields.with(state, "inventory_external", SemanticValue.bool(true));
        if (cell.relations != null) {
            java.util.Map<String, SemanticValue> relations = new java.util.TreeMap<>();
            SemanticValue existing = SemanticFields.get(state, "relations");
            if (existing != null) relations.putAll(existing.propertyValues());
            relations.putAll(cell.relations.propertyValues());
            state = SemanticFields.with(state, "relations", SemanticFields.value(relations));
        }
        return SemanticFields.with(state, COMPLETE, SemanticValue.bool(true));
    }

    public static String contract(ForgeCaptureSource.Cell cell) throws IOException {
        Definition definition = MalisisDoorsContracts.source(cell.identity);
        return definition != null && cell.implementation != null && cell.implementation.startsWith("net.malisis.doors.")
            ? definition.contract
            : ForgeBeaconReplacement.contract(cell);
    }

    private static SemanticValue decode(String identity, int metadata, boolean malisis) {
        SemanticValue state = malisis ? MalisisDoorsStateCodec.decode(identity, metadata)
            : ForgeVanillaStateCodec.decodeSpatial(identity, metadata);
        if (state == null) state = SemanticValue.properties(
            SemanticValue.property("source_variant", SemanticValue.intValue(metadata)),
            SemanticValue.property("semantic_gap", SemanticValue.text("来源状态尚未声明完整语义规则")));
        return state;
    }

    private static SemanticValue extras(String contract, SemanticValue state, NBTTagCompound data, boolean captured,
        long x, long y, long z) throws IOException {
        if (data != null) {
            state = putMissing(state, "block_entity", SemanticValue.bool(true));
            state = putMissing(state, "properties", ForgeSemanticNbt.project(data));
        } else state = putMissing(
            state,
            "block_entity",
            SemanticValue.bool(club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.blockEntity(contract)));
        if (contract.equals("minecraft:beacon")) state = ForgeBeaconEffects.normalize(state);
        if (club.heiqi.qz_architect.content.vanilla.VanillaSignText.sign(contract))
            state = club.heiqi.qz_architect.content.vanilla.VanillaSignText.normalize(state);
        if (contract.equals("minecraft:flower_pot")) {
            String item = data == null ? "" : data.hasKey("Item", 8) ? data.getString("Item") : null;
            if (item == null && data.getInteger("Item") == 0) item = "";
            if (item == null && captured) {
                Item value = Item.getItemById(data.getInteger("Item"));
                if (value != null) item = (String) Item.itemRegistry.getNameForObject(value);
            }
            if (item == null) state = gap(state, "旧花盆数字物品身份缺少捕获时命名映射");
            else state = putMissing(state, "pot_item", SemanticValue.text(item));
            state = putMissing(state, "pot_damage", SemanticValue.intValue(data == null ? 0 : data.getInteger("Data")));
        } else if (contract.equals("minecraft:skull")) {
            state = putMissing(
                state,
                "skull_type",
                SemanticValue.intValue(data == null ? 0 : data.getByte("SkullType") & 255));
            state = putMissing(
                state,
                "skull_rotation",
                SemanticValue.intValue(data == null ? 0 : data.getByte("Rot") & 15));
        } else if (contract.equals("minecraft:noteblock"))
            state = putMissing(state, "note", SemanticValue.intValue(data == null ? 0 : data.getByte("note") & 255));
        if (data != null && data.hasKey("Items", 9)) {
            if (!captured && data.getTagList("Items", 10)
                .tagCount() > 0 && SemanticFields.get(state, "ordinary_inventory") == null)
                state = gap(state, "旧库存数字物品身份缺少捕获时命名映射");
            // 旧空列表无需数字身份映射，仍是明确空库存；缺省才保留目标现场。
            else if (captured || ((net.minecraft.nbt.NBTTagList) data.getTag("Items")).tagCount() == 0) {
                int slots = ordinarySlots(contract);
                if (slots >= 0) {
                    SemanticValue inventory = InventoryCapture.ordinary(data, "Items", "Slot", slots);
                    if (inventory == null) state = gap(state, "普通库存未能完整命名化");
                    else state = putMissing(state, "ordinary_inventory", inventory);
                }
            }
        }
        if (contract.equals("minecraft:jukebox") && data != null
            && (data.hasKey("RecordItem", 10) || data.getInteger("Record") != 0)) {
            if (!captured) state = gap(state, "旧唱片数字物品身份缺少捕获时命名映射");
            else {
                NBTTagCompound item = data.hasKey("RecordItem", 10) ? data.getCompoundTag("RecordItem")
                    : new NBTTagCompound();
                if (!data.hasKey("RecordItem", 10)) {
                    item.setShort("id", (short) data.getInteger("Record"));
                    item.setByte("Count", (byte) 1);
                    item.setShort("Damage", (short) 0);
                }
                SemanticValue record = InventoryCapture.item(item);
                if (record == null) state = gap(state, "唱片物品未能命名化");
                else state = putMissing(state, "record_item", record);
            }
        }
        if (contract.equals("gregtech:basic_machine") && data != null
            && !captured
            && data.hasKey("Inventory", 9)
            && SemanticFields.get(state, "inventory") == null) {
            // 历史清空意图在缺少正式槽数时反馈缺口，保留来源资料与目标现场。
            state = gap(state, data.getTagList("Inventory", 10).tagCount() == 0
                ? "旧GT空库存缺少正式槽位定义" : "旧GT库存物品数字身份缺少捕获时命名映射");
        }
        if (contract.equals("minecraft:piston_extension") && data != null) {
            if (captured && data.hasKey("blockId", 3)) {
                Block moved = Block.getBlockById(data.getInteger("blockId"));
                String identity = moved == null ? null : (String) Block.blockRegistry.getNameForObject(moved);
                if (identity != null) {
                    SemanticValue nested = decode(identity, data.getInteger("blockData"), false);
                    state = SemanticFields.with(
                        state,
                        "moving_content",
                        SemanticValue.properties(
                            SemanticValue.property("identity", SemanticValue.text(identity)),
                            SemanticValue.property("state", nested)));
                    int outer = SemanticFields.integer(state, "source_variant", -1);
                    if (outer >= 0) state = SemanticFields.with(
                        state,
                        "moving_outer",
                        SemanticValue.properties(
                            SemanticValue.property("identity", SemanticValue.text(identity)),
                            SemanticValue.property("state", decode(identity, outer, false))));
                    state = SemanticFields.without(state, "semantic_gap");
                } else state = gap(state, "移动方块缺少命名身份");
            } else state = gap(state, "旧移动方块数字身份缺少捕获时命名映射");
            int facing = data.getInteger("facing");
            if (facing >= 0 && facing < 6) state = SemanticFields.with(
                state,
                "facing",
                SemanticValue.text(new String[] { "down", "up", "north", "south", "west", "east" }[facing]));
        }
        Definition definition = MalisisDoorsContracts.contract(contract);
        if (definition != null && data != null) {
            if (definition.family == Family.DOOR || definition.family == Family.TRAPDOOR
                || definition.family == Family.FENCE_GATE) state = doorConfiguration(state, data);
            for (String[] pair : new String[][] { { "frame", "frameMetadata" },
                { "topMaterial", "topMaterialMetadata" }, { "bottomMaterial", "bottomMaterialMetadata" },
                { "block1", "metadata1" }, { "block2", "metadata2" }, { "BlockID", "BlockMetadata" } }) {
                if (!data.hasKey(pair[0], 3)) continue;
                if (!captured) {
                    state = gap(state, "旧组合材质的数字方块身份缺少捕获时命名映射");
                    continue;
                }
                int id = data.getInteger(pair[0]);
                if (id == 0) continue;
                Block block = Block.getBlockById(id);
                String identity = block == null ? null : (String) Block.blockRegistry.getNameForObject(block);
                if (identity == null) {
                    state = gap(state, "组合材质缺少命名身份：" + pair[0]);
                    continue;
                }
                boolean modded = block.getClass()
                    .getName()
                    .startsWith("net.malisis.doors.");
                Definition nestedDefinition = modded ? MalisisDoorsContracts.source(identity) : null;
                String nestedContract = nestedDefinition == null ? identity : nestedDefinition.contract;
                SemanticValue nested = decode(identity, data.getInteger(pair[1]), modded);
                if (pair[0].equals("BlockID") && data.hasKey("copiedTileEntity", 10)) {
                    NBTTagCompound copied = data.getCompoundTag("copiedTileEntity");
                    nested = extras(
                        nestedContract,
                        nested,
                        copied,
                        true,
                        x + (long) copied.getInteger("x") - data.getInteger("x"),
                        y + (long) copied.getInteger("y") - data.getInteger("y"),
                        z + (long) copied.getInteger("z") - data.getInteger("z"));
                }
                state = putMissing(
                    state,
                    "material_" + pair[0],
                    SemanticValue.properties(
                        SemanticValue.property("identity", SemanticValue.text(nestedContract)),
                        SemanticValue.property("state", nested)));
            }
            if (data.hasKey("block", 8)) {
                String identity = data.getString("block");
                Definition nestedDefinition = MalisisDoorsContracts.source(identity);
                String nestedContract = nestedDefinition == null ? identity : nestedDefinition.contract;
                state = putMissing(
                    state,
                    "material_block",
                    SemanticValue.properties(
                        SemanticValue.property("identity", SemanticValue.text(nestedContract)),
                        SemanticValue.property(
                            "state",
                            decode(identity, data.getInteger("metadata"), nestedDefinition != null))));
            }
            if (data.hasKey("Directions", 9)) {
                net.minecraft.nbt.NBTTagList input = data.getTagList("Directions", 10);
                java.util.List<SemanticValue> values = new java.util.ArrayList<>();
                for (int i = 0; i < input.tagCount(); i++) {
                    NBTTagCompound entry = input.getCompoundTagAt(i);
                    int facing = entry.getInteger("direction");
                    if (!entry.hasKey("direction", 3) || facing < 0 || facing >= 6)
                        throw new IOException("来源方向集合缺少有效方向");
                    values.add(
                        SemanticValue.properties(
                            SemanticValue.property(
                                "facing",
                                SemanticValue
                                    .text(new String[] { "down", "up", "north", "south", "west", "east" }[facing])),
                            SemanticValue.property(
                                "properties",
                                SemanticFields.without(ForgeSemanticNbt.project(entry), "direction"))));
                }
                state = putMissing(state, "directions", SemanticValue.list(values));
            }
            if (data.getBoolean("mainBlockSet")) {
                if (captured) {
                    SemanticValue relation = SemanticValue.properties(
                        SemanticValue.property("kind", SemanticValue.text("main")),
                        SemanticValue.property(
                            "x",
                            SemanticValue.longValue(x + (long) data.getInteger("mainBlockX") - data.getInteger("x"))),
                        SemanticValue.property(
                            "y",
                            SemanticValue.longValue(y + (long) data.getInteger("mainBlockY") - data.getInteger("y"))),
                        SemanticValue.property(
                            "z",
                            SemanticValue.longValue(z + (long) data.getInteger("mainBlockZ") - data.getInteger("z"))));
                    String owner = contract;
                    int helper = owner.indexOf("_collisionHelper_");
                    if (helper >= 0) owner = owner.substring(0, helper);
                    Definition ownerDefinition = MalisisDoorsContracts.contract(owner);
                    if (ownerDefinition != null) {
                        relation = SemanticFields.with(relation, "identity", SemanticValue.text(owner));
                        relation = SemanticFields.with(
                            relation,
                            "state",
                            decode(ownerDefinition.identity, data.getInteger("mainBlockMeta"), true));
                    } else state = gap(state, "主格链接缺少明确语义身份");
                    state = putMissing(
                        state,
                        "relations",
                        SemanticValue.properties(SemanticValue.property("main", relation)));
                } else state = gap(state, "旧主格绝对链接缺少正式局部关系");
            }
            if (data.hasKey("multiBlock", 10)) {
                NBTTagCompound multi = data.getCompoundTag("multiBlock");
                int direction = multi.hasKey("direction", 3) ? multi.getInteger("direction") : 6;
                if (direction < 0 || direction > 6) throw new IOException("多格来源方向非法");
                double[] low = null, high = null;
                if (multi.hasKey("minX") || multi.hasKey("maxX")) {
                    low = new double[3];
                    high = new double[3];
                    for (int a = 0; a < 3; a++) {
                        String min = new String[] { "minX", "minY", "minZ" }[a],
                            max = new String[] { "maxX", "maxY", "maxZ" }[a];
                        if (!multi.hasKey(min, 6) || !multi.hasKey(max, 6)) throw new IOException("多格来源缺少完整DOUBLE边界");
                        low[a] = multi.getDouble(min);
                        high[a] = multi.getDouble(max);
                        if (!Double.isFinite(low[a]) || !Double.isFinite(high[a]) || low[a] > high[a])
                            throw new IOException("多格来源边界非法");
                    }
                }
                SemanticValue attributes = SemanticFields.without(
                    ForgeSemanticNbt.project(multi),
                    "x",
                    "y",
                    "z",
                    "direction",
                    "minX",
                    "minY",
                    "minZ",
                    "maxX",
                    "maxY",
                    "maxZ");
                state = putMissing(
                    state,
                    "structure",
                    club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsStructure.from(
                        new String[] { "down", "up", "north", "south", "west", "east", "none" }[direction],
                        low,
                        high,
                        attributes));
                if (captured) {
                    SemanticValue relations = SemanticFields.get(state, "relations");
                    if (relations == null) relations = SemanticValue.properties();
                    SemanticValue origin = SemanticValue.properties(
                        SemanticValue.property(
                            "x",
                            SemanticValue.longValue(x + (long) multi.getInteger("x") - data.getInteger("x"))),
                        SemanticValue.property(
                            "y",
                            SemanticValue.longValue(y + (long) multi.getInteger("y") - data.getInteger("y"))),
                        SemanticValue.property(
                            "z",
                            SemanticValue.longValue(z + (long) multi.getInteger("z") - data.getInteger("z"))));
                    state = SemanticFields
                        .with(state, "relations", SemanticFields.with(relations, "structure", origin));
                } else state = gap(state, "旧多格来源缺少正式局部锚点");
            }
        }
        return club.heiqi.qz_architect.content.vanilla.VanillaChestNames.normalize(contract, state);
    }

    static int ordinarySlots(String identity) {
        switch (identity) {
            case "minecraft:chest":
            case "minecraft:trapped_chest":
                return 27;
            case "minecraft:furnace":
            case "minecraft:lit_furnace":
                return 3;
            case "minecraft:hopper":
                return 5;
            case "minecraft:dispenser":
            case "minecraft:dropper":
                return 9;
            case "minecraft:brewing_stand":
                return 4;
            case "minecraft:beacon":
                return 1;
            default:
                return -1;
        }
    }

    /** 来源与宿主观察共用正式门配置；来源值只补齐尚未声明的字段。 */
    static SemanticValue doorConfiguration(SemanticValue state, NBTTagCompound data) {
        if (data == null) return state;
        state = putMissing(state, "door_centered", SemanticValue.bool(data.getBoolean("centered")));
        if (data.hasKey("movement", 8))
            state = putMissing(state, "door_movement", SemanticValue.text(data.getString("movement")));
        if (data.hasKey("openingTime", 3))
            state = putMissing(state, "door_opening_time", SemanticValue.intValue(data.getInteger("openingTime")));
        if (data.hasKey("sound", 8))
            state = putMissing(state, "door_sound", SemanticValue.text(data.getString("sound")));
        if (data.hasKey("redstone", 1))
            state = putMissing(state, "door_redstone", SemanticValue.bool(data.getBoolean("redstone")));
        if (data.hasKey("doubleDoor", 1))
            state = putMissing(state, "door_double_door", SemanticValue.bool(data.getBoolean("doubleDoor")));
        if (data.hasKey("autoCloseTime", 3))
            state = putMissing(state, "door_auto_close_time", SemanticValue.intValue(data.getInteger("autoCloseTime")));
        return state;
    }

    private static SemanticValue putMissing(SemanticValue state, String key, SemanticValue value) {
        return SemanticFields.get(state, key) == null ? SemanticFields.with(state, key, value) : state;
    }

    private static SemanticValue gap(SemanticValue state, String message) {
        return SemanticFields.with(state, "semantic_gap", SemanticValue.text(message));
    }

    public static SemanticValue source(ContentRecord record) {
        if (record == null
            || !"forge:block_source".equals(record.contract) && !"forge:creative_block_source".equals(record.contract))
            return null;
        SemanticValue value = ContentRecord.ANNEX.equals(record.ref.partition)
            ? SemanticFields.get(record.value, "data")
            : record.value;
        return "forge".equals(SemanticFields.text(value, "platform"))
            && "1.7.10".equals(SemanticFields.text(value, "game_version")) ? value : null;
    }

    private static NBTTagCompound tag(SemanticValue source) throws IOException {
        SemanticValue data = SemanticFields.get(source, "data");
        if (data == null) return null;
        SemanticValue raw = SemanticFields.get(data, "raw");
        if (!NbtSnapshot.DATA_TYPE.equals(SemanticFields.text(data, "data_type"))
            || !NbtSnapshot.ENCODING.equals(SemanticFields.text(data, "encoding"))
            || raw == null
            || raw.type != SemanticValue.Type.BYTES) throw new IOException("来源NBT包装无效");
        return NbtSnapshot.decode(raw.bytes());
    }
}
