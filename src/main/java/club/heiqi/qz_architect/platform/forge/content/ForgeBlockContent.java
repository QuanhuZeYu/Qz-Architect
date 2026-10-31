package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;

import club.heiqi.qz_architect.content.gregtech.GregTechContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.vanilla.VanillaConstruction;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 宿主输入、编码与可用性。蓝图解释由 ContentSemantics 唯一负责。 */
public final class ForgeBlockContent {

    public interface Adapter {

        int encode(SemanticValue state);

        SemanticValue observe(int metadata, NBTTagCompound data);

        default long maximumStateBytes() {
            return 65536;
        }
    }

    private static final ContentRegistry<Adapter> LIVE = new ContentRegistry<>("host:block");
    private static final Set<String> NAMES = new LinkedHashSet<>();
    private static boolean installed;
    private static final Map<String, Integer> MACHINES = new java.util.HashMap<>();
    private final ContentRegistry<Adapter> registry;
    private final ContentSemantics semantics;

    private ForgeBlockContent(ContentRegistry<Adapter> registry, ContentSemantics semantics) {
        this.registry = registry;
        this.semantics = semantics;
    }

    public static synchronized void register(String identity, String provider, String replaces, Adapter adapter) {
        install();
        LIVE.register(identity, provider, replaces, adapter);
        NAMES.add(identity);
    }

    public static synchronized long currentRevision() {
        install();
        return Math.addExact(LIVE.revision(), ContentSemantics.currentRevision());
    }

    public static synchronized ForgeBlockContent snapshot() {
        install();
        return new ForgeBlockContent(LIVE.snapshot(), ContentSemantics.snapshot());
    }

    public ContentSemantics semantics() {
        return semantics;
    }

    public long revision() {
        return Math.addExact(registry.revision(), semantics.revision());
    }

    public Set<String> identities() {
        return semantics.identities();
    }

    public long maximumStateBytes() {
        long maximum = 65536;
        for (String identity : semantics.identities()) {
            Adapter adapter = registry.find(identity);
            if (adapter != null) maximum = Math.max(maximum, adapter.maximumStateBytes());
        }
        return maximum;
    }

    public boolean supports(ContentRecord record) {
        String identity = identity(record);
        return identity != null && semantics.identities()
            .contains(identity);
    }

    public ContentRegistry<ConstructionData.Capability> construction(SpatialTransform transform) {
        return VanillaConstruction.registry(semantics, semantics.identities(), transform);
    }

    private static void install() {
        if (installed) return;
        installed = true;
        ContentSemantics.registerInput("forge:1.7.10", "qz:forge", null, new ForgeSourceInput());
        for (String identity : VanillaSpatialContracts.identities()
            .keySet()) {
            Block block = registered(identity);
            if (block == null) continue;
            Definition definition = MalisisDoorsContracts.source(identity);
            if (definition != null && block.getClass()
                .getName()
                .startsWith("net.malisis.doors.")) add(definition.contract, new HostCodec(identity, true));
            else add(identity, new HostCodec(identity, false));
        }
        if (registered("gregtech:gt.blockmachines") != null) {
            try {
                Object[] machines = (Object[]) Class.forName("gregtech.api.GregTech_API")
                    .getField("METATILEENTITIES")
                    .get(null);
                for (int i = 0; i < machines.length; i++) if (machines[i] != null) {
                    Object name = machines[i].getClass()
                        .getMethod("getMetaName")
                        .invoke(machines[i]);
                    if (name instanceof String) MACHINES.put((String) name, i);
                }
            } catch (ClassNotFoundException unavailable) {/* 无GT宿主时，核心机器语义保持可解释。 */} catch (ReflectiveOperationException error) {
                throw new IllegalStateException("读取GT宿主机器注册失败", error);
            }
        }
        for (Definition definition : MalisisDoorsContracts.definitions()) if (!NAMES.contains(definition.contract)) {
            Block block = registered(definition.identity);
            if (block != null && block.getClass()
                .getName()
                .startsWith("net.malisis.doors.")) add(definition.contract, new HostCodec(definition.identity, true));
        }
    }

    private static void add(String contract, Adapter adapter) {
        LIVE.register(contract, "qz:forge", null, adapter);
        NAMES.add(contract);
    }

