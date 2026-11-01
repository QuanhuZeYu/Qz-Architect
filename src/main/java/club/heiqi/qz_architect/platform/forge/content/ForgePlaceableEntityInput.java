package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import net.minecraft.entity.item.EntityPainting;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;

/** 仅解释已核实的原版实体载体；未知字段与来源继续保留，运行计时和速度不进入装配语义。 */
public final class ForgePlaceableEntityInput implements ContentSemantics.InputMapper {
    private static final Set<String> KNOWN = new HashSet<>(Arrays.asList("id", "Pos", "Motion", "Rotation", "FallDistance",
        "Fire", "Air", "OnGround", "Dimension", "Invulnerable", "PortalCooldown", "UUIDMost", "UUIDLeast", "UUID",
        "TileX", "TileY", "TileZ", "Direction", "Dir", "Motive", "Item", "ItemRotation", "ItemDropChance"));

    private static final Set<String> LEGACY_DATA = new HashSet<>(Arrays.asList(
        "identity", "properties", "pose", "semantic_gap", "source"));
    private static final Set<String> LEGACY_SOURCE = new HashSet<>(Arrays.asList(
        "platform", "game_version", "identity", "entity_class", "data"));

    @Override public boolean accepts(ContentRecord record) {
        if (!ContentRecord.ENTITY.equals(record.ref.partition)
            || !(record.contract.equals("qz:entity") || record.contract.equals("forge:entity_source"))) return false;
        SemanticValue data = SemanticFields.get(record.value, "data");
        SemanticValue source = record.contract.equals("forge:entity_source") ? data : SemanticFields.get(data, "source");
        return contract(SemanticFields.text(source, "identity"), SemanticFields.text(source, "entity_class")) != null;
    }
    @Override public ContentRecord project(ContentRecord record, ContentRecord context) throws IOException {
        SemanticValue old = SemanticFields.get(record.value, "data"), source = SemanticFields.get(old, "source");
        if (record.contract.equals("forge:entity_source")) source = old;
        String identity = SemanticFields.text(source, "identity"), implementation = SemanticFields.text(source, "entity_class");
        String contract = contract(identity, implementation);
        if (contract == null || !"forge".equals(SemanticFields.text(source, "platform"))
            || !"1.7.10".equals(SemanticFields.text(source, "game_version"))) return record;
        SemanticValue raw = SemanticFields.get(source, "data"), bytes = SemanticFields.get(raw, "raw");
        if (bytes == null || bytes.type != SemanticValue.Type.BYTES || !NbtSnapshot.DATA_TYPE.equals(SemanticFields.text(raw, "data_type"))
            || !NbtSnapshot.ENCODING.equals(SemanticFields.text(raw, "encoding"))) return record;
        NBTTagCompound tag = NbtSnapshot.decode(bytes.bytes());
        // 只替换完整匹配的历史占位解释；额外正式字段和不同properties仍由原记录持有缺口。
        if (record.contract.equals("qz:entity")) {
            if (old == null || old.type != SemanticValue.Type.PROPERTIES || !LEGACY_DATA.containsAll(old.propertyValues().keySet())
                || !"该实体扩展尚未声明行为与宿主输出能力".equals(SemanticFields.text(old, "semantic_gap"))
                || !identity.equals(SemanticFields.text(old, "identity"))
                || !ForgeSemanticNbt.project(tag).equals(SemanticFields.get(old, "properties"))) return record;
        } else if (old == null || old.type != SemanticValue.Type.PROPERTIES
            || !LEGACY_SOURCE.containsAll(old.propertyValues().keySet())) return record;
        SemanticValue state = state(identity, tag, EntityPose.position(EntityPose.fromRecord(record.value)));
        if (state == null || !VanillaPlaceableEntities.sameOrientation(SemanticFields.get(state, "pose"), EntityPose.fromRecord(record.value))) return record;
        state = SemanticFields.with(state, "source", source);
        return new ContentRecord(record.ref, contract, SemanticFields.with(record.value, "data", state));
    }
    public static String contract(String identity, String implementation) {
        if ("Painting".equals(identity) && "net.minecraft.entity.item.EntityPainting".equals(implementation))
            return VanillaPlaceableEntities.PAINTING;
        if ("ItemFrame".equals(identity) && "net.minecraft.entity.item.EntityItemFrame".equals(implementation))
            return VanillaPlaceableEntities.FRAME;
        return null;
    }
    public static SemanticValue state(String identity, NBTTagCompound tag, double[] local) throws IOException {
        for (Object key : tag.func_150296_c()) if (!KNOWN.contains(key)) return null;
        // 两项都是持久行为，不是可丢弃运行计时；这里只准入原版正常默认值和精确NBT类型。
        if (tag.hasKey("Invulnerable") && (!tag.hasKey("Invulnerable", 1) || tag.getByte("Invulnerable") != 0)) return null;
        if (tag.hasKey("ItemDropChance") && (!"ItemFrame".equals(identity)
            || !tag.hasKey("ItemDropChance", 5) || Float.floatToRawIntBits(tag.getFloat("ItemDropChance")) != Float.floatToRawIntBits(1.0F))) return null;
        if (!tag.hasKey("TileX", 3) || !tag.hasKey("TileY", 3) || !tag.hasKey("TileZ", 3)) return null;
        int direction = tag.hasKey("Direction", 1) ? tag.getByte("Direction")
            : tag.hasKey("Dir", 1) && tag.getByte("Dir") >= 0 && tag.getByte("Dir") < 4
                ? new int[] { 2, 1, 0, 3 }[tag.getByte("Dir")] : -1;
        if (direction < 0 || direction > 3) return null;
        int width = 9, height = 9;
        if ("Painting".equals(identity)) {
            EntityPainting.EnumArt found = null;
            for (EntityPainting.EnumArt art : EntityPainting.EnumArt.values()) if (art.title.equals(tag.getString("Motive"))) found = art;
            if (found == null) return null;
            width = found.sizeX; height = found.sizeY;
        }
        long[] sourceAnchor = { tag.getInteger("TileX"), tag.getInteger("TileY"), tag.getInteger("TileZ") }, anchor = new long[3];
        double[] center = VanillaPlaceableEntities.center(sourceAnchor, direction, width, height);
        NBTTagList pos = tag.getTagList("Pos", 6);
        if (pos.tagCount() != 3 || !Double.isFinite(pos.func_150309_d(1))
            || pos.func_150309_d(0) != center[0] || pos.func_150309_d(2) != center[2]) return null;
        for (int axis = 0; axis < 3; axis++) {
            double origin = center[axis] - local[axis];
            if (!Double.isFinite(origin) || origin != Math.rint(origin) || origin < Long.MIN_VALUE || origin > Long.MAX_VALUE) return null;
            anchor[axis] = Math.subtractExact(sourceAnchor[axis], (long) origin);
        }
        SemanticValue state = SemanticValue.properties(
            SemanticValue.property("anchor", VanillaPlaceableEntities.anchor(anchor)),
            SemanticValue.property("direction", SemanticValue.intValue(direction)),
            SemanticValue.property("width", SemanticValue.intValue(width)), SemanticValue.property("height", SemanticValue.intValue(height)),
            SemanticValue.property("pose", EntityPose.from(local[0], local[1], local[2], VanillaPlaceableEntities.yaw(direction), 0)));
        if ("Painting".equals(identity)) return SemanticFields.with(state, "motive", SemanticValue.text(tag.getString("Motive")));
        int rotation = tag.hasKey("ItemRotation", 1) ? tag.getByte("ItemRotation") : 0;
        if (rotation < 0 || rotation > 3) return null;
        state = SemanticFields.with(state, "rotation", SemanticValue.intValue(rotation));
        if (tag.hasKey("Item", 10)) {
            SemanticValue item = InventoryCapture.item(tag.getCompoundTag("Item"));
            if (item == null || SemanticFields.integer(item, "count", 0) != 1) return null;
            club.heiqi.qz_architect.core.material.MaterialDemand.Row row = ForgeInventoryMaterialItems.resolve(item);
            if (row == null) return null;
            state = SemanticFields.with(state, "item", SemanticFields.without(item, "source"));
        } else if (tag.hasKey("Item")) return null;
        return state;
    }
    /** 与容器共用唯一物品编码：目标规范资料和实际重建Key必须无损一致。 */
    public static net.minecraft.item.ItemStack displayedItem(SemanticValue item) throws IOException {
        try { return club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems.restore(displayMaterial(item)); }
        catch (ForgeBlockContent.HostEncodingGap gap) { throw gap; }
        catch (IOException unavailable) {
            ForgeBlockContent.HostEncodingGap gap = new ForgeBlockContent.HostEncodingGap("展示物资料无法无损恢复：" + unavailable.getMessage());
            gap.initCause(unavailable);
            throw gap;
        }
    }

