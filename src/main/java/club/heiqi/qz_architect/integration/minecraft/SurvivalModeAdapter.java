package club.heiqi.qz_architect.integration.minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.Escrow;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.InventoryVerdict;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.world.WorldServer;

/**
 * 生存模式物品栏语义：材料以"从背包托管进投影容器"的方式离开玩家。
 *
 * <p>计数与搬运逻辑保留在包私有的 {@link ConsumableInventory} 接缝上，从而无需 EntityPlayerMP
 * 即可单元测试。</p>
 */
public final class SurvivalModeAdapter implements PlacementModeAdapter {

    /** 位于玩家主物品栏槽位之上的包私有测试接缝。 */
    interface ConsumableInventory {

        int size();

        ItemStack slot(int index);

        void setSlot(int index, ItemStack stack);
    }

    /** 没有可撤销内容的托管（短缺时一件都没搬）。 */
    private static final Runnable NOTHING_ESCROWED = new Runnable() {

        @Override
        public void run() {
            // 短缺路径不产生任何改动，撤销是空操作
        }
    };

    public static final SurvivalModeAdapter INSTANCE = new SurvivalModeAdapter();

    private SurvivalModeAdapter() {}

    @Override
    public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
        return true;
    }

    @Override
    public Escrow escrowMaterials(
        EntityPlayerMP player, MaterialRequirements required, MaterialBuffer buffer) {
        Escrow outcome = escrow(wrap(player.inventory.mainInventory), required, buffer);
        if (outcome.getVerdict().isSufficient()) {
            player.inventory.markDirty();
        }
        return outcome;
    }

    @Override
    public boolean restoreTileEntityData(Block block, int metadata, TileEntityData tileEntityData) {
        // 生存模式不恢复容器方块的 TE NBT：放置的容器保留 APPLY 期间创建的默认
        // TileEntity，因此蓝图内容不会随放置写进世界。判定问扩展点（含第三方模组容器）。
        return !club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters
            .isContainer(block, metadata);
    }

    @Override
    public String modeName() {
        return "survival";
    }

    /**
     * 把「需求 − 容器已有」的差额从物品栏搬进容器。
     *
     * <p><b>为什么按差额</b>：容器是跨会话的托管账。建造失败退回待填充时材料<b>留在容器里</b>
     * （玩家不能从容器取物），玩家再次填充只需要补差额；按完整需求再搬一次会把同一份材料收两遍。</p>
     *
     * <p><b>为什么先校验后施加</b>：物品栏与容器必须一起原子移动。先扣后校验会在"中途发现不够"时
     * 留下已经搬走的半份材料——它既过不了需求（投影仍待填充），也回不到玩家手里。
     * 施加阶段若仍抛异常（槽位写入失败），已扣槽位按调用前快照还原、已记条目从容器撤回。</p>
     *
     * @param inventory 物品栏接缝
     * @param required  聚合后的需求
     * @param buffer    投影虚拟容器
     * @return 托管凭据；撤销会把物品栏与容器一起还原到调用前
     */
    static Escrow escrow(
        ConsumableInventory inventory, MaterialRequirements required, MaterialBuffer buffer) {
        List<Pending> pendings = new ArrayList<Pending>();
        List<String> shortages = new ArrayList<String>();
        for (MaterialRequirements.Entry entry : required.entries()) {
            MaterialKey key = MaterialIdentities.keyOf(entry.getRequirement());
            long missing = (long) entry.getCount() - buffer.amountOf(key);
            if (missing <= 0L) {
                // 容器里已经有（上一次建造失败留下的存量）：不重复搬运
                continue;
            }
            long available = countAvailable(inventory, entry.getRequirement());
            if (available < missing) {
                shortages.add(describe(entry.getRequirement(), (int) (missing - available)));
                continue;
            }
            pendings.add(new Pending(entry.getRequirement(), key, (int) missing));
        }
        if (!shortages.isEmpty()) {
            return new Escrow(InventoryVerdict.shortage(join(shortages)), NOTHING_ESCROWED);
        }

        final List<Decrement> decrements = new ArrayList<Decrement>();
        final List<Deposit> deposits = new ArrayList<Deposit>();
        try {
            for (Pending pending : pendings) {
                int remaining = pending.count;
                for (int index = 0; index < inventory.size() && remaining > 0; index++) {
                    ItemStack stack = inventory.slot(index);
                    if (pending.requirement.matches(stack)) {
                        int take = Math.min(remaining, stack.stackSize);
                        decrements.add(new Decrement(index, ItemStack.copyItemStack(stack)));
                        stack.stackSize -= take;
                        if (stack.stackSize <= 0) {
                            inventory.setSlot(index, null);
                        }
                        remaining -= take;
                    }
                }
                int taken = pending.count - remaining;
                if (taken < pending.count) {
                    // 预检是**逐条**数可用量的，而物理上同一堆只能被一条需求消费：
                    // "无 NBT 需求 + 带 NBT 需求"并存时两条都能通过预检，施加阶段第二条却拿不到货。
                    // 这里按实际扣到的量入账并整份失败——整份入账会让容器凭空多记材料
                    //（独立审查探针实测：实搬 1 件、容器记 2 件）。
                    rollback(inventory, buffer, decrements, deposits);
                    return new Escrow(
                        InventoryVerdict.shortage(
                            describe(pending.requirement, pending.count - taken)),
                        NOTHING_ESCROWED);
                }
                buffer.deposit(pending.key, pending.count);
                deposits.add(new Deposit(pending.key, pending.count));
            }
        } catch (RuntimeException | LinkageError failure) {
            rollback(inventory, buffer, decrements, deposits);
            throw failure;
        }
        return new Escrow(InventoryVerdict.sufficient(), new Runnable() {

            @Override
            public void run() {
                rollback(inventory, buffer, decrements, deposits);
            }
        });
    }

    /**
     * 撤销一次搬运：已扣槽位按快照还原、已记条目从容器撤回。
     *
     * <p>两件事必须一起做——只还原背包会留下"玩家拿回了材料、容器里还记着一份"的账；
     * 只撤容器则材料凭空消失。撤回失败说明记账被并发改过（不该发生），如实记 ERROR。</p>
     */
    private static void rollback(
        ConsumableInventory inventory,
        MaterialBuffer buffer,
        List<Decrement> decrements,
        List<Deposit> deposits) {
        for (int index = decrements.size() - 1; index >= 0; index--) {
            Decrement decrement = decrements.get(index);
            inventory.setSlot(decrement.slot, decrement.original);
        }
        for (int index = deposits.size() - 1; index >= 0; index--) {
            Deposit deposit = deposits.get(index);
            if (!buffer.withdraw(deposit.key, deposit.amount)) {
                QzArchitect.LOG.error("Could not roll back the escrowed material " + deposit.key
                    + " (" + deposit.amount + "); the projection container is ahead of the player inventory");
            }
        }
    }

    static ConsumableInventory wrap(final ItemStack[] mainInventory) {
        Objects.requireNonNull(mainInventory, "mainInventory");
        return new ConsumableInventory() {

            @Override
            public int size() {
                return mainInventory.length;
            }

            @Override
            public ItemStack slot(int index) {
                return mainInventory[index];
            }

            @Override
            public void setSlot(int index, ItemStack stack) {
                mainInventory[index] = stack;
            }
        };
    }

    private static long countAvailable(ConsumableInventory inventory, RequiredItemStack requirement) {
        long available = 0L;
        for (int index = 0; index < inventory.size(); index++) {
            ItemStack stack = inventory.slot(index);
            if (requirement.matches(stack)) {
                available += stack.stackSize;
            }
        }
        return available;
    }

    private static String join(List<String> shortages) {
        StringBuilder description = new StringBuilder();
        for (String shortage : shortages) {
            if (description.length() > 0) {
                description.append("; ");
            }
            description.append(shortage);
        }
        return description.toString();
    }

    private static String describe(RequiredItemStack requirement, int missing) {
        String name = requirement.getItem().getUnlocalizedName();
        if (requirement.getTileEntityNbt() != null) {
            return missing + "x " + name + " (NBT-matched)";
        }
        return missing + "x " + name + ":" + requirement.getDamage();
    }

    /** 一条待搬运的需求：身份 + 差额。 */
    private static final class Pending {

        private final RequiredItemStack requirement;
        private final MaterialKey key;
        private final int count;

        private Pending(RequiredItemStack requirement, MaterialKey key, int count) {
            this.requirement = requirement;
            this.key = key;
            this.count = count;
        }
    }

    /** 已扣减的槽位快照（还原用）。 */
    private static final class Decrement {

        private final int slot;
        private final ItemStack original;

        private Decrement(int slot, ItemStack original) {
            this.slot = slot;
            this.original = original;
        }
    }

    /** 已写入容器的条目（撤回用）。 */
    private static final class Deposit {

        private final MaterialKey key;
        private final long amount;

        private Deposit(MaterialKey key, long amount) {
            this.key = key;
            this.amount = amount;
        }
    }
}
