package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.InventoryVerdict;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

public class PlacementInventoryLogicTest {

    private static final Item STONE = Item.getItemFromBlock(Blocks.stone);
    private static final Item CHEST = Item.getItemFromBlock(Blocks.chest);

    @Test
    public void verifyInventoryAggregatesIdenticalRequirements() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(STONE, 2, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        List<RequiredItemStack> threeStone = Arrays.asList(
            RequiredItemStack.of(STONE, 0, null),
            RequiredItemStack.of(STONE, 0, null),
            RequiredItemStack.of(STONE, 0, null));

        assertTrue(SurvivalModeAdapter.verifyInventory(inventory, threeStone).isSufficient());
    }

    @Test
    public void verifyInventoryReportsShortage() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(STONE, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        InventoryVerdict verdict = SurvivalModeAdapter.verifyInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(STONE, 0, null), RequiredItemStack.of(STONE, 0, null)));
        assertFalse(verdict.isSufficient());
        assertTrue(verdict.getDescription().contains("1"));
    }

    @Test
    public void nbtMismatchedStacksCountAsMissing() {
        NBTTagCompound chestNbt = new NBTTagCompound();
        chestNbt.setString("id", "Chest");
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(CHEST, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        assertFalse(SurvivalModeAdapter.verifyInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(CHEST, 0, chestNbt))).isSufficient());

        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, chestNbt.copy());
        assertTrue(SurvivalModeAdapter.verifyInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(CHEST, 0, chestNbt))).isSufficient());
    }

    @Test
    public void emptyContainerRequirementMatchesAndConsumesAPlainContainerStack() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(CHEST, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        List<RequiredItemStack> required = Arrays.asList(RequiredItemStack.of(CHEST, 0, null));
        assertTrue(SurvivalModeAdapter.verifyInventory(inventory, required).isSufficient());
        SurvivalModeAdapter.decrementInventory(inventory, required);
        assertNull(stacks[0]);
    }

    @Test
    public void decrementConsumesOnlyMatchingStacksAndNbt() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(STONE, 3, 0);
        stacks[1] = new ItemStack(STONE, 1, 1);
        NBTTagCompound chestNbt = new NBTTagCompound();
        chestNbt.setString("id", "Chest");
        stacks[2] = new ItemStack(CHEST, 2, 0);
        stacks[2].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, chestNbt.copy());
        stacks[3] = new ItemStack(CHEST, 5, 0);

        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);
        SurvivalModeAdapter.decrementInventory(inventory, Arrays.asList(
            RequiredItemStack.of(STONE, 0, null),
            RequiredItemStack.of(STONE, 0, null),
            RequiredItemStack.of(CHEST, 0, chestNbt)));

        assertEquals(1, stacks[0].stackSize);
        assertEquals(1, stacks[1].stackSize);
        assertEquals(1, stacks[2].stackSize);
        assertEquals(5, stacks[3].stackSize);
    }

    @Test
    public void decrementRejectsShortageBeforeTouchingAnySlot() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(STONE, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        assertThrows(IllegalStateException.class, () -> SurvivalModeAdapter.decrementInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(STONE, 0, null), RequiredItemStack.of(STONE, 0, null))));
        assertEquals(1, stacks[0].stackSize);
    }

    @Test
    public void decrementRestoresConsumedSlotsOnMidwayFailure() {
        final ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(STONE, 1, 0);
        stacks[1] = new ItemStack(STONE, 1, 0);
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
                if (index == 0 && setCalls++ == 0) {
                    throw new IllegalStateException("injected slot failure");
                }
                stacks[index] = stack;
            }
        };

        assertThrows(IllegalStateException.class, () -> SurvivalModeAdapter.decrementInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(STONE, 0, null), RequiredItemStack.of(STONE, 0, null))));

        assertEquals("failed decrement must restore the consumed slot", 1, stacks[0].stackSize);
        assertEquals(1, stacks[1].stackSize);
    }

    @Test
    public void aggregateMergesCountsPerIdentity() {
        List<RequiredItemStack> required = new ArrayList<RequiredItemStack>();
        for (int i = 0; i < 3; i++) {
            required.add(RequiredItemStack.of(STONE, 0, null));
        }
        required.add(RequiredItemStack.of(STONE, 1, null));

        assertEquals(2, SurvivalModeAdapter.aggregate(required).size());
    }
}