    private static Block registered(String identity) {
        Block block = (Block) Block.blockRegistry.getObject(identity);
        return block != null && identity.equals(Block.blockRegistry.getNameForObject(block)) ? block : null;
    }

    public static String identity(ContentRecord record) {
        if (record == null) return null;
        return ContentRecord.ENTRY.equals(record.ref.partition) ? record.contract
            : SemanticFields.text(source(record), "identity");
    }

    public static SemanticValue source(ContentRecord record) {
        return ForgeSourceInput.source(record);
    }

    public static ContentRecord project(ContentRecord record, ContentRecord sourceContext) throws IOException {
        return new ForgeSourceInput().project(record, sourceContext);
    }

    public String semanticIdentity(String hostIdentity) {
        Block block = registered(hostIdentity);
        Definition definition = MalisisDoorsContracts.source(hostIdentity);
        return definition != null && block != null
            && block.getClass()
                .getName()
                .startsWith("net.malisis.doors.") ? definition.contract : hostIdentity;
    }

    public String installationIdentity(Interpretation value) {
        if (GregTechContracts.BASIC_MACHINE.equals(value.identity)) return "gregtech:gt.blockmachines";
        Definition definition = MalisisDoorsContracts.contract(value.identity);
        return definition == null ? value.identity : definition.identity;
    }

    public String installationIdentity(ContentRecord record) {
        String identity = identity(record);
        Definition definition = MalisisDoorsContracts.contract(identity);
        return definition == null ? identity : definition.identity;
    }

    public int encode(Interpretation value) {
        return value == null || !value.semanticComplete ? -1 : encode(value.identity, value.state);
    }

    public int encode(String identity, SemanticValue state) {
        if (state == null || SemanticFields.get(state, "local_basis") != null
            || SemanticFields.get(state, "semantic_gap") != null) return -1;
        for (Map.Entry<String, SemanticValue> field : state.propertyValues()
            .entrySet())
            if (field.getKey()
                .startsWith("material_")
                || field.getKey()
                    .startsWith("moving_")) {
                        String nested = SemanticFields.text(field.getValue(), "identity");
                        if (nested == null || encode(nested, SemanticFields.get(field.getValue(), "state")) < 0)
                            return -1;
                    }
        if (identity.equals("minecraft:piston_extension")) {
            SemanticValue nested = SemanticFields.get(state, "moving_outer");
            if (nested == null) nested = SemanticFields.get(state, "moving_content");
            return nested == null ? -1
                : encode(SemanticFields.text(nested, "identity"), SemanticFields.get(nested, "state"));
        }
        if (identity.equals(GregTechContracts.BASIC_MACHINE)) return registered("gregtech:gt.blockmachines") != null
            && MACHINES.containsKey(SemanticFields.text(state, "machine")) ? 0 : -1;
        Adapter adapter = registry.find(identity);
        return adapter == null ? -1 : adapter.encode(state);
    }

    public int metadata(ContentRecord record) throws IOException {
        return encode(semantics.interpret(record, SpatialTransform.identity(1, 1, 1)));
    }

    public Interpretation observeContent(String hostIdentity, int metadata, TileEntity tile) throws IOException {
        NBTTagCompound data = null;
        String identity = semanticIdentity(hostIdentity);
        if (tile != null && (hostIdentity.equals("minecraft:flower_pot") || hostIdentity.equals("minecraft:skull")
            || hostIdentity.equals("minecraft:noteblock"))) {
            data = new NBTTagCompound();
            tile.writeToNBT(data);
        }
        Definition observed = MalisisDoorsContracts.contract(identity);
        if (tile != null && observed != null
            && (observed.family == MalisisDoorsContracts.Family.DOOR
                || observed.family == MalisisDoorsContracts.Family.TRAPDOOR
                || observed.family == MalisisDoorsContracts.Family.FENCE_GATE)) {
            data = new NBTTagCompound();
            try {
                Object descriptor = tile.getClass()
                    .getMethod("getDescriptor")
                    .invoke(tile);
                if (descriptor != null) descriptor.getClass()
                    .getMethod("writeNBT", NBTTagCompound.class)
                    .invoke(descriptor, data);
            } catch (ReflectiveOperationException error) {
                throw new IOException("读取门配置失败：" + identity, error);
            }
        }
        if (tile != null && hostIdentity.equals("gregtech:gt.blockmachines")) {
            SemanticValue machine = GregTechCapture.observeBasicMachine(tile);
            if (machine != null) return semantics.interpret(
                new ContentRecord(new RecordRef(ContentRecord.ENTRY, 0), GregTechContracts.BASIC_MACHINE, machine),
                SpatialTransform.identity(1, 1, 1));
        }
        SemanticValue state = ForgeSourceInput.observe(identity, metadata, data);
        state = SemanticFields.with(state, "block_entity", SemanticValue.bool(tile != null));
        return semantics.interpret(
            new ContentRecord(new RecordRef(ContentRecord.ENTRY, 0), identity, state),
            SpatialTransform.identity(1, 1, 1));
    }

