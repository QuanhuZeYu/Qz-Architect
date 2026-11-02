package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import club.heiqi.qz_architect.content.vanilla.VanillaVehicles;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;

/** 精确来源类与有限默认字段共同准入；模组版本只证明当前宿主，历史来源原文保留，未知行为继续反馈缺口。 */
public final class ForgeVehicleInput implements ContentSemantics.InputMapper {
    private static final String[] SOURCES = { "Boat", "MinecartRideable", "MinecartChest", "MinecartFurnace", "MinecartTNT", "MinecartHopper" };
    private static final String[] CLASSES = { "EntityBoat", "EntityMinecartEmpty", "EntityMinecartChest", "EntityMinecartFurnace", "EntityMinecartTNT", "EntityMinecartHopper" };
    private static final Set<String> GENERIC = new HashSet<>(Arrays.asList("id", "Pos", "Motion", "Rotation", "FallDistance", "Fire", "Air",
        "OnGround", "Dimension", "Invulnerable", "PortalCooldown", "UUIDMost", "UUIDLeast", "UUID"));

    public static String source(String identity) { return SOURCES[VanillaVehicles.IDENTITIES.indexOf(identity)]; }
    public static String contract(String source, String implementation) {
        for (int i = 0; i < SOURCES.length; i++)
            if (SOURCES[i].equals(source) && ("net.minecraft.entity.item." + CLASSES[i]).equals(implementation)) return VanillaVehicles.IDENTITIES.get(i);
        return club.heiqi.qz_architect.platform.forge.construction.ForgeRailcraftCarts.sourceContract(source, implementation);
    }

    @Override public boolean accepts(ContentRecord record) {
        if (!ContentRecord.ENTITY.equals(record.ref.partition)
            || !("qz:entity".equals(record.contract) || "forge:entity_source".equals(record.contract))) return false;
        SemanticValue data = SemanticFields.get(record.value, "data");
        SemanticValue source = "forge:entity_source".equals(record.contract) ? data : SemanticFields.get(data, "source");
        return contract(SemanticFields.text(source, "identity"), SemanticFields.text(source, "entity_class")) != null;
    }

    @Override public ContentRecord project(ContentRecord record, ContentRecord context) throws IOException {
        SemanticValue old = SemanticFields.get(record.value, "data"), source = "forge:entity_source".equals(record.contract) ? old : SemanticFields.get(old, "source");
        String identity = contract(SemanticFields.text(source, "identity"), SemanticFields.text(source, "entity_class"));
        if (identity == null || !"forge".equals(SemanticFields.text(source, "platform")) || !"1.7.10".equals(SemanticFields.text(source, "game_version"))) return record;
        SemanticValue raw = SemanticFields.get(source, "data"), bytes = SemanticFields.get(raw, "raw");
        if (bytes == null || bytes.type != SemanticValue.Type.BYTES || !NbtSnapshot.DATA_TYPE.equals(SemanticFields.text(raw, "data_type"))
            || !NbtSnapshot.ENCODING.equals(SemanticFields.text(raw, "encoding"))) return record;
        NBTTagCompound tag = NbtSnapshot.decode(bytes.bytes());
        if ("qz:entity".equals(record.contract)) {
            if (old == null || old.type != SemanticValue.Type.PROPERTIES
                || !new HashSet<>(Arrays.asList("identity", "properties", "pose", "semantic_gap", "source")).containsAll(old.propertyValues().keySet())
                || !"该实体扩展尚未声明行为与宿主输出能力".equals(SemanticFields.text(old, "semantic_gap"))
                || !source(identity).equals(SemanticFields.text(old, "identity"))
                || !ForgeSemanticNbt.project(tag).equals(SemanticFields.get(old, "properties"))) return record;
        } else if (old == null || old.type != SemanticValue.Type.PROPERTIES
            || !new HashSet<>(Arrays.asList("platform", "game_version", "identity", "entity_class", "data")).containsAll(old.propertyValues().keySet())) return record;
        SemanticValue pose = EntityPose.fromRecord(record.value), state = state(identity, tag, EntityPose.position(pose), SemanticFields.text(source, "entity_class"));
        if (state == null) return record;
        NBTTagList rotation = tag.getTagList("Rotation", 5);
        double[] point = EntityPose.position(pose);
        // 旧捕获按真实float角造轴；270/540等周期角的三角残差不能与规范角轴逐位互比。
        // 仅接受来源真实角或规范角精确生成的三轴，微小pitch/roll仍保留原来源与缺口。
        if (!club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.sameOrientation(SemanticFields.get(state, "pose"), pose)
            && !club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.sameOrientation(
                EntityPose.from(point[0], point[1], point[2], rotation.func_150308_e(0), rotation.func_150308_e(1)), pose)) return record;
        return new ContentRecord(record.ref, identity, SemanticFields.with(record.value, "data", SemanticFields.with(state, "source", source)));
    }

