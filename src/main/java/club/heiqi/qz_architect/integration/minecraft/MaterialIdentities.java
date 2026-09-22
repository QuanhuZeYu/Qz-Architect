package club.heiqi.qz_architect.integration.minecraft;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/** 宿主物品的可信规范编码；精确堆身份无损保留根标签，需求明确选择需要匹配的组件。 */
public final class MaterialIdentities {
    public static final SchemaRef ITEM_SCHEMA = new SchemaRef(ContentId.parse("minecraft:1.7.10/item"), 0);
    public static final SchemaRef NBT_SCHEMA = new SchemaRef(ContentId.parse("minecraft:1.7.10/item_nbt"), 0);
    public static final ContentId DAMAGE = ContentId.parse("minecraft:damage");
    public static final ContentId ROOT_TAG = ContentId.parse("minecraft:item_nbt");
    public static final ContentId BLOCK_ENTITY_TAG = ContentId.parse("minecraft:item_block_entity");
    private MaterialIdentities() {}

    public static MaterialIdentity keyOf(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        return identity(registryName(stack.getItem()), stack.getItemDamage(), stack.getTagCompound());
    }
    public static MaterialRequirement requirementOf(RequiredItemStack required) {
        NBTTagCompound data = required.getTileEntityNbt();
        NBTTagCompound root = null;
        if (data != null) { root = new NBTTagCompound(); root.setTag(RequiredItemStack.BLOCK_ENTITY_TAG, data); }
        MaterialIdentity sample = identity(registryName(required.getItem()), required.getDamage(), root);
        return data == null ? MaterialRequirement.matching(sample)
            : MaterialRequirement.matching(sample, BLOCK_ENTITY_TAG);
    }
    /** 创建/还原样本仍由宿主编码器定义，核心不认识损害值或标签字段。 */
    public static MaterialIdentity identity(String name, int damage, NBTTagCompound root) {
        if (damage < 0) throw new IllegalArgumentException("Material damage must be non-negative");
        List<ComponentData> components = new ArrayList<ComponentData>();
        if (root != null) {
            components.add(new ComponentData(ROOT_TAG, NBT_SCHEMA, null, encodeTag(root)));
            // 既有匹配按getCompoundTag观察：根标签存在而子标签缺失时观察为空compound。
            components.add(new ComponentData(BLOCK_ENTITY_TAG, NBT_SCHEMA, null,
                encodeTag(root.getCompoundTag(RequiredItemStack.BLOCK_ENTITY_TAG))));
        }
        return new MaterialIdentity(new BlueprintContent(BlueprintState.content(ITEM_SCHEMA, ContentId.parse(name),
            new ContentId[] { DAMAGE }, new StateValue[] { StateValue.integer(damage) }),
            components.toArray(new ComponentData[components.size()])));
    }
    public static boolean matches(MaterialRequirement requirement, ItemStack stack) {
        return stack != null && stack.stackSize > 0 && requirement.matches(keyOf(stack));
    }
    public static String name(MaterialIdentity identity) { return identity.getType().toString(); }
    public static int damage(MaterialIdentity identity) {
        BlueprintState state = identity.getContent().getState();
        if (!ITEM_SCHEMA.equals(state.getSchema()) || state.getPropertyCount() != 1
            || !DAMAGE.equals(state.getPropertyKey(0)) || state.getPropertyValue(0).getKind() != StateValue.Kind.INTEGER
            || state.getPropertyValue(0).getInteger() < 0) throw new IllegalArgumentException("Unsupported item identity schema");
        return state.getPropertyValue(0).getInteger();
    }
    public static boolean hasTag(MaterialIdentity identity) { return identity.getContent().getComponent(ROOT_TAG) != null; }
    public static String registryName(Item item) {
        Object name = Item.itemRegistry.getNameForObject(item);
        if (name != null) return name.toString();
        // 旧宿主允许尚未注册的纯算法输入；始终规范成有namespace身份，绝不使用展示文本做精确编码。
        String fallback = item.getUnlocalizedName();
        if (fallback.startsWith("item.")) fallback = fallback.substring(5);
        return fallback.indexOf(':') >= 0 ? fallback : "minecraft:" + fallback;
    }
    /** 无法完整反解时保留责任，不能降级为无NBT物品后销账。 */
    public static ItemStack toStack(MaterialIdentity identity, long count) {
        try {
            if (count <= 0 || count > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid stack count");
            Object resolved = Item.itemRegistry.getObject(name(identity));
            if (!(resolved instanceof Item)) throw new IllegalArgumentException("Material item is not registered");
            ItemStack stack = new ItemStack((Item) resolved, (int) count, damage(identity));
            ComponentData root = identity.getContent().getComponent(ROOT_TAG);
            if (root != null) {
                if (!NBT_SCHEMA.equals(root.getSchema())) throw new IllegalArgumentException("Unsupported item NBT schema");
                stack.setTagCompound(decodeTag(root.getPayload()));
            }
            if (!keyOf(stack).equals(identity)) throw new IllegalArgumentException("Material identity is not canonical or contains unknown components");
            return stack;
        } catch (IOException | RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Cannot restore exact blueprint material; retaining responsibility: " + identity, failure);
            return null;
        }
    }
    /** 二进制规范值，不是摘要或哈希；复合键排序后重建，列表顺序保持原义。 */
    private static NBTBase canonical(NBTBase value) {
        if (value instanceof NBTTagCompound) {
            NBTTagCompound result = new NBTTagCompound();
            List<String> keys = new ArrayList<String>();
            for (Object key : ((NBTTagCompound) value).func_150296_c()) keys.add((String) key);
            Collections.sort(keys);
            for (String key : keys) result.setTag(key, canonical(((NBTTagCompound) value).getTag(key)));
            return result;
        }
        if (value instanceof NBTTagList) {
            NBTTagList copy = (NBTTagList) value.copy();
            if (copy.tagCount() == 0) return copy;
            NBTBase[] entries = new NBTBase[copy.tagCount()];
            for (int i = entries.length - 1; i >= 0; i--) entries[i] = canonical(copy.removeTag(i));
            NBTTagList result = new NBTTagList();
            for (NBTBase entry : entries) result.appendTag(entry);
            return result;
        }
        return value.copy();
    }
    static byte[] encodeTag(NBTTagCompound tag) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            CompressedStreamTools.write((NBTTagCompound) canonical(tag), new DataOutputStream(bytes));
            return bytes.toByteArray();
        } catch (IOException failure) { throw new IllegalArgumentException("Invalid material NBT", failure); }
    }
    private static NBTTagCompound decodeTag(byte[] bytes) throws IOException {
        // 持久化内容仍是不可信输入，必须先经过同一纯字节深度/体积扫描器。
        int depth = club.heiqi.qz_architect.integration.ServerPlacementConfig.getMaxNbtDepth();
        long maximum = club.heiqi.qz_architect.integration.ServerPlacementConfig.decodePolicy().getMaxDecompressedTileEntityPayloadBytes();
        if (bytes.length > maximum) throw new IOException("Material NBT exceeds decode policy");
        NbtDepthScanner.requireDepth(bytes, depth, "material maxNbtDepth (" + depth + ")");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        NBTTagCompound tag = CompressedStreamTools.read(in);
        if (in.available() != 0) throw new IOException("Trailing material NBT bytes");
        return tag;
    }
    public static String fingerprintOf(NBTTagCompound tag) { return Base64.getEncoder().encodeToString(encodeTag(tag)); }
    static NBTTagCompound parseFingerprint(String fingerprint) {
        try { return decodeTag(Base64.getDecoder().decode(fingerprint)); }
        catch (IOException | RuntimeException failure) { return null; }
    }
}
