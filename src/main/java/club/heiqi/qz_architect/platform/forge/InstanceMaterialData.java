package club.heiqi.qz_architect.platform.forge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.WorldSavedData;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;

/** 权威库存与派生存档镜像均归宿主线程；每个精确键的变化即时维护原 NBT 结构。 */
public final class InstanceMaterialData extends WorldSavedData {

    private static final String NAME = "qz-architect-instance-materials";
    private final Map<UUID, StoredContainer> containers = new LinkedHashMap<>();
    private final List<StoredContainer> order = new ArrayList<>();
    private NBTTagList records = new NBTTagList();
    private boolean loaded;

    public InstanceMaterialData(String name) {
        super(name);
    }

    static InstanceMaterialData open(WorldServer world) {
        InstanceMaterialData data = (InstanceMaterialData) world.loadItemData(InstanceMaterialData.class, NAME);
        if (data == null) {
            java.io.File file = world.getSaveHandler()
                .getMapFileFromName(NAME);
            if (file != null && file.exists()) throw new IllegalArgumentException("实例材料存档读取失败，保留原文件");
            data = new InstanceMaterialData(NAME);
            data.loaded = true;
            world.setItemData(NAME, data);
            data.markDirty();
        }
        if (!data.loaded) throw new IllegalArgumentException("实例材料存档无效，保留原文件");
        return data;
    }

    MaterialContainer container(UUID id) {
        StoredContainer stored = containers.get(id);
        if (stored == null) {
            NBTTagCompound record = new NBTTagCompound();
            NBTTagList items = new NBTTagList();
            record.setString("id", id.toString());
            record.setLong("revision", 0);
            record.setTag("items", items);
            stored = new StoredContainer(record, items, 0, Collections.emptyMap(), order.size());
            containers.put(id, stored);
            order.add(stored);
            records.appendTag(record);
            markDirty();
        }
        return stored.material;
    }

    /** 实例事实删除并保存成功后调用；仅回收该实例的空容器，保留其他用户数据。 */
    boolean removeDeletedEmpty(UUID id) {
        StoredContainer stored = containers.get(id);
        if (stored == null) return false;
        if (!stored.material.empty()) throw new IllegalStateException("已删除实例仍有材料，保留库存：" + id);
        int lastIndex = order.size() - 1;
        StoredContainer last = order.remove(lastIndex);
        records.removeTag(lastIndex);
        if (stored.index != lastIndex) {
            order.set(stored.index, last);
            last.index = stored.index;
            records.func_150304_a(last.index, last.record);
        }
        containers.remove(id);
        stored.linked = false;
        markDirty();
        return true;
    }

    @Override
    public void readFromNBT(NBTTagCompound root) {
        if (!root.hasKey("format", 3) || root.getInteger("format") != 1 || !root.hasKey("instances", 9))
            throw new IllegalArgumentException("实例库存格式无效");
        Map<UUID, StoredContainer> restored = new LinkedHashMap<>();
        List<StoredContainer> restoredOrder = new ArrayList<>();
        NBTTagList instances = compounds(root, "instances");
        for (int i = 0; i < instances.tagCount(); i++) {
            NBTTagCompound record = instances.getCompoundTagAt(i);
            UUID id = UUID.fromString(record.getString("id"));
            if (!record.hasKey("items", 9) || !record.hasKey("revision", 4))
                throw new IllegalArgumentException("实例库存记录不完整：" + id);
            Map<String, MaterialContainer.Entry> entries = new LinkedHashMap<>();
            NBTTagList items = compounds(record, "items");
            for (int j = 0; j < items.tagCount(); j++) {
                NBTTagCompound item = items.getCompoundTagAt(j);
                String identity = item.getString("identity");
                int damage = item.getInteger("damage");
                if (!item.hasKey("identity", 8) || !item.hasKey("damage", 3)
                    || !identity.contains(":")
                    || damage < 0
                    || !item.hasKey("count", 4)
                    || item.hasKey("data") && !item.hasKey("data", 7))
                    throw new IllegalArgumentException("实例物品身份无效：" + id);
                byte[] data = item.hasKey("data", 7) ? item.getByteArray("data") : null;
                if (data != null && data.length > club.heiqi.qz_architect.core.material.MaterialDemand.MAX_DATA_BYTES)
                    throw new IllegalArgumentException("实例物品资料超限：" + id);
                String key = ForgeMaterialItems.key(identity, damage, data);
                if (entries.put(
                    key,
                    new MaterialContainer.Entry(
                        new MaterialContainer.Key(key, identity, damage, data),
                        item.getLong("count")))
                    != null) throw new IllegalArgumentException("实例库存身份重复：" + id);
            }
            StoredContainer stored = new StoredContainer(record, items, record.getLong("revision"), entries, i);
            if (restored.put(id, stored) != null) throw new IllegalArgumentException("实例库存重复：" + id);
            restoredOrder.add(stored);
        }
        for (StoredContainer old : order) old.linked = false;
        containers.clear();
        containers.putAll(restored);
        order.clear();
        order.addAll(restoredOrder);
        records = instances;
        loaded = true;
    }