    public static club.heiqi.qz_architect.core.material.MaterialDemand.Row displayMaterial(SemanticValue item) throws IOException {
        if (item == null || item.type != SemanticValue.Type.PROPERTIES
            || !new HashSet<>(Arrays.asList("identity", "damage", "count", "has_nbt", "properties", "source", "plain"))
                .containsAll(item.propertyValues().keySet()))
            throw new ForgeBlockContent.HostEncodingGap("展示物含未知或重复平台资料");
        club.heiqi.qz_architect.core.material.MaterialDemand.Row row = ForgeInventoryMaterialItems.resolve(item);
        if (row == null || row.count != 1) throw new ForgeBlockContent.HostEncodingGap("展示物缺少完整的一件物品身份");
        return row;
    }

    public static java.util.List<club.heiqi.qz_architect.core.construction.ConstructionData.Material> materials(
        club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation value) throws IOException {
        java.util.List<club.heiqi.qz_architect.core.construction.ConstructionData.Material> result = new java.util.ArrayList<>(value.materials);
        SemanticValue item = SemanticFields.get(value.state, "item");
        if (item != null) {
            club.heiqi.qz_architect.core.material.MaterialDemand.Row row = displayMaterial(item);
            displayedItem(item);
            result.add(new club.heiqi.qz_architect.core.construction.ConstructionData.Material(row.identity, row.damage, row.count, row.data()));
        }
        return result;
    }

