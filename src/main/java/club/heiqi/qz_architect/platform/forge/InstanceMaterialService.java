package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;
import club.heiqi.qz_architect.platform.forge.instance.MergedMaterialItem;

/** 服务器宿主线程负责材料转移；玩家槽位与实例容器在同一机会更新，版本与精确键校验过期意图。 */
final class InstanceMaterialService {

    private static final String CURSOR_PREFIX = "k1:";
    private static final int ITEM_KEY_LENGTH = 64;
    private final InstanceMaterialData data;

    InstanceMaterialService(InstanceMaterialData data) {
        this.data = data;
    }

    Materials.Page page(InstanceFacts facts, EntityPlayerMP player, String cursor, boolean locked) throws IOException {
        MaterialContainer container = data.container(facts.id);
        String after = null;
        if (cursor != null && !cursor.isEmpty()) {
            if (!cursor.startsWith(CURSOR_PREFIX) || cursor.length() != CURSOR_PREFIX.length() + ITEM_KEY_LENGTH)
                throw new IllegalArgumentException("实例库存游标已失效，请返回首页");
            after = cursor.substring(CURSOR_PREFIX.length());
            for (int i = 0; i < after.length(); i++) {
                char c = after.charAt(i);
                if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) throw new IllegalArgumentException("实例库存游标无效");
            }
        }
        // 背包是完整槽位快照；库存同时受行数与整页资料额度约束，避免一次回执复制无限工作集。
        long bytes = Materials
            .pageBytes(CURSOR_PREFIX + "0000000000000000000000000000000000000000000000000000000000000000");
        List<Materials.Source> sources = new ArrayList<>();
        for (int slot = 0; slot < player.inventory.mainInventory.length; slot++) {
            ItemStack stack = player.inventory.mainInventory[slot];
            MaterialContainer.Key key = ForgeStoredItems.key(stack);
            if (key == null) continue;
            Materials.Source source = new Materials.Source(
                slot,
                key.key,
                key.identity,
                key.damage,
                key.tag(),
                key.identity,
                stack.stackSize);
            bytes += source.memoryBytes();
            if (bytes > Materials.MAX_PAGE_BYTES) throw new IOException("背包完整物品资料超过材料快照工作集额度");
            sources.add(source);
        }
        List<Materials.Row> rows = new ArrayList<>();
        String last = after;
        boolean more = false;
        for (MaterialContainer.Entry entry : container.entriesAfter(after)) {
            if (rows.size() == Materials.MAX_ROWS) {
                more = true;
                break;
            }
            Materials.Row row = new Materials.Row(
                entry.item.key,
                entry.item.identity,
                entry.item.damage,
                entry.item.tag(),
                0,
                entry.count);
            if (bytes + row.memoryBytes() > Materials.MAX_PAGE_BYTES) {
                if (rows.isEmpty()) throw new IOException("背包快照与首项库存完整资料合计超过材料页工作集额度");
                more = true;
                break;
            }
            bytes += row.memoryBytes();
            rows.add(row);
            last = entry.item.key;
        }
        String next = more ? CURSOR_PREFIX + last : "";
        return new Materials.Page(
            facts.id,
            container.revision(),
            facts.revision,
            more,
            !container.empty(),
            locked,
            next,
            rows,
            sources);
    }

    long revision(InstanceFacts facts) {
        return data.container(facts.id)
            .revision();
    }

    /** 宿主一次叠合需求、实例库存和背包；按统计完整性构造材料行后再筛选。 */
    List<MaterialPreparation.Item> preparation(InstanceFacts facts, EntityPlayerMP player,
        MaterialDemandService.PreparedPage prepared, MaterialPreparation.Filter filter) throws IOException {
        MaterialContainer container = data.container(facts.id);
        Map<String, Long> available = new LinkedHashMap<>();
        for (ItemStack stack : player.inventory.mainInventory) {
            MaterialContainer.Key item = ForgeStoredItems.key(stack);
            if (item != null) available.merge(item.key, (long) stack.stackSize, Math::addExact);
        }
        List<MaterialPreparation.Item> rows = new ArrayList<>(prepared.demand.rows.size());
        boolean complete = prepared.demand.complete && prepared.demand.unsupported == 0;
        for (int i = 0; i < prepared.demand.rows.size(); i++) {
            String key = prepared.keys.get(i);
            MaterialContainer.Entry entry = container.entry(key);
            MaterialPreparation.Item item = new MaterialPreparation.Item(
                prepared.demand.rows.get(i),
                key,
                entry == null ? 0 : entry.count,
                available.getOrDefault(key, 0L),
                complete);
            if (filter.accepts(item)) rows.add(item);
        }
        return rows;
    }

    private MaterialContainer current(InstanceFacts facts, long revision, boolean locked) {
        if (locked) throw new IllegalArgumentException("请先停止实例建造并等待收尾再存取材料");
        MaterialContainer container = data.container(facts.id);
        if (container.revision() != revision) throw new IllegalArgumentException("实例库存已变化，请刷新");
        return container;
    }

    Materials.Result fill(InstanceFacts facts, EntityPlayerMP player, int slot, String expected, long revision,
        boolean locked) throws IOException {
        MaterialContainer container = current(facts, revision, locked);
        if (slot < 0 || slot >= player.inventory.mainInventory.length) throw new IllegalArgumentException("背包槽位无效");
        ItemStack stack = player.inventory.mainInventory[slot];
        MaterialContainer.Key item = ForgeStoredItems.key(stack);
        if (item == null || !item.key.equals(expected)) throw new IllegalArgumentException("背包物品已变化，请刷新");
        if (ForgeStoredItems.restore(item, 1) == null) throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留背包物品");
        int moved = stack.stackSize;
        container.checkAdd(item, moved);
        container.add(item, moved);
        player.inventory.mainInventory[slot] = null;
        changed(player);
        return result(facts, container, moved, moved);
    }

    Materials.Result withdraw(InstanceFacts facts, EntityPlayerMP player, String key, long revision, boolean locked)
        throws IOException {
        MaterialContainer.Entry entry = data.container(facts.id)
            .entry(key);
        if (entry == null) throw new IllegalArgumentException("库存物品已变化，请刷新");
        ItemStack sample = ForgeStoredItems.restore(entry.item, 1);
        if (sample == null) throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留实例库存");
        return withdraw(
            facts,
            player,
            key,
            Math.min(sample.getMaxStackSize(), player.inventory.getInventoryStackLimit()),
            revision,
            locked);
    }

    Materials.Result withdraw(InstanceFacts facts, EntityPlayerMP player, String key, long amount, long revision,
        boolean locked) throws IOException {
        if (amount <= 0) throw new IllegalArgumentException("取回数量须为正整数");
        MaterialContainer container = current(facts, revision, locked);
        MaterialContainer.Entry entry = container.entry(key);
        if (entry == null) throw new IllegalArgumentException("库存物品已变化，请刷新");
        ItemStack sample = ForgeStoredItems.restore(entry.item, 1);
        if (sample == null) throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留实例库存");
        int limit = Math.min(sample.getMaxStackSize(), player.inventory.getInventoryStackLimit());
        if (limit <= 0) throw new IllegalArgumentException("物品栈数量上限无效");
        long requested = Math.min(entry.count, amount), remaining = requested;
        ItemStack[] replacement = player.inventory.mainInventory.clone();
        // 独立计划先填同类栈、再填空位，确认后统一转移；原版便捷入口在创造模式满背包时会丢弃物品。
        for (int phase = 0; phase < 2 && remaining > 0; phase++)
            for (int slot = 0; slot < replacement.length && remaining > 0; slot++) {
                ItemStack stack = replacement[slot];
                if ((phase == 0) != (stack != null)) continue;
                if (stack != null) {
                    MaterialContainer.Key actual = ForgeStoredItems.key(stack);
                    if (actual == null || !key.equals(actual.key) || !stack.isStackable()) continue;
                }
                int capacity = stack == null ? limit
                    : Math.min(stack.getMaxStackSize(), player.inventory.getInventoryStackLimit()) - stack.stackSize;
                int moved = (int) Math.min(remaining, Math.max(0, capacity));
                if (moved == 0) continue;
                ItemStack next = ForgeStoredItems.restore(entry.item, (stack == null ? 0 : stack.stackSize) + moved);
                if (next == null) throw new IllegalArgumentException("物品资料重建失败，保留原库存");
                replacement[slot] = next;
                remaining -= moved;
            }
        long moved = requested - remaining;
        if (moved > 0) {
            container.remove(key, moved);
            System.arraycopy(replacement, 0, player.inventory.mainInventory, 0, replacement.length);
            changed(player);
        }
        return result(facts, container, moved, requested);
    }

    List<MaterialDemand.Row> candidates(EntityPlayerMP player) throws IOException {
        List<MaterialDemand.Row> rows = new ArrayList<>();
        for (ItemStack stack : player.inventory.mainInventory) {
            MaterialContainer.Key item = ForgeStoredItems.key(stack);
            if (item != null) rows.add(new MaterialDemand.Row(item.identity, item.damage, 1, item.tag()));
        }
        return rows;
    }

    /** 当前模式剩余需求减精确库存；计划全部完成后统一更新容器和玩家背包。 */
    Materials.Result replenish(InstanceFacts facts, EntityPlayerMP player, long revision, boolean locked,
        MaterialDemand.Page demand) throws IOException {
        return replenish(facts, player, revision, locked, demand, null, Long.MAX_VALUE);
    }

    Materials.Result replenish(InstanceFacts facts, EntityPlayerMP player, long revision, boolean locked,
        MaterialDemand.Page demand, String selected, long maximum) throws IOException {
        if (maximum <= 0) throw new IllegalArgumentException("补充数量须为正整数");
        MaterialContainer container = current(facts, revision, locked);
        Map<String, Long> missing = new LinkedHashMap<>();
        long requested = 0;
        for (MaterialDemand.Row row : demand.rows) {
            String key = ForgeMaterialItems.key(row.identity, row.damage, row.data());
            if (selected != null && !selected.equals(key)) continue;
            MaterialContainer.Entry stored = container.entry(key);
            long need = Math.min(maximum, Math.max(0, row.count - (stored == null ? 0 : stored.count)));
            if (need > 0) {
                missing.put(key, need);
                requested = Math.addExact(requested, need);
            }
        }
        ItemStack[] replacement = player.inventory.mainInventory.clone();
        Map<String, MaterialContainer.Entry> additions = new LinkedHashMap<>();
        long moved = 0;
        for (int slot = 0; slot < replacement.length; slot++) {
            ItemStack stack = replacement[slot];
            MaterialContainer.Key item = ForgeStoredItems.key(stack);
            if (item == null) continue;
            long need = missing.getOrDefault(item.key, 0L);
            if (need == 0) continue;
            if (ForgeStoredItems.restore(item, 1) == null) throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留背包物品");
            int amount = (int) Math.min(need, stack.stackSize);
            MaterialContainer.Entry previous = additions.get(item.key);
            additions.put(
                item.key,
                new MaterialContainer.Entry(item, Math.addExact(previous == null ? 0 : previous.count, amount)));
            missing.put(item.key, need - amount);
            moved = Math.addExact(moved, amount);
            if (amount == stack.stackSize) replacement[slot] = null;
            else {
                replacement[slot] = stack.copy();
                replacement[slot].stackSize -= amount;
            }
        }
        Math.addExact(container.revision(), additions.size());
        for (MaterialContainer.Entry entry : additions.values()) container.checkAdd(entry.item, entry.count);
        if (moved > 0) {
            for (MaterialContainer.Entry entry : additions.values()) container.add(entry.item, entry.count);
            System.arraycopy(replacement, 0, player.inventory.mainInventory, 0, replacement.length);
            changed(player);
        }
        return new Materials.Result(
            facts.id,
            moved == requested ? Materials.Code.OK : Materials.Code.PARTIAL,
            moved,
            requested,
            container.revision(),
            demand.unresolved,
            false,
            "");
    }

    /** 调用方持续持有实例变更锁；成功生成才扣除当前项，失败保留实例与尚未转移的库存。 */
    JobScheduler.Job release(InstanceFacts facts, Supplier<EntityPlayerMP> current, BooleanSupplier active,
        Consumer<String> completed) {
        return new DropRelease(facts, current, active, completed);
    }

    private final class DropRelease implements JobScheduler.Job {

        private final InstanceFacts facts;
        private final MaterialContainer container;
        private final Supplier<EntityPlayerMP> current;
        private final BooleanSupplier active;
        private final Consumer<String> completed;
        private boolean finished;
        private String dropping = "";

        DropRelease(InstanceFacts facts, Supplier<EntityPlayerMP> current, BooleanSupplier active,
            Consumer<String> completed) {
            this.facts = facts;
            this.container = data.container(facts.id);
            this.current = current;
            this.active = active;
            this.completed = completed;
        }

        @Override
        public JobStep advance(long deadline) {
            if (finished) return JobStep.DONE;
            if (!active.getAsBoolean()) return finish("单人会话已关闭，余料沿世界保存");
            try {
                while (System.nanoTime() < deadline) {
                    EntityPlayerMP player = current.get();
                    MaterialContainer.Entry entry = container.first();
                    if (entry == null) return finish("");
                    dropping = entry.item.key;
                    ItemStack prototype = ForgeStoredItems.restore(entry.item, 1);
                    if (prototype == null) return finish("物品当前无法精确重建：" + entry.item.identity);
                    boolean merged = prototype.isStackable() && !prototype.isItemDamaged();
                    long amount = merged ? entry.count : 1;
                    // 扣减版本先验证，避免实体已生成后才发现库存版本不能继续递增。
                    Math.incrementExact(container.revision());
                    Entity dropped;
                    if (merged) dropped = new MergedMaterialItem(player.worldObj, player.posX, player.posY,
                        player.posZ, entry.item, prototype, amount);
                    else {
                        EntityItem ordinary = new EntityItem(player.worldObj, player.posX, player.posY,
                            player.posZ, prototype);
                        dropped = ordinary;
                        // Forge 的默认替换会先成功生成自定义实体再返回 false；在本边界直接取得实际生成对象。
                        if (prototype.getItem().hasCustomEntity(prototype)) {
                            Entity custom = prototype.getItem().createEntity(player.worldObj, ordinary, prototype);
                            if (custom != null) dropped = custom;
                        }
                    }
                    if (dropped instanceof EntityItem) ((EntityItem) dropped).delayBeforeCanPickup = 10;
                    final boolean spawned;
                    try {
                        spawned = player.worldObj.spawnEntityInWorld(dropped);
                    } catch (RuntimeException failure) {
                        // 世界先加入实体再通知跟踪器；后置通知失败时，已归世界的这一份仍须从库存扣除。
                        if (player.worldObj.loadedEntityList.contains(dropped)) container.remove(entry.item.key, amount);
                        throw failure;
                    }
                    if (!spawned) return finish("世界拒绝生成物品：" + entry.item.identity);
                    container.remove(entry.item.key, amount);
                }
                return JobStep.CONTINUE;
            } catch (IllegalArgumentException failure) {
                return finish(failure.toString());
            } catch (IOException | ArithmeticException failure) {
                ServerRuntime.LOG.error("取消实例余料释放失败 instance=" + facts.id + " key=" + dropping, failure);
                return finish(failure.toString());
            } catch (RuntimeException failure) {
                ServerRuntime.LOG.error("取消实例余料释放异常 instance=" + facts.id + " key=" + dropping, failure);
                return finish("物品生成异常：" + failure.getMessage());
            }
        }

        private JobStep finish(String problem) {
            if (!finished) {
                finished = true;
                completed.accept(problem);
            }
            return JobStep.DONE;
        }
    }

    private void changed(EntityPlayerMP player) {
        data.markDirty();
        player.inventory.markDirty();
        player.inventoryContainer.detectAndSendChanges();
    }

    private static Materials.Result result(InstanceFacts facts, MaterialContainer container, long moved,
        long requested) {
        return new Materials.Result(
            facts.id,
            moved == requested ? Materials.Code.OK : Materials.Code.PARTIAL,
            moved,
            requested,
            container.revision(),
            0,
            false,
            "");
    }
}