    public static SemanticValue state(String identity, NBTTagCompound tag, double[] local) throws IOException {
        return state(identity, tag, local, null);
    }

    public static SemanticValue state(String identity, NBTTagCompound tag, double[] local, String sourceClass) throws IOException {
        if (!club.heiqi.qz_architect.platform.forge.construction.ForgeRailcraftCarts.sourceDefaults(identity, sourceClass, tag)) return null;
        Set<String> known = new HashSet<>(GENERIC);
        if (tag.hasKey(club.heiqi.qz_architect.platform.forge.construction.ForgeRailcraftTntPersistence.KEY))
            known.add(club.heiqi.qz_architect.platform.forge.construction.ForgeRailcraftTntPersistence.KEY);
        if (!VanillaVehicles.BOAT.equals(identity)) known.addAll(Arrays.asList("CustomDisplayTile", "CustomName"));
        if (VanillaVehicles.slots(identity) != 0) known.add("Items");
        if (VanillaVehicles.FURNACE.equals(identity)) known.addAll(Arrays.asList("PushX", "PushZ", "Fuel"));
        if (VanillaVehicles.TNT.equals(identity)) {
            if (club.heiqi.qz_architect.platform.forge.construction.ForgeRailcraftCarts.explosiveSource(sourceClass))
                known.addAll(Arrays.asList("Primed", "Fuse", "blastRadius"));
            else known.add("TNTFuse");
        }
        if (!VanillaVehicles.BOAT.equals(identity)) known.add("ForgeData");
        if (VanillaVehicles.HOPPER.equals(identity)) known.add("TransferCooldown");
        if (!known.containsAll(tag.func_150296_c())) return null;
        // 炉车实际写SHORT燃料及DOUBLE推力；只映射静止默认，活动运行状态继续由来源持有缺口。
        if (VanillaVehicles.FURNACE.equals(identity) && (!tag.hasKey("Fuel", 2) || tag.getShort("Fuel") != 0
            || !tag.hasKey("PushX", 6) || tag.getDouble("PushX") != 0
            || !tag.hasKey("PushZ", 6) || tag.getDouble("PushZ") != 0)) return null;
        // 原版新车为-1，空闲tick写0；正数表示传输冷却，Enabled不是1.7.10的持久键。
        if (VanillaVehicles.HOPPER.equals(identity) && (!tag.hasKey("TransferCooldown", 3)
            || tag.getInteger("TransferCooldown") != -1 && tag.getInteger("TransferCooldown") != 0)) return null;
        if (tag.hasKey("Invulnerable") && (!tag.hasKey("Invulnerable", 1) || tag.getByte("Invulnerable") != 0)) return null;
        if (tag.hasKey("CustomDisplayTile") && (!tag.hasKey("CustomDisplayTile", 1) || tag.getByte("CustomDisplayTile") != 0)) return null;
        if (tag.hasKey("TNTFuse") && (!tag.hasKey("TNTFuse", 3) || tag.getInteger("TNTFuse") != -1)) return null;
        if (tag.hasKey("CustomName") && !tag.hasKey("CustomName", 8)) return null;
        NBTTagList pos = tag.getTagList("Pos", 6), rotation = tag.getTagList("Rotation", 5);
        if (pos.tagCount() != 3 || rotation.tagCount() != 2 || !Float.isFinite(rotation.func_150308_e(0)) || rotation.func_150308_e(1) % 360 != 0) return null;
        for (int axis = 0; axis < 3; axis++) {
            double origin = pos.func_150309_d(axis) - local[axis];
            if (!Double.isFinite(origin) || origin != Math.rint(origin)) return null;
        }
        float yaw = rotation.func_150308_e(0) % 360;
        if (yaw > 180) yaw -= 360;
        if (yaw < -180) yaw += 360;
        SemanticValue state = SemanticValue.properties(SemanticValue.property("pose", EntityPose.from(local[0], local[1], local[2], yaw, 0)));
        String name = tag.getString("CustomName");
        if (!name.isEmpty()) state = SemanticFields.with(state, "name", SemanticValue.text(name));
        if (VanillaVehicles.slots(identity) != 0) {
            SemanticValue inventory = InventoryCapture.ordinary(tag, "Items", "Slot", VanillaVehicles.slots(identity));
            if (inventory == null) return null;
            state = SemanticFields.with(state, "inventory", inventory);
        }
        return state;
    }