    public SemanticValue observe(String identity, int metadata, TileEntity tile) {
        try {
            return observeContent(identity, metadata, tile).comparisonState();
        } catch (IOException error) {
            throw new IllegalArgumentException("宿主现场映射失败：" + identity, error);
        }
    }

    public static final class HostEncodingGap extends IOException {

        public HostEncodingGap(String reason) {
            super(reason);
        }
    }

    /** 已经变换的正式实体姿态回写；roll、反射和未知行为由宿主缺口反馈。 */
    public NBTTagCompound encodeEntity(Interpretation value, NBTTagCompound source) throws IOException {
        if (!value.semanticComplete) throw new HostEncodingGap(value.problem);
        SemanticValue pose = SemanticFields.get(value.state, "pose");
        if (pose == null) throw new IOException("实体解释缺少正式pose");
        float[] angles = club.heiqi.qz_architect.core.space.EntityPose.yawPitch(pose);
        if (angles == null) throw new HostEncodingGap("当前宿主实体仅支持yaw/pitch，目标姿态含roll或反射");
        if (!value.identity.equals("minecraft:item")) throw new HostEncodingGap("当前宿主尚未声明该实体的输出能力：" + value.identity);
        SemanticValue data = SemanticFields.get(value.state, "data"),
            properties = SemanticFields.get(data, "properties");
        NBTTagCompound tag = source == null ? new NBTTagCompound() : (NBTTagCompound) source.copy();
        if (properties != null) tag = ForgeSemanticNbt.compound(properties);
        SemanticValue item = SemanticFields.get(data, "item");
        if (item == null) throw new IOException("正式掉落物缺少item");
        tag.setString("id", "Item");
        tag.setTag("Item", ForgeInventoryCodec.itemTag(item));
        double[] point = club.heiqi.qz_architect.core.space.EntityPose.position(pose);
        net.minecraft.nbt.NBTTagList position = new net.minecraft.nbt.NBTTagList();
        for (double coordinate : point) position.appendTag(new net.minecraft.nbt.NBTTagDouble(coordinate));
        tag.setTag("Pos", position);
        net.minecraft.nbt.NBTTagList rotation = new net.minecraft.nbt.NBTTagList();
        for (float angle : angles) rotation.appendTag(new net.minecraft.nbt.NBTTagFloat(angle));
        tag.setTag("Rotation", rotation);
        return tag;
    }

