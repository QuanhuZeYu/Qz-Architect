package club.heiqi.qz_architect.integration.minecraft;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.world.WorldServer;

/** 生存来源只扣实际可得材料；投影侧的 S/B 信用与保存由统一供料服务完成。 */
public final class SurvivalModeAdapter implements PlacementModeAdapter {

    /** 既有主物品栏槽位抽象；所有实际读写仍落到玩家主物品栏。 */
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
    public Escrow escrowMaterials(final EntityPlayerMP player, Map<MaterialRequirement, Long> missing) {
        final Escrow outcome = escrow(wrap(player.inventory.mainInventory), missing);
        try {
            if (!outcome.getTransferred().isEmpty()) {
                player.inventory.markDirty();
            }
            return new Escrow(outcome.getVerdict(), outcome.getTransferred(), new Runnable() {
                @Override
                public void run() {
                    outcome.undo();
                    if (!outcome.getTransferred().isEmpty()) {
                        player.inventory.markDirty();
                    }
                }
            });
        } catch (RuntimeException | Error failure) {
            undoAfterFailure(outcome, failure);
            throw failure;
        }
    }

    @Override
    public boolean restoreTileEntityData(Block block, int metadata, ComponentData tileEntityData, boolean classifiedContainer) {
        // 生存模式不克隆容器内容，沿用容器门控扩展点（含第三方模组容器）。
        return !classifiedContainer && !club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters
            .isContainer(block, metadata);
    }

    @Override
    public String modeName() {
        return "survival";
    }

    /**
     * 缺口使用 long，不把全蓝图额度截为 int。先在有界槽位副本上顺序分配，再一次施加。
     * 同一物理堆只能分配一次，避免无 NBT 与精确 NBT 的重叠需求虚增 transferred。
     * 部分可得照常扣取；只要回调抛出，来源自己恢复所有已尝试写入的槽位。
     */
    static Escrow escrow(final ConsumableInventory inventory, Map<MaterialRequirement, Long> missing) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(missing, "missing");
        final Map<Integer, ItemStack> previous = new LinkedHashMap<Integer, ItemStack>();
        final Map<Integer, ItemStack> next = new LinkedHashMap<Integer, ItemStack>();
        Map<MaterialIdentity, Long> stock = new LinkedHashMap<MaterialIdentity, Long>();
        for (int i = 0; i < inventory.size(); i++) {
            ItemStack stack = ItemStack.copyItemStack(inventory.slot(i));
            if (stack == null || stack.stackSize <= 0) continue;
            previous.put(i,stack);
            MaterialIdentity identity = MaterialIdentities.keyOf(stack);
            stock.put(identity,Math.addExact(stock.getOrDefault(identity,0L),(long) stack.stackSize));
        }
        club.heiqi.qz_architect.blueprint.projection.MaterialAllocation plan =
            club.heiqi.qz_architect.blueprint.projection.MaterialAllocation.plan(missing,stock);
        Map<MaterialIdentity, Long> transferred = new LinkedHashMap<MaterialIdentity, Long>();
        for (MaterialRequirement requirement : missing.keySet()) {
            for (Map.Entry<MaterialIdentity, Long> entry : plan.forRequirement(requirement).entrySet())
                transferred.put(entry.getKey(),Math.addExact(transferred.getOrDefault(entry.getKey(),0L),entry.getValue()));
        }
        Map<MaterialIdentity, Long> remaining = new LinkedHashMap<MaterialIdentity, Long>(transferred);
        for (Map.Entry<Integer, ItemStack> entry : previous.entrySet()) {
            ItemStack stack = entry.getValue();
            MaterialIdentity identity = MaterialIdentities.keyOf(stack);
            long amount = remaining.getOrDefault(identity,0L);
            if (amount == 0) continue;
            int take = (int) Math.min(amount,(long) stack.stackSize);
            ItemStack reduced = ItemStack.copyItemStack(stack); reduced.stackSize -= take;
            next.put(entry.getKey(),reduced.stackSize == 0 ? null : reduced);
            remaining.put(identity,amount - take);
        }
        StringBuilder shortages = new StringBuilder();
        for (Map.Entry<MaterialRequirement, Long> entry : plan.missing().entrySet()) {
            if (shortages.length() > 0) shortages.append("; ");
            shortages.append(entry.getValue()).append("x ").append(entry.getKey());
        }
        final List<Integer> attempted = new ArrayList<Integer>(next.size());
        InventoryVerdict verdict = shortages.length() == 0 ? InventoryVerdict.sufficient()
            : InventoryVerdict.shortage(shortages.toString());
        Escrow outcome = new Escrow(verdict, transferred, new Runnable() {
            @Override
            public void run() {
                rollback(inventory, previous, attempted);
            }
        });
        try {
            for (Map.Entry<Integer, ItemStack> entry : next.entrySet()) {
                // 回调可能先写后抛，必须先登记本次尝试，再进入外部写入口。
                attempted.add(entry.getKey());
                inventory.setSlot(entry.getKey().intValue(), entry.getValue());
            }
        } catch (RuntimeException | Error failure) {
            undoAfterFailure(outcome, failure);
            throw failure;
        }
        return outcome;
    }

    private static void undoAfterFailure(Escrow outcome, Throwable failure) {
        try {
            outcome.undo();
        } catch (RuntimeException | Error rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    /** 一个槽位恢复失败仍继续恢复其他槽位，最后把可感知失败完整上抛。 */
    private static void rollback(ConsumableInventory inventory, Map<Integer, ItemStack> previous,
        List<Integer> attempted) {
        Throwable failure = null;
        for (int index = attempted.size() - 1; index >= 0; index--) {
            Integer slot = attempted.get(index);
            try {
                inventory.setSlot(slot.intValue(), previous.get(slot));
            } catch (RuntimeException | Error rollbackFailure) {
                if (failure == null) {
                    failure = rollbackFailure;
                } else {
                    failure.addSuppressed(rollbackFailure);
                }
            }
        }
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure != null) {
            throw (Error) failure;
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
}
