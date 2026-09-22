package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.Escrow;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/** 真实槽位扣量与来源撤回回归；沿用已有物品栏抽象，不为供料新增生产测试接缝。 */
public class PlacementInventoryLogicTest {

    private static final Item PLAIN_ITEM = new Item().setUnlocalizedName("test:plain");
    private static final Item TAGGED_ITEM = new Item().setUnlocalizedName("test:tagged");

    @Test
    public void escrowTakesOnlyTheSuppliedGapAndDoesNotWriteTheDestination() {
        ItemStack[] stacks = { new ItemStack(PLAIN_ITEM, 5, 0) };
        Projection projection = projection();
        MaterialIdentity stone = key(PLAIN_ITEM, 0, null);
        projection.getBuffer().deposit(stone, 1L);
        Escrow outcome = SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(one(stone, 2L)));
        assertTrue(outcome.getVerdict().isSufficient());
        assertEquals(one(stone, 2L), outcome.getTransferred());
        assertEquals(3, stacks[0].stackSize);
        assertEquals(1L, projection.getBuffer().amountOf(stone));
        assertTrue(projection.getSuppliedTotals().isEmpty());
        projection.creditSupply(outcome.getTransferred()).commit();
        assertEquals(3L, projection.getBuffer().amountOf(stone));
        assertEquals(one(stone, 2L), projection.getSuppliedTotals());
    }

    @Test
    public void anEmptyGapDoesNotTakeMaterials() {
        ItemStack[] stacks = { new ItemStack(PLAIN_ITEM, 2, 0) };
        Escrow outcome = SurvivalModeAdapter.escrow(
            SurvivalModeAdapter.wrap(stacks),club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(Collections.<MaterialIdentity, Long>emptyMap()));
        assertTrue(outcome.getVerdict().isSufficient());
        assertTrue(outcome.getTransferred().isEmpty());
        outcome.undo();
        assertEquals(2, stacks[0].stackSize);
    }

    /** 短缺也是真实转移，不能被调用方当成无副作用拒绝；long 缺口不得夹到 int。 */
    @Test
    public void shortageTransfersTheAvailablePartAndCanUndoIt() {
        ItemStack[] stacks = { new ItemStack(PLAIN_ITEM, 2, 0) };
        MaterialIdentity stone = key(PLAIN_ITEM, 0, null);
        Escrow outcome = SurvivalModeAdapter.escrow(
            SurvivalModeAdapter.wrap(stacks),club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(one(stone, Long.MAX_VALUE)));
        assertFalse(outcome.getVerdict().isSufficient());
        assertEquals(one(stone, 2L), outcome.getTransferred());
        assertNull(stacks[0]);
        outcome.undo();
        assertEquals(2, stacks[0].stackSize);
        stacks[0].stackSize = 1;
        outcome.undo();
        assertEquals("旧回执不得重复恢复槽位快照", 1, stacks[0].stackSize);
    }

    /** 重叠需求只分配真实可得量，不能逐条预检后把同一物理堆记两份。 */
    @Test
    public void sharedStackCannotSatisfyTwoRequirementsAtOnce() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");
        ItemStack[] stacks = { new ItemStack(TAGGED_ITEM, 1, 0) };
        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, nbt.copy());
        MaterialIdentity plain = key(TAGGED_ITEM, 0, null);
        Map<MaterialIdentity, Long> missing = one(plain, 1L);
        missing.put(key(TAGGED_ITEM, 0, nbt), Long.valueOf(1L));
        Escrow outcome = SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(missing));
        assertFalse(outcome.getVerdict().isSufficient());
        assertEquals(one(key(TAGGED_ITEM, 0, nbt), 1L), outcome.getTransferred());
        assertNull(stacks[0]);
        outcome.undo();
        assertEquals(1, stacks[0].stackSize);
        assertEquals(nbt, stacks[0].getTagCompound().getCompoundTag(RequiredItemStack.BLOCK_ENTITY_TAG));
    }

    @Test
    public void failedDestinationSaveRollsBackBothLedgersThenTheSource() {
        ItemStack[] stacks = { new ItemStack(PLAIN_ITEM, 5, 0) };
        MaterialIdentity stone = key(PLAIN_ITEM, 0, null);
        Projection projection = projection();
        projection.creditSupply(one(stone, 1L)).commit();
        Escrow outcome = SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(one(stone, 2L)));
        Projection.SupplyCredit credit = projection.creditSupply(outcome.getTransferred());
        assertEquals(one(stone, 3L), projection.getSuppliedTotals());
        assertEquals(3L, projection.getBuffer().amountOf(stone));
        credit.rollback();
        outcome.undo();
        assertEquals(one(stone, 1L), projection.getSuppliedTotals());
        assertEquals(1L, projection.getBuffer().amountOf(stone));
        assertEquals(5, stacks[0].stackSize);
    }

    @Test
    public void nbtCarryingRequirementOnlyMatchesTaggedStacks() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");
        ItemStack[] stacks = { new ItemStack(TAGGED_ITEM, 1, 0) };
        Map<MaterialIdentity, Long> missing = one(key(TAGGED_ITEM, 0, nbt), 1L);
        Escrow absent = SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(missing));
        assertFalse(absent.getVerdict().isSufficient());
        assertTrue(absent.getTransferred().isEmpty());
        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, nbt.copy());
        Escrow matched = SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(missing));
        assertTrue(matched.getVerdict().isSufficient());
        assertEquals(missing, matched.getTransferred());
        assertNull(stacks[0]);
    }

    @Test
    public void plainRequirementEscrowsTaggedStackUnderItsExactIdentity() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "Chest");
        ItemStack[] stacks = { new ItemStack(TAGGED_ITEM, 1, 0) };
        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, nbt.copy());
        Map<MaterialIdentity, Long> missing = one(key(TAGGED_ITEM, 0, null), 1L);
        Escrow outcome = SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(missing));
        assertEquals(one(key(TAGGED_ITEM, 0, nbt), 1L), outcome.getTransferred());
        assertNull(stacks[0]);
    }

    /** 第二个槽位先写后抛时，第一个与第二个槽位均由来源自行恢复。 */
    @Test
    public void callbackFailureRestoresEveryAttemptedSourceSlot() {
        final ItemStack[] stacks = { new ItemStack(PLAIN_ITEM, 1, 0), new ItemStack(TAGGED_ITEM, 1, 0) };
        SurvivalModeAdapter.ConsumableInventory inventory = new SurvivalModeAdapter.ConsumableInventory() {
            private int setCalls;
            @Override
            public int size() {
                return stacks.length;
            }
            @Override
            public ItemStack slot(int index) {
                return stacks[index];
            }
            @Override
            public void setSlot(int index, ItemStack stack) {
                stacks[index] = stack;
                if (setCalls++ == 1) {
                    throw new IllegalStateException("injected slot failure after write");
                }
            }
        };
        Map<MaterialIdentity, Long> missing = one(key(PLAIN_ITEM, 0, null), 1L);
        missing.put(key(TAGGED_ITEM, 0, null), Long.valueOf(1L));
        assertThrows(IllegalStateException.class, () -> SurvivalModeAdapter.escrow(inventory,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(missing)));
        assertEquals(1, stacks[0].stackSize);
        assertEquals(1, stacks[1].stackSize);
    }

    /** 创造转入同样由 Projection 记 S，超过 int 的额度完整传递。 */
    @Test
    public void creativeTransferUsesTheSameSupplyCredit() {
        MaterialIdentity stone = key(PLAIN_ITEM, 0, null);
        long count = (long) Integer.MAX_VALUE + 1L;
        Escrow outcome = CreativeModeAdapter.INSTANCE.escrowMaterials(null,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(one(stone, count)));
        assertEquals(count, outcome.getTransferredTotal());
        Map<MaterialIdentity, Long> excessive = one(stone, Long.MAX_VALUE);
        excessive.put(key(TAGGED_ITEM, 0, null), Long.valueOf(1L));
        assertThrows(ArithmeticException.class, () -> CreativeModeAdapter.INSTANCE.escrowMaterials(null,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(excessive)));
        Projection projection = projection();
        projection.creditSupply(outcome.getTransferred()).commit();
        assertEquals(one(stone, count), projection.getSuppliedTotals());
        assertEquals(count, projection.getBuffer().amountOf(stone));
        assertFalse(projection.isBuildAccepted());
    }

    /** 需求聚合仍只与物品身份数同阶，保留原内存回归。 */
    @Test
    public void requirementsStayBoundedByItemIdentitiesNotByPlacedSlots() {
        MaterialRequirements required = new MaterialRequirements();
        for (int index = 0; index < 10_000; index++) {
            required.add(RequiredItemStack.of(index % 2 == 0 ? PLAIN_ITEM : TAGGED_ITEM, 0, null));
        }
        required.add(RequiredItemStack.of(PLAIN_ITEM, 1, null));
        assertEquals(3, required.size());
        assertEquals(10_001L, required.getTotalCount());
        assertEquals(5_000, required.entries().get(0).getCount());
    }

    @Test
    public void compoundInsertionOrderAndNestedListsHaveOneExactIdentity() {
        NBTTagCompound left = new NBTTagCompound(), right = new NBTTagCompound();
        // Aa/BB是已知Java字符串哈希碰撞，能暴露直接按HashMap遍历编码的问题。
        left.setString("Aa","first"); left.setString("BB","second");
        right.setString("BB","second"); right.setString("Aa","first");
        net.minecraft.nbt.NBTTagList first = new net.minecraft.nbt.NBTTagList(); first.appendTag(left);
        net.minecraft.nbt.NBTTagList second = new net.minecraft.nbt.NBTTagList(); second.appendTag(right);
        NBTTagCompound one = new NBTTagCompound(), two = new NBTTagCompound();
        one.setTag("list",first); two.setTag("list",second);
        MaterialIdentity a = MaterialIdentities.identity("test:canonical",0,one);
        MaterialIdentity b = MaterialIdentities.identity("test:canonical",0,two);
        assertEquals(a,b); assertEquals(0,a.compareTo(b));
        right.setString("Aa","changed");
        assertFalse(a.equals(MaterialIdentities.identity("test:canonical",0,two)));
    }

    private static Projection projection() {
        return new Projection(1L, "owner", "Owner", 0, 0, 0, 0, OrthogonalTransform.identity(),
            LayerOrder.DEFAULT, PlacementMode.STRICT, false, new byte[] { 1 }, 0L);
    }

    private static MaterialIdentity key(Item item, int damage, NBTTagCompound nbt) {
        return MaterialIdentities.requirementOf(RequiredItemStack.of(item, damage, nbt)).sample();
    }

    private static Map<MaterialIdentity, Long> one(MaterialIdentity key, long count) {
        Map<MaterialIdentity, Long> missing = new LinkedHashMap<MaterialIdentity, Long>();
        missing.put(key, Long.valueOf(count));
        return missing;
    }
}