    /** 正式字段覆盖来源副本，来源只补充未被正式解释的字段；这里不重新解释蓝图。 */
    public NBTTagCompound encodeTag(Interpretation value, NBTTagCompound source, SpatialTransform transform,
        long localX, long localY, long localZ) throws IOException {
        if (!value.semanticComplete) throw new HostEncodingGap("内容语义存在明确缺口：" + value.problem);
        SemanticValue state = value.state, properties = SemanticFields.get(state, "properties");
        if (!value.tileEntity && properties == null) return null;
        NBTTagCompound tag = source == null ? new NBTTagCompound() : (NBTTagCompound) source.copy();
        if (properties != null) tag = ForgeSemanticNbt.compound(properties);
        clearProjected(tag, value);
        SemanticValue recordItem = SemanticFields.get(state, "record_item");
        if (recordItem != null) {
            NBTTagCompound record = ForgeInventoryCodec.itemTag(recordItem);
            tag.setTag("RecordItem", record);
            tag.setInteger("Record", record.getShort("id") & 65535);
        }
        if (value.identity.equals("minecraft:flower_pot")) {
            String identity = SemanticFields.text(state, "pot_item");
            Item item = identity == null || identity.isEmpty() ? null : registeredItem(identity);
            tag.setInteger("Item", item == null ? 0 : Item.getIdFromItem(item));
            tag.setInteger("Data", SemanticFields.integer(state, "pot_damage", 0));
        }
        if (value.identity.equals("minecraft:skull")) {
            tag.setByte("SkullType", (byte) SemanticFields.integer(state, "skull_type", 0));
            tag.setByte("Rot", (byte) SemanticFields.integer(state, "skull_rotation", 0));
        }
        if (value.identity.equals("minecraft:noteblock"))
            tag.setByte("note", (byte) SemanticFields.integer(state, "note", 0));
        if (SemanticFields.get(state, "door_centered") != null)
            tag.setBoolean("centered", SemanticFields.flag(state, "door_centered"));
        String movement = SemanticFields.text(state, "door_movement");
        if (movement != null) tag.setString("movement", movement);
        if (SemanticFields.get(state, "door_opening_time") != null)
            tag.setInteger("openingTime", SemanticFields.integer(state, "door_opening_time", 6));
        for (String[] pair : new String[][] { { "frame", "frameMetadata" }, { "topMaterial", "topMaterialMetadata" },
            { "bottomMaterial", "bottomMaterialMetadata" }, { "block1", "metadata1" }, { "block2", "metadata2" },
            { "BlockID", "BlockMetadata" }, { "block", "metadata" } }) {
            SemanticValue material = SemanticFields.get(state, "material_" + pair[0]);
            if (material == null) continue;
            String identity = SemanticFields.text(material, "identity");
            Definition materialDefinition = MalisisDoorsContracts.contract(identity);
            Block block = registered(materialDefinition == null ? identity : materialDefinition.identity);
            if (block == null) throw new HostEncodingGap("宿主缺少组合材质：" + identity);
            SemanticValue nested = SemanticFields.get(material, "state");
            int metadata = encode(identity, nested);
            if (metadata < 0) throw new HostEncodingGap("宿主不能编码组合材质姿态：" + identity);
            if (pair[0].equals("block")) tag.setString(pair[0], (String) Block.blockRegistry.getNameForObject(block));
            else tag.setInteger(pair[0], Block.getIdFromBlock(block));
            tag.setInteger(pair[1], metadata);
        }
        SemanticValue directions = SemanticFields.get(state, "directions");
        if (directions != null) {
            net.minecraft.nbt.NBTTagList list = new net.minecraft.nbt.NBTTagList();
            for (SemanticValue entry : directions.list()) {
                SemanticValue fields = SemanticFields.get(entry, "properties");
                NBTTagCompound direction = fields == null ? new NBTTagCompound() : ForgeSemanticNbt.compound(fields);
                direction.removeTag("direction");
                writeDirection(direction, entry, "facing", "direction", false);
                list.appendTag(direction);
            }
            tag.setTag("Directions", list);
        }
        SemanticValue moving = SemanticFields.get(state, "moving_content");
        if (moving != null) {
            String nested = SemanticFields.text(moving, "identity");
            Definition moved = MalisisDoorsContracts.contract(nested);
            Block block = registered(moved == null ? nested : moved.identity);
            if (block == null) throw new HostEncodingGap("宿主缺少被移动内容：" + nested);
            tag.setInteger("blockId", Block.getIdFromBlock(block));
            int movedMetadata = encode(nested, SemanticFields.get(moving, "state"));
            if (movedMetadata < 0) throw new HostEncodingGap("宿主不能编码被移动内容姿态：" + nested);
            tag.setInteger("blockData", movedMetadata);
            writeDirection(tag, state, "facing", "facing", false);
        }
        SemanticValue copied = SemanticFields.get(state, "material_BlockID");
        if (copied != null) {
            String nested = SemanticFields.text(copied, "identity");
            Interpretation interpreted = semantics.interpret(
                new ContentRecord(new RecordRef(ContentRecord.ENTRY, 0), nested, SemanticFields.get(copied, "state")),
                SpatialTransform.identity(1, 1, 1));
            interpreted = new Interpretation(
                interpreted.identity,
                interpreted.state,
                interpreted.tileEntity,
                interpreted.materials,
                interpreted.returned,
                interpreted.role,
                interpreted.hasCompanion
                    ? new int[] { interpreted.companionX, interpreted.companionY, interpreted.companionZ }
                    : null,
                interpreted.dependent,
                interpreted.problem,
                interpreted.localState,
                interpreted.localBasis(),
                interpreted.components,
                ContentSemantics.transformRelations(interpreted.relations, transform),
                interpreted.semanticComplete);
            NBTTagCompound nestedTag = encodeTag(interpreted, null, transform, localX, localY, localZ);
            if (nestedTag == null) tag.removeTag("copiedTileEntity");
            else {
                long[] point = transform.cell(localX, localY, localZ);
                nestedTag.setInteger("x", Math.toIntExact(point[0]));
                nestedTag.setInteger("y", Math.toIntExact(point[1]));
                nestedTag.setInteger("z", Math.toIntExact(point[2]));
                tag.setTag("copiedTileEntity", nestedTag);
            }
        }
        SemanticValue main = SemanticFields.get(value.relations, "main");
        if (main != null) {
            long[] point = relation(main, transform);
            tag.setInteger("mainBlockX", Math.toIntExact(point[0]));
            tag.setInteger("mainBlockY", Math.toIntExact(point[1]));
            tag.setInteger("mainBlockZ", Math.toIntExact(point[2]));
            tag.setBoolean("mainBlockSet", true);
            SemanticValue mainState = SemanticFields.get(main, "state");
            String mainIdentity = SemanticFields.text(main, "identity");
            if (mainState == null || mainIdentity == null) throw new IOException("正式主格缺少命名状态");
            int mainMetadata = encode(mainIdentity, mainState);
            if (mainMetadata < 0) throw new HostEncodingGap("宿主不能编码正式主格状态");
            tag.setInteger("mainBlockMeta", mainMetadata);
        }
        SemanticValue structure = SemanticFields.get(state, "structure");
        if (structure != null) {
            SemanticValue attributes = SemanticFields.get(structure, "attributes");
            NBTTagCompound multi = attributes == null ? new NBTTagCompound() : ForgeSemanticNbt.compound(attributes);
            String facing = SemanticFields.text(structure, "facing");
            String[] faces = { "down", "up", "north", "south", "west", "east", "none" };
            for (int i = 0; i < faces.length; i++) if (faces[i].equals(facing)) multi.setInteger("direction", i);
            double[][] bounds = club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsStructure
                .canonicalBounds(structure);
            if (bounds != null) for (int i = 0; i < 3; i++) {
                multi.setDouble(new String[] { "minX", "minY", "minZ" }[i], bounds[0][i]);
                multi.setDouble(new String[] { "maxX", "maxY", "maxZ" }[i], bounds[1][i]);
            }
            SemanticValue origin = SemanticFields.get(value.relations, "structure");
            if (origin != null) {
                long[] point = relation(origin, transform);
                multi.setInteger("x", Math.toIntExact(point[0]));
                multi.setInteger("y", Math.toIntExact(point[1]));
                multi.setInteger("z", Math.toIntExact(point[2]));
            }
            tag.setTag("multiBlock", multi);
        }
        SemanticValue inventory = SemanticFields.get(state, "inventory");
        if (inventory != null) tag.setTag("Inventory", ForgeInventoryCodec.write(inventory, "IntSlot", true));
        SemanticValue ordinary = SemanticFields.get(state, "ordinary_inventory");
        if (ordinary != null) tag.setTag("Items", ForgeInventoryCodec.write(ordinary, "Slot", false));
        SemanticValue fluids = SemanticFields.get(state, "fluids");
        if (fluids != null && fluids.type == SemanticValue.Type.PROPERTIES)
            for (Map.Entry<String, SemanticValue> fluid : fluids.propertyValues()
                .entrySet()) {
                    NBTTagCompound encoded = ForgeSemanticNbt.compound(fluid.getValue());
                    String name = encoded.getString("FluidName");
                    if (!encoded.hasKey("FluidName", 8) || name.isEmpty()
                        || !encoded.hasKey("Amount", 3)
                        || encoded.getInteger("Amount") < 0) throw new IOException("正式流体记录无效：" + fluid.getKey());
                    if (net.minecraftforge.fluids.FluidRegistry.getFluid(name) == null)
                        throw new HostEncodingGap("宿主缺少流体：" + name);
                    tag.setTag(fluid.getKey(), encoded);
                }
        if (GregTechContracts.BASIC_MACHINE.equals(value.identity)) {
            Integer machine = MACHINES.get(SemanticFields.text(state, "machine"));
            if (machine == null) throw new HostEncodingGap("宿主没有该机器：" + SemanticFields.text(state, "machine"));
            tag.setShort("mID", machine.shortValue());
            writeDirection(tag, state, "facing", "mFacing", true);
            writeDirection(tag, state, "main_facing", "mMainFacing", false);
            for (String[] mapping : new String[][] { { "work_allowed", "mWorks" },
                { "auto_output_items", "mItemTransfer" }, { "auto_output_fluids", "mFluidTransfer" },
                { "input_from_output_side", "mAllowInputFromOutputSide" } })
                if (SemanticFields.get(state, mapping[0]) != null) tag
                    .setBoolean(mapping[1], SemanticFields.flag(state, mapping[0]) ^ mapping[0].equals("work_allowed"));
        }
        String type = vanillaTile(installationIdentity(value));
        if (type != null) tag.setString("id", type);
        else if (!tag.hasKey("id", 8)) throw new HostEncodingGap("正式内容缺少宿主实体类型：" + value.identity);
        return tag;
    }

