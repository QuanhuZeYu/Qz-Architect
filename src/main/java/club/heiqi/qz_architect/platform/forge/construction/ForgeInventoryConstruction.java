package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.block.BlockJukebox.TileEntityJukebox;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.content.vanilla.InventoryConstruction;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Result;
import club.heiqi.qz_architect.core.construction.ConstructionData.Status;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryCodec;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryMaterialItems;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;

/** 生存库存只补目标槽缺口；完整物品身份与实例库存共享，世界修改归现有施工 Source。 */
public final class ForgeInventoryConstruction implements ConstructionCapability {
    private static final int MAX_SLOTS = 4096;

    public static SemanticValue requested(ContentRecord record) {
        SemanticValue inventory = SemanticFields.get(record.value, "inventory");
        if (inventory != null) return inventory;
        SemanticValue item = SemanticFields.get(record.value, "record_item");
        return item == null ? null : SemanticValue.properties(
            SemanticValue.property("slots", SemanticValue.intValue(1)),
            SemanticValue.property("items", SemanticValue.list(Collections.singletonList(SemanticValue.properties(
                SemanticValue.property("slot", SemanticValue.intValue(0)), SemanticValue.property("item", item))))));
    }

    private static List<SemanticValue> entries(SemanticValue inventory) throws IOException {
        int slots = SemanticFields.integer(inventory, "slots", -1);
        SemanticValue items = SemanticFields.get(inventory, "items");
        if (slots < 0 || slots > MAX_SLOTS || items == null || items.type != SemanticValue.Type.LIST
            || items.list().size() > MAX_SLOTS) throw new IOException("库存施工结构或槽位额度无效");
        Set<Integer> seen = new HashSet<>();
        for (SemanticValue entry : items.list()) {
            int slot = SemanticFields.integer(entry, "slot", -1);
            if (slot < 0 || slot >= slots || !seen.add(slot)) throw new IOException("库存施工槽位越界或重复");
        }
        return items.list();
    }

    private static Map<Integer, SemanticValue> index(SemanticValue inventory) throws IOException {
        Map<Integer, SemanticValue> result = new HashMap<>();
        for (SemanticValue entry : entries(inventory))
            result.put(SemanticFields.integer(entry, "slot", -1), SemanticFields.get(entry, "item"));
        return result;
    }

    private static boolean matches(ItemStack desired, ItemStack actual) {
        return actual != null && desired.getItem() == actual.getItem()
            && desired.getItemDamage() == actual.getItemDamage() && ItemStack.areItemStackTagsEqual(desired, actual);
    }

    private static boolean sameOwner(String target, String actual) {
        return Objects.equals(target, actual) || ("minecraft:furnace".equals(target) || "minecraft:lit_furnace".equals(target))
            && ("minecraft:furnace".equals(actual) || "minecraft:lit_furnace".equals(actual));
    }

    private static boolean same(MaterialDemand.Row a, MaterialDemand.Row b) {
        return a != null && b != null && a.compareItem(b) == 0;
    }

    private static Material material(MaterialDemand.Row row, long count) {
        return new Material(row.identity, row.damage, count, row.data());
    }