    public static NBTTagCompound encode(club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation value) throws IOException {
        if (!value.semanticComplete || !VanillaPlaceableEntities.IDENTITIES.contains(value.identity))
            throw new ForgeBlockContent.HostEncodingGap("实体正式语义不可输出");
        SemanticValue state = value.state;
        long[] anchor = VanillaPlaceableEntities.anchor(state);
        int direction = SemanticFields.integer(state, "direction", -1);
        if (direction < 0 || direction > 3) throw new ForgeBlockContent.HostEncodingGap("实体方向不可输出");
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("id", VanillaPlaceableEntities.PAINTING.equals(value.identity) ? "Painting" : "ItemFrame");
        tag.setInteger("TileX", Math.toIntExact(anchor[0])); tag.setInteger("TileY", Math.toIntExact(anchor[1]));
        tag.setInteger("TileZ", Math.toIntExact(anchor[2])); tag.setByte("Direction", (byte) direction);
        if (VanillaPlaceableEntities.PAINTING.equals(value.identity)) tag.setString("Motive", SemanticFields.text(state, "motive"));
        else {
            tag.setByte("ItemRotation", (byte) SemanticFields.integer(state, "rotation", 0));
            SemanticValue item = SemanticFields.get(state, "item");
            if (item != null) tag.setTag("Item", displayedItem(item).writeToNBT(new NBTTagCompound()));
        }
        NBTTagList position = new NBTTagList(), rotation = new NBTTagList();
        for (double coordinate : EntityPose.position(SemanticFields.get(state, "pose")))
            position.appendTag(new net.minecraft.nbt.NBTTagDouble(coordinate));
        rotation.appendTag(new net.minecraft.nbt.NBTTagFloat(VanillaPlaceableEntities.yaw(direction)));
        rotation.appendTag(new net.minecraft.nbt.NBTTagFloat(0));
        tag.setTag("Pos", position); tag.setTag("Rotation", rotation);
        return tag;
    }

    public static void install(VanillaEntityCapture capture) {
        for (String identity : Arrays.asList("Painting", "ItemFrame")) capture.registry().register(identity, "qz:vanilla_entity", null,
            (entity, assembler) -> {
                String contract = contract(entity.identity, entity.sourceClass);
                if (contract == null) return false;
                SemanticValue state = state(entity.identity, NbtSnapshot.decode(entity.nbt), new double[] { entity.x, entity.y, entity.z });
                if (state == null || !VanillaPlaceableEntities.sameOrientation(SemanticFields.get(state, "pose"),
                    EntityPose.from(entity.x, entity.y, entity.z, entity.yaw, entity.pitch))) return false;
                state = SemanticFields.with(state, "source", VanillaEntityCapture.source(entity, entity.nbt));
                assembler.entity(entity.source, entity.sequence, entity.x, entity.y, entity.z, entity.yaw, entity.pitch, contract, state);
                return true;
            });
    }
}