    /** 已由正式字段接管的原始同义键不再作为缺省来源；未知扩展键继续由properties保留。 */
    private static void clearProjected(NBTTagCompound tag, Interpretation value) {
        SemanticValue state = value.state;
        String identity = value.identity;
        if (ForgeSourceInput.ordinarySlots(identity) >= 0 || SemanticFields.get(state, "ordinary_inventory") != null)
            remove(tag, "Items");
        switch (identity) {
            case "minecraft:jukebox":
                remove(tag, "Record", "RecordItem");
                break;
            case "minecraft:flower_pot":
                remove(tag, "Item", "Data");
                break;
            case "minecraft:skull":
                remove(tag, "SkullType", "Rot");
                break;
            case "minecraft:noteblock":
                remove(tag, "note");
                break;
            case "minecraft:piston_extension":
                remove(tag, "blockId", "blockData", "facing");
                break;
            default:
                break;
        }
        Definition definition = MalisisDoorsContracts.contract(identity);
        if (definition != null) {
            if (definition.family == MalisisDoorsContracts.Family.DOOR
                || definition.family == MalisisDoorsContracts.Family.TRAPDOOR
                || definition.family == MalisisDoorsContracts.Family.FENCE_GATE)
                remove(tag, "centered", "movement", "openingTime");
            remove(
                tag,
                "frame",
                "frameMetadata",
                "topMaterial",
                "topMaterialMetadata",
                "bottomMaterial",
                "bottomMaterialMetadata",
                "block1",
                "metadata1",
                "block2",
                "metadata2",
                "BlockID",
                "BlockMetadata",
                "block",
                "metadata",
                "copiedTileEntity",
                "Directions",
                "mainBlockX",
                "mainBlockY",
                "mainBlockZ",
                "mainBlockSet",
                "mainBlockMeta",
                "multiBlock");
        }
        if (GregTechContracts.BASIC_MACHINE.equals(identity)) {
            remove(
                tag,
                "mID",
                "mFacing",
                "mMainFacing",
                "mWorks",
                "mItemTransfer",
                "mFluidTransfer",
                "mAllowInputFromOutputSide",
                "Inventory");
            List<String> fluids = new ArrayList<>();
            for (Object key : tag.func_150296_c()) if (tag.hasKey((String) key, 10)) {
                NBTTagCompound fluid = tag.getCompoundTag((String) key);
                if (fluid.hasKey("FluidName", 8) && fluid.hasKey("Amount", 3)) fluids.add((String) key);
            }
            for (String key : fluids) tag.removeTag(key);
        }
    }