    @Override public Result compare(ContentRecord target, Actual actual, Mode mode) {
        return plan(target, actual, mode, false).result;
    }
    @Override public Plan planStatic(ContentRecord target, Actual actual, Mode mode, boolean force) {
        return plan(target, actual, mode, force);
    }
    @Override public Plan plan(ContentRecord target, Actual actual, Mode mode, boolean force) {
        if (!actual.problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, actual.problem), null);
        if (SemanticFields.flag(actual.state, "inventory_owner_conflict"))
            return new Plan(Result.of(Status.CONFLICT, "容器所属主体状态或权限与目标不符，保留已有内容"), null);
        if (SemanticFields.flag(actual.state, "inventory_conflict"))
            return new Plan(Result.of(Status.CONFLICT, "目标槽已含其他物品或 NBT，保留已有内容"), null);
        String owner = SemanticFields.text(target.value, "owner");
        if (!sameOwner(owner, actual.identity))
            return new Plan(Result.of(Status.CONFLICT, "容器主体尚未安装或已被替换，保留现场"), null);
        try {
            SemanticValue wanted = requested(target), current = SemanticFields.get(actual.state, "inventory");
            if (wanted == null || current == null) return new Plan(Result.of(Status.UNSUPPORTED, "宿主缺少目标库存访问能力"), null);
            if (SemanticFields.integer(wanted, "slots", -1) != SemanticFields.integer(current, "slots", -2))
                return new Plan(Result.of(Status.UNSUPPORTED, "目标库存槽数与宿主不符"), null);
            Map<Integer, SemanticValue> existing = index(current);
            List<Material> materials = new ArrayList<>();
            for (SemanticValue entry : entries(wanted)) {
                int slot = SemanticFields.integer(entry, "slot", -1);
                MaterialDemand.Row desired = ForgeInventoryMaterialItems.resolve(SemanticFields.get(entry, "item"));
                SemanticValue present = existing.get(slot);
                MaterialDemand.Row before = present == null ? null : ForgeInventoryMaterialItems.resolve(present);
                if (desired == null || present != null && before == null)
                    return new Plan(Result.of(Status.UNSUPPORTED, "库存物品缺少完整精确身份"), null);
                if (before != null && !same(desired, before))
                    return new Plan(Result.of(Status.CONFLICT, "目标槽已含其他物品或 NBT，保留已有内容"), null);
                long missing = desired.count - (before == null ? 0 : before.count);
                if (missing > 0) materials.add(material(desired, missing));
            }
            if (materials.isEmpty()) return new Plan(Result.of(Status.SATISFIED, "目标槽内容已满足"), null);
            return new Plan(new Result(Status.NEEDED, materials.get(0), "需要填充容器内容"), new Action(
                Operation.INVENTORY, Collections.singletonList(new Placement(actual.target, owner, target.value, true, actual)),
                false, materials, Collections.emptyList()));
        } catch (IOException error) {
            throw new IllegalArgumentException("库存施工语义无效", error);
        }
    }

    /** 只访问本格 TileEntity 的本地槽，双箱两半按捕获归属各执行一次。 */
    private static final class Access {
        final IInventory inventory;
        final TileEntityJukebox jukebox;
        Access(Object tile) {
            inventory = tile instanceof IInventory ? (IInventory) tile : null;
            jukebox = tile instanceof TileEntityJukebox ? (TileEntityJukebox) tile : null;
        }
        int size() { return inventory != null ? inventory.getSizeInventory() : jukebox != null ? 1 : -1; }
        ItemStack get(int slot) { return inventory != null ? inventory.getStackInSlot(slot) : jukebox.func_145856_a(); }
        boolean accepts(int slot, ItemStack item) {
            return inventory != null ? inventory.isItemValidForSlot(slot, item) : item.getItem() instanceof net.minecraft.item.ItemRecord;
        }
        int limit(ItemStack item) { return Math.min(item.getMaxStackSize(), inventory == null ? 1 : inventory.getInventoryStackLimit()); }
        void set(int slot, ItemStack item) {
            if (inventory != null) inventory.setInventorySlotContents(slot, item);
            else jukebox.func_145857_a(item);
        }
    }

    static Actual read(WorldServer world, int[] p, Target target, ForgeBlockContent content, java.util.UUID actor) throws IOException {
        String identity = (String) Block.blockRegistry.getNameForObject(world.getBlock(p[0], p[1], p[2]));
        TileEntity tile = world.getTileEntity(p[0], p[1], p[2]);
        Access access = new Access(tile);
        ConstructionData.Interpretation observed = content.observeContent(identity,
            world.getBlockMetadata(p[0], p[1], p[2]), tile, target.interpretation);
        String problem = observed.semanticComplete ? observed.problem : "宿主内容身份无法完整解释";
        // 注册名不足以证明所属主体；GT的构造、配置和权限在同一只读owner检查中比较。
        if (target.interpretation != null
            && (club.heiqi.qz_architect.content.vanilla.VanillaChestNames.supports(target.interpretation.identity)
                || club.heiqi.qz_architect.content.gregtech.GregTechContracts.BASIC_MACHINE.equals(target.interpretation.identity))
            && !target.interpretation.semanticComplete) problem = target.interpretation.problem;
        if (problem.isEmpty() && (!ForgeChestNames.ownerMatches(target, tile)
            || !ForgeGregTechConstruction.ownerMatches(world, p, target, content, actor)))
            return new Actual(target, observed.identity, SemanticValue.properties(
                SemanticValue.property("inventory_owner_conflict", SemanticValue.bool(true))),
                world.getBlockMetadata(p[0], p[1], p[2]), tile != null, true, Collections.emptyList(), false, "");
        if (!problem.isEmpty()) return new Actual(target, observed.identity, SemanticValue.properties(),
            world.getBlockMetadata(p[0], p[1], p[2]), tile != null, true, Collections.emptyList(), false, problem);
        return inspect(target, observed.identity, world.getBlockMetadata(p[0], p[1], p[2]), tile != null, access, problem);
    }

    static Actual readInventory(Target target, String identity, int token, IInventory inventory, String problem) throws IOException {
        return inspect(target, identity, token, false, new Access(inventory), problem);
    }

    private static Actual inspect(Target target, String identity, int token, boolean tileEntity, Access access, String problem) throws IOException {
        SemanticValue state = SemanticValue.properties();
        SemanticValue wanted = requested(target.content);
        if (access.size() < 0) problem = "宿主缺少目标库存访问能力";
        else if (access.size() > MAX_SLOTS) problem = "宿主库存超过单项槽位额度";
        else {
            List<SemanticValue> items = new ArrayList<>();
            for (SemanticValue entry : entries(wanted)) {
                int slot = SemanticFields.integer(entry, "slot", -1);
                if (slot >= access.size()) { problem = "目标库存槽位超出宿主范围"; break; }
                SemanticValue desiredItem = SemanticFields.get(entry, "item");
                MaterialDemand.Row key = ForgeInventoryMaterialItems.resolve(desiredItem);
                ItemStack desired = ItemStack.loadItemStackFromNBT(ForgeInventoryCodec.itemTag(desiredItem));
                if (key == null || desired == null || desired.stackSize > access.limit(desired)) {
                    problem = "目标物品无法编码或数量超过宿主槽位上限"; break;
                }
                MaterialContainer.Key encoded = ForgeStoredItems.key(desired);
                if (encoded == null || !same(key, new MaterialDemand.Row(encoded.identity, encoded.damage, 1, encoded.tag()))) {
                    problem = "目标物品资料无法无损写入宿主"; break;
                }
                ItemStack stack = access.get(slot);
                if (stack != null && stack.stackSize > 0) {
                    // 直接比较宿主已有标签，只保留目标规范资料和现场数量，避免复制无关大 NBT。
                    if (!matches(desired, stack)) return new Actual(target, identity,
                        SemanticValue.properties(SemanticValue.property("inventory_conflict", SemanticValue.bool(true))),
                        token, tileEntity, true, Collections.emptyList(), false, "");
                    SemanticValue item = SemanticFields.with(desiredItem, "count", SemanticValue.intValue(stack.stackSize));
                    items.add(SemanticValue.properties(SemanticValue.property("slot", SemanticValue.intValue(slot)),
                        SemanticValue.property("item", item)));
                }
                if ((stack == null || stack.stackSize < desired.stackSize) && !access.accepts(slot, desired)) {
                    problem = "宿主槽拒绝目标物品插入：slot=" + slot; break;
                }
            }
            state = SemanticValue.properties(SemanticValue.property("inventory", SemanticValue.properties(
                SemanticValue.property("slots", SemanticValue.intValue(access.size())),
                SemanticValue.property("items", SemanticValue.list(items)))));
        }
        return new Actual(target, identity, state, token,
            tileEntity, true, Collections.emptyList(), false, problem);
    }

    @FunctionalInterface interface Observation { Actual read() throws IOException; }

    static Outcome executeInventory(Action action, IInventory inventory, Observation observation, java.util.function.BooleanSupplier live) throws IOException {
        return fill(action, () -> new Access(inventory), observation, live, changed -> inventory.markDirty());
    }

    static Outcome execute(WorldServer world, int[] p, Action action, ForgeBlockContent content, java.util.UUID actor, java.util.function.BooleanSupplier active) throws IOException {
        TileEntity owner = world.getTileEntity(p[0], p[1], p[2]);
        return fill(action, () -> new Access(world.getTileEntity(p[0], p[1], p[2])), () -> read(world, p, action.target, content, actor),
            () -> active.getAsBoolean() && liveOwner(world, p, action.target, content, actor, owner)
                && ForgeChestNames.ownerMatches(action.target, owner)
                && (action.target.interpretation == null
                    || !club.heiqi.qz_architect.content.vanilla.VanillaChestNames.supports(action.target.interpretation.identity)
                    || world.getTileEntity(p[0], p[1], p[2]) == owner
                        && action.identity.equals(Block.blockRegistry.getNameForObject(world.getBlock(p[0], p[1], p[2])))), changed -> {
            TileEntity tile = world.getTileEntity(p[0], p[1], p[2]);
            if (tile != null) tile.markDirty();
            world.markBlockForUpdate(p[0], p[1], p[2]);
            if (tile instanceof TileEntityJukebox && changed) world.setBlockMetadataWithNotify(p[0], p[1], p[2], 1, 2);
        });
    }

    private static boolean liveOwner(WorldServer world, int[] p, Target target, ForgeBlockContent content, java.util.UUID actor, TileEntity owner) {
        if (target.interpretation == null
            || !club.heiqi.qz_architect.content.gregtech.GregTechContracts.BASIC_MACHINE.equals(target.interpretation.identity)) return true;
        try {
            return owner == world.getTileEntity(p[0], p[1], p[2]) && ForgeGregTechConstruction.ownerMatches(world, p, target, content, actor);
        } catch (IOException error) {
            throw new IllegalArgumentException("GT库存写入前所属主体检查失败", error);
        }
    }

    private static Outcome lost() {
        return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(), "库存通知期间载体或宿主占用已失效，保留预扣待核对");
    }

    private static Outcome fill(Action action, java.util.function.Supplier<Access> accessSource, Observation observation, java.util.function.BooleanSupplier live,
        java.util.function.Consumer<Boolean> changed) throws IOException {
        Actual before = observation.read();
        if (!before.problem.isEmpty() || !before.identity.equals(action.expected.identity)
            || before.sourceToken != action.expected.sourceToken || !Objects.equals(before.state, action.expected.state))
            return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), "容器现场已变化，保留内容");
        if (!live.getAsBoolean()) return lost();
        Access access = accessSource.get();
        List<Material> used = new ArrayList<>();
        boolean completed = true;
        Throwable problem = null;
        for (SemanticValue entry : entries(requested(action.target.content))) {
            int slot = SemanticFields.integer(entry, "slot", -1);
            MaterialDemand.Row desired = ForgeInventoryMaterialItems.resolve(SemanticFields.get(entry, "item"));
            ItemStack old = access.get(slot);
            long count = old == null ? 0 : old.stackSize;
            if (count >= desired.count) continue;
            ItemStack next = ItemStack.loadItemStackFromNBT(ForgeInventoryCodec.itemTag(SemanticFields.get(entry, "item")));
            if (old != null && !matches(next, old))
                return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(), "宿主槽在填充过程中已变化，内容需动态核对");
            if (!live.getAsBoolean()) return lost();
            try { access.set(slot, next); }
            catch (RuntimeException error) { problem = error; }
            if (!live.getAsBoolean()) return lost();
            ItemStack after = access.get(slot);
            // IInventory setter 没有接收量回执；非完整目标可能被同步转移，不能猜测退款。
            if (!matches(next, after) || after.stackSize != desired.count)
                return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(), "宿主库存回执无法确定实际插入量，内容需动态核对", problem);
            long inserted = (after == null ? 0 : after.stackSize) - count;
            if (inserted > 0) used.add(material(desired, inserted));
            if (after == null || after.stackSize < desired.count) completed = false;
            if (problem != null) { completed = false; break; }
        }
        if (!live.getAsBoolean()) return lost();
        Actual verified = observation.read();
        if (new ForgeInventoryConstruction().plan(action.target.content, verified, Mode.SURVIVAL, false).result.status != Status.SATISFIED)
            return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(), "宿主槽在填充后已变化，内容需动态核对", problem);
        try { changed.accept(!used.isEmpty()); }
        catch (RuntimeException error) { if (problem == null) problem = error; else problem.addSuppressed(error); }
        if (!live.getAsBoolean()) return lost();
        return new Outcome(Disposition.APPLIED, completed, used, Collections.emptyList(),
            completed ? "容器内容填充完成" : "宿主仅接受部分内容，保留已插入部分", problem);
    }
}