    /** 名称只能来自同名成品物品；规范Key与写入共用库存的无损往返。 */
    public static List<Material> materials(Interpretation value) throws IOException {
        if (VanillaVehicles.BOAT.equals(value.identity)) {
            String problem = club.heiqi.qz_architect.platform.forge.construction.ForgeEtFuturumBoatHost.nativeProblem();
            if (!problem.isEmpty()) throw new ForgeBlockContent.HostEncodingGap(problem);
        }
        club.heiqi.qz_architect.platform.forge.construction.ForgeRailcraftCarts.implementation(value.identity);
        Object found = Item.itemRegistry.getObject(value.identity);
        if (!(found instanceof Item) || !value.identity.equals(Item.itemRegistry.getNameForObject(found)))
            throw new ForgeBlockContent.HostEncodingGap("当前宿主缺少车辆成品物品：" + value.identity);
        ItemStack stack = new ItemStack((Item) found, 1, 0);
        String name = SemanticFields.text(value.state, "name");
        if (name != null && !name.isEmpty()) stack.setStackDisplayName(name);
        MaterialContainer.Key key = ForgeStoredItems.key(stack);
        if (key == null || ForgeStoredItems.restore(key, 1) == null) throw new ForgeBlockContent.HostEncodingGap("车辆成品物品无法无损恢复");
        return Collections.singletonList(new Material(key.identity, key.damage, 1, key.tag()));
    }

    public static NBTTagCompound encode(Interpretation value) throws IOException {
        if (!value.semanticComplete) throw new ForgeBlockContent.HostEncodingGap(value.problem);
        materials(value);
        SemanticValue pose = SemanticFields.get(value.state, "pose");
        float yaw = VanillaVehicles.heading(pose);
        double[] point = EntityPose.position(pose);
        NBTTagCompound result = new NBTTagCompound();
        result.setString("id", source(value.identity));
        NBTTagList pos = new NBTTagList(), rotation = new NBTTagList();
        for (double coordinate : point) pos.appendTag(new net.minecraft.nbt.NBTTagDouble(coordinate));
        rotation.appendTag(new net.minecraft.nbt.NBTTagFloat(yaw)); rotation.appendTag(new net.minecraft.nbt.NBTTagFloat(0));
        result.setTag("Pos", pos); result.setTag("Rotation", rotation);
        String name = SemanticFields.text(value.state, "name");
        if (name != null) result.setString("CustomName", name);
        SemanticValue inventory = SemanticFields.get(value.state, "inventory");
        if (inventory != null) result.setTag("Items", ForgeInventoryCodec.write(inventory, "Slot", false));
        club.heiqi.qz_architect.platform.forge.construction.ForgeRailcraftCarts.encodeDefaults(value.identity, result);
        return result;
    }

    public static void install(VanillaEntityCapture capture) {
        for (int index = 0; index < SOURCES.length; index++) {
            final int at = index;
            capture.registry().register(SOURCES[at], "qz:vanilla_vehicle", null, (entity, assembler) -> {
                String identity = contract(entity.identity, entity.sourceClass);
                if (identity == null || !Float.isFinite(entity.yaw) || entity.pitch % 360 != 0) return false;
                SemanticValue state = state(identity, NbtSnapshot.decode(entity.nbt), new double[] { entity.x, entity.y, entity.z }, entity.sourceClass);
                if (state == null) return false;
                float fromSource = VanillaVehicles.heading(SemanticFields.get(state, "pose")), fromEntity = entity.yaw % 360;
                if (fromEntity != fromSource && fromEntity != fromSource - 360 && fromEntity != fromSource + 360) return false;
                state = SemanticFields.with(state, "source", VanillaEntityCapture.source(entity, entity.nbt));
                float yaw = VanillaVehicles.heading(SemanticFields.get(state, "pose"));
                assembler.entity(entity.source, entity.sequence, entity.x, entity.y, entity.z, yaw, 0, identity, state);
                return true;
            });
        }
    }
}