    private static NBTTagList compounds(NBTTagCompound root, String key) {
        if (!root.hasKey(key, 9)) throw new IllegalArgumentException("库存列表缺失：" + key);
        NBTTagList list = (NBTTagList) root.getTag(key);
        if (list.tagCount() > 0 && list.func_150303_d() != 10) throw new IllegalArgumentException("库存列表元素类型无效：" + key);
        return list;
    }

    /** MapStorage 在同一宿主调用中同步压缩写入；镜像仍由本对象独占，保存期间无跨线程修改。 */
    @Override
    public void writeToNBT(NBTTagCompound root) {
        root.setInteger("format", 1);
        root.setTag("instances", records);
    }

    private final class StoredContainer {

        final NBTTagCompound record;
        final NBTTagList items;
        final MaterialContainer material;
        final Map<String, StoredItem> rows = new HashMap<>();
        final List<StoredItem> itemOrder = new ArrayList<>();
        int index;
        boolean linked = true;

        StoredContainer(NBTTagCompound record, NBTTagList items, long revision,
            Map<String, MaterialContainer.Entry> restored, int index) {
            this.record = record;
            this.items = items;
            this.index = index;
            int position = 0;
            for (MaterialContainer.Entry entry : restored.values()) {
                StoredItem item = new StoredItem(entry.item.key, items.getCompoundTagAt(position), position++);
                rows.put(item.key, item);
                itemOrder.add(item);
            }
            material = new MaterialContainer(revision, restored, this::changed);
        }

        void changed(String key, MaterialContainer.Entry value, long revision) {
            if (!linked) throw new IllegalStateException("已移除实例库存仍被修改：" + record.getString("id"));
            markDirty();
            StoredItem old = rows.get(key);
            if (value == null) {
                if (old == null) throw new IllegalStateException("库存镜像缺少物品：" + key);
                int lastIndex = itemOrder.size() - 1;
                StoredItem last = itemOrder.remove(lastIndex);
                items.removeTag(lastIndex);
                if (old.index != lastIndex) {
                    itemOrder.set(old.index, last);
                    last.index = old.index;
                    items.func_150304_a(last.index, last.record);
                }
                rows.remove(key);
            } else if (old != null) old.record.setLong("count", value.count);
            else {
                NBTTagCompound item = new NBTTagCompound();
                item.setString("identity", value.item.identity);
                item.setInteger("damage", value.item.damage);
                item.setLong("count", value.count);
                byte[] data = value.item.tag();
                if (data != null) item.setByteArray("data", data);
                StoredItem added = new StoredItem(key, item, itemOrder.size());
                rows.put(key, added);
                itemOrder.add(added);
                items.appendTag(item);
            }
            record.setLong("revision", revision);
        }
    }

    private static final class StoredItem {

        final String key;
        final NBTTagCompound record;
        int index;

        StoredItem(String key, NBTTagCompound record, int index) {
            this.key = key;
            this.record = record;
            this.index = index;
        }
    }
}