    private static void remove(NBTTagCompound tag, String... keys) {
        for (String key : keys) tag.removeTag(key);
    }

    private static String vanillaTile(String identity) {
        switch (identity) {
            case "minecraft:chest":
            case "minecraft:trapped_chest":
                return "Chest";
            case "minecraft:furnace":
            case "minecraft:lit_furnace":
                return "Furnace";
            case "minecraft:noteblock":
                return "Music";
            case "minecraft:standing_sign":
            case "minecraft:wall_sign":
                return "Sign";
            case "minecraft:skull":
                return "Skull";
            case "minecraft:flower_pot":
                return "FlowerPot";
            case "minecraft:enchanting_table":
                return "EnchantTable";
            case "minecraft:piston_extension":
                return "Piston";
            case "minecraft:hopper":
                return "Hopper";
            case "minecraft:brewing_stand":
                return "Cauldron";
            case "minecraft:dispenser":
                return "Trap";
            case "minecraft:dropper":
                return "Dropper";
            case "minecraft:unpowered_comparator":
            case "minecraft:powered_comparator":
                return "Comparator";
            case "minecraft:beacon":
                return "Beacon";
            case "minecraft:command_block":
                return "Control";
            case "minecraft:daylight_detector":
                return "DLDetector";
            case "minecraft:jukebox":
                return "RecordPlayer";
            case "minecraft:ender_chest":
                return "EnderChest";
            default:
                return null;
        }
    }

