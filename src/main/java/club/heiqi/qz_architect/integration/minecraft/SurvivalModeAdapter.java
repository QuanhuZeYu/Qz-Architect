package club.heiqi.qz_architect.integration.minecraft;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.world.WorldServer;

/**
 * 生存模式物品栏语义：无限制编辑、真实的物品栏预检与消耗。
 * 计数/扣减逻辑保留在包私有的 {@link ConsumableInventory} 接缝上，
 * 从而无需 EntityPlayerMP 即可单元测试。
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
    public InventoryVerdict preflightInventory(EntityPlayerMP player, List<RequiredItemStack> required) {
        return verifyInventory(wrap(player.inventory.mainInventory), required);
    }

    @Override
    public void consume(EntityPlayerMP player, List<RequiredItemStack> required) {
        decrementInventory(wrap(player.inventory.mainInventory), required);
        player.inventory.markDirty();
    }

    @Override
    public boolean restoreTileEntityData(Block block, TileEntityData tileEntityData) {
        // 生存模式从不克隆容器物品栏 NBT：放置的容器保留 APPLY 期间创建的空
        // TileEntity，因此蓝图内容无法被复制。
        return !VanillaContainerBlocks.isContainer(block);
    }

    @Override
    public String modeName() {
        return "survival";
    }

    /**
     * 聚合后的需求与当前物品栏的对照。
     *
     * <p>与 {@link #preflightInventory} 同源同刻：同一份 {@code aggregate} 与同一份物品栏快照，
     * 因此明细里的缺口与 NOT_ENOUGH_ITEMS 的判定不会互相矛盾。</p>
     */
    @Override
    public List<MaterialLine> materialDetail(EntityPlayerMP player, List<RequiredItemStack> required) {
        if (required.isEmpty()) {
            return Collections.emptyList();
        }
        ConsumableInventory inventory = wrap(player.inventory.mainInventory);
        List<MaterialLine> lines = new ArrayList<MaterialLine>();
        for (Aggregate entry : aggregate(required).values()) {
            lines.add(new MaterialLine(
                registryName(entry.requirement),
                entry.requirement.getDamage(),
                entry.requirement.getTileEntityNbt() != null,
                entry.count,
                countAvailable(inventory, entry.requirement)));
        }
        return lines;
    }

    /**
     * 物品注册名（不是本地化名）：只用于展示，客户端不据此判定。
     *
     * @param requirement 需求条目
     * @return 注册名；物品未注册时回落未本地化名
     */
    private static String registryName(RequiredItemStack requirement) {
        Object name = Item.itemRegistry.getNameForObject(requirement.getItem());
        return name == null ? requirement.getItem().getUnlocalizedName() : name.toString();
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

    static InventoryVerdict verifyInventory(ConsumableInventory inventory, List<RequiredItemStack> required) {
        Map<Object, Aggregate> aggregated = aggregate(required);
        List<String> shortages = new ArrayList<String>();
        for (Aggregate entry : aggregated.values()) {
            int available = countAvailable(inventory, entry.requirement);
            if (available < entry.count) {
                shortages.add(describe(entry.requirement, entry.count - available));
            }
        }
        if (shortages.isEmpty()) {
            return InventoryVerdict.sufficient();
        }
        StringBuilder description = new StringBuilder();
        for (String shortage : shortages) {
            if (description.length() > 0) {
                description.append("; ");
            }
            description.append(shortage);
        }
        return InventoryVerdict.shortage(description.toString());
    }

    /**
     * 从物品栏扣减聚合后的需求。在触碰任何槽位之前重新校验完整需求；
     * 中途失败时，已扣减的槽位先还原为调用前的快照，再传播失败。
     */
    static void decrementInventory(ConsumableInventory inventory, List<RequiredItemStack> required) {
        Map<Object, Aggregate> aggregated = aggregate(required);
        for (Aggregate entry : aggregated.values()) {
            if (countAvailable(inventory, entry.requirement) < entry.count) {
                throw new IllegalStateException(
                    "Placement item requirement is no longer satisfied: " + describe(entry.requirement, entry.count));
            }
        }

        List<Decrement> decrements = new ArrayList<Decrement>();
        try {
            for (Aggregate entry : aggregated.values()) {
                int remaining = entry.count;
                for (int index = 0; index < inventory.size() && remaining > 0; index++) {
                    ItemStack stack = inventory.slot(index);
                    if (entry.requirement.matches(stack)) {
                        int take = Math.min(remaining, stack.stackSize);
                        decrements.add(new Decrement(index, ItemStack.copyItemStack(stack)));
                        stack.stackSize -= take;
                        if (stack.stackSize <= 0) {
                            inventory.setSlot(index, null);
                        }
                        remaining -= take;
                    }
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            for (int index = decrements.size() - 1; index >= 0; index--) {
                Decrement decrement = decrements.get(index);
                inventory.setSlot(decrement.slot, decrement.original);
            }
            throw failure;
        }
    }

    static Map<Object, Aggregate> aggregate(List<RequiredItemStack> required) {
        Map<Object, Aggregate> aggregated = new LinkedHashMap<Object, Aggregate>();
        for (RequiredItemStack entry : required) {
            Aggregate group = aggregated.get(entry.identityKey());
            if (group == null) {
                group = new Aggregate(entry);
                aggregated.put(entry.identityKey(), group);
            }
            group.count++;
        }
        return aggregated;
    }

    private static int countAvailable(ConsumableInventory inventory, RequiredItemStack requirement) {
        int available = 0;
        for (int index = 0; index < inventory.size(); index++) {
            ItemStack stack = inventory.slot(index);
            if (requirement.matches(stack)) {
                available += stack.stackSize;
            }
        }
        return available;
    }

    private static String describe(RequiredItemStack requirement, int missing) {
        String name = requirement.getItem().getUnlocalizedName();
        if (requirement.getTileEntityNbt() != null) {
            return missing + "x " + name + " (NBT-matched)";
        }
        return missing + "x " + name + ":" + requirement.getDamage();
    }

    private static final class Aggregate {

        private final RequiredItemStack requirement;
        private int count;

        private Aggregate(RequiredItemStack requirement) {
            this.requirement = requirement;
        }
    }

    private static final class Decrement {

        private final int slot;
        private final ItemStack original;

        private Decrement(int slot, ItemStack original) {
            this.slot = slot;
            this.original = original;
        }
    }
}
