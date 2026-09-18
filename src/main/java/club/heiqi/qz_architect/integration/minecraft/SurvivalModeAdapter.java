package club.heiqi.qz_architect.integration.minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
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

    public static final SurvivalModeAdapter INSTANCE = new SurvivalModeAdapter();

    private SurvivalModeAdapter() {}

    @Override
    public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
        return true;
    }

    @Override
    public InventoryVerdict escrowMaterials(
        EntityPlayerMP player, MaterialRequirements required, MaterialBuffer buffer) {
        InventoryVerdict verdict = escrow(wrap(player.inventory.mainInventory), required, buffer);
        if (verdict.isSufficient()) {
            player.inventory.markDirty();
        }
        return verdict;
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
     * @return 充足，或短缺描述
     */
    static InventoryVerdict escrow(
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
            return InventoryVerdict.shortage(join(shortages));
        }

        List<Decrement> decrements = new ArrayList<Decrement>();
        List<Deposit> deposits = new ArrayList<Deposit>();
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
                buffer.deposit(pending.key, pending.count);
                deposits.add(new Deposit(pending.key, pending.count));
            }
        } catch (RuntimeException | LinkageError failure) {
            for (int index = decrements.size() - 1; index >= 0; index--) {
                Decrement decrement = decrements.get(index);
                inventory.setSlot(decrement.slot, decrement.original);
            }
            for (int index = deposits.size() - 1; index >= 0; index--) {
                Deposit deposit = deposits.get(index);
                // 撤回自己刚记的条目：这里的失败必须发生在同一个栈帧内可逆
                buffer.withdraw(deposit.key, deposit.amount);
            }
            throw failure;
        }
        return InventoryVerdict.sufficient();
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