    private static long[] relation(SemanticValue relation, SpatialTransform transform) throws IOException {
        long[] point = new long[3];
        for (int i = 0; i < 3; i++) {
            SemanticValue value = SemanticFields.get(relation, new String[] { "x", "y", "z" }[i]);
            if (value == null || value.type != SemanticValue.Type.LONG) throw new IOException("正式关系坐标缺失");
            point[i] = value.bits();
        }
        return point;
    }

    private static void writeDirection(NBTTagCompound tag, SemanticValue state, String key, String target,
        boolean shortValue) {
        String value = SemanticFields.text(state, key);
        String[] sides = { "down", "up", "north", "south", "west", "east" };
        for (int i = 0; i < sides.length; i++) if (sides[i].equals(value)) {
            if (shortValue) tag.setShort(target, (short) i);
            else tag.setInteger(target, i);
            return;
        }
    }

    private static Item registeredItem(String identity) throws IOException {
        Object item = Item.itemRegistry.getObject(identity);
        if (!(item instanceof Item) || !identity.equals(Item.itemRegistry.getNameForObject(item)))
            throw new HostEncodingGap("宿主缺少物品：" + identity);
        return (Item) item;
    }

    private static final class HostCodec implements Adapter {

        private final String identity;
        private final boolean malisis;

        HostCodec(String identity, boolean malisis) {
            this.identity = identity;
            this.malisis = malisis;
        }

        private SemanticValue decode(int metadata) {
            return malisis ? MalisisDoorsStateCodec.decode(identity, metadata)
                : ForgeVanillaStateCodec.decodeSpatial(identity, metadata);
        }

        @Override
        public int encode(SemanticValue state) {
            if (state == null || state.type != SemanticValue.Type.PROPERTIES) return -1;
            for (int metadata = 0; metadata < 16; metadata++) {
                SemanticValue expected = decode(metadata);
                if (expected == null) continue;
                boolean matches = true;
                for (Map.Entry<String, SemanticValue> field : expected.propertyValues()
                    .entrySet()) {
                    SemanticValue actual = SemanticFields.get(state, field.getKey());
                    if (actual == null && field.getKey()
                        .equals("variant")) actual = SemanticValue.intValue(0);
                    if (actual == null && field.getKey()
                        .equals("up")) actual = SemanticValue.text("up");
                    if (!field.getValue()
                        .equals(actual)) {
                        matches = false;
                        break;
                    }
                }
                if (matches) return metadata;
            }
            return -1;
        }

        @Override
        public SemanticValue observe(int metadata, NBTTagCompound data) {
            try {
                return ForgeSourceInput
                    .observe(malisis ? MalisisDoorsContracts.source(identity).contract : identity, metadata, data);
            } catch (IOException error) {
                throw new IllegalArgumentException("宿主状态映射失败", error);
            }
        }
    }
}
