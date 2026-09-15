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
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 生存模式物品栏预检/扣减语义（{@link SurvivalModeAdapter} 的包私有物品栏接缝）。
 *
 * <p>被测逻辑只使用 Item 身份、损害值、堆大小与 NBT 匹配，不读原版注册表；纯 JUnit JVM 无法
 * 初始化原版注册表（FML {@code GameData} 的注册路径要求 LaunchClassLoader），因此这里用两个
 * 自建 Item 实例承担两种物品身份，而不是 {@code Blocks.stone}/{@code Blocks.chest}。
 */
public class PlacementInventoryLogicTest {

    private static final Item PLAIN_ITEM = new Item().setUnlocalizedName("test:plain");
    private static final Item TAGGED_ITEM = new Item().setUnlocalizedName("test:tagged");

    @Test
    public void verifyInventoryAggregatesIdenticalRequirements() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 2, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        List<RequiredItemStack> threeStone = Arrays.asList(
            RequiredItemStack.of(PLAIN_ITEM, 0, null),
            RequiredItemStack.of(PLAIN_ITEM, 0, null),
            RequiredItemStack.of(PLAIN_ITEM, 0, null));

        // 3 条相同需求必须先合并成“共需 3 个”再与库存总量比较：逐条独立比较（各需 1 个、库存 2 个）
        // 会误判为充足，因此这里断言的是“总量不足”这一可区分行为。
        assertFalse(SurvivalModeAdapter.verifyInventory(inventory, threeStone).isSufficient());
    }

    @Test
    public void verifyInventoryReportsShortage() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        InventoryVerdict verdict = SurvivalModeAdapter.verifyInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(PLAIN_ITEM, 0, null), RequiredItemStack.of(PLAIN_ITEM, 0, null)));
        assertFalse(verdict.isSufficient());
        assertTrue(verdict.getDescription().contains("1"));
    }

    @Test
    public void nbtMismatchedStacksCountAsMissing() {
        NBTTagCompound requiredNbt = new NBTTagCompound();
        requiredNbt.setString("id", "Chest");
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(TAGGED_ITEM, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        assertFalse(SurvivalModeAdapter.verifyInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(TAGGED_ITEM, 0, requiredNbt))).isSufficient());

        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, requiredNbt.copy());
        assertTrue(SurvivalModeAdapter.verifyInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(TAGGED_ITEM, 0, requiredNbt))).isSufficient());
    }

    @Test
    public void emptyContainerRequirementMatchesAndConsumesAPlainContainerStack() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(TAGGED_ITEM, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        List<RequiredItemStack> required = Arrays.asList(RequiredItemStack.of(TAGGED_ITEM, 0, null));
        assertTrue(SurvivalModeAdapter.verifyInventory(inventory, required).isSufficient());
        SurvivalModeAdapter.decrementInventory(inventory, required);
        assertNull(stacks[0]);
    }

    @Test
    public void decrementConsumesOnlyMatchingStacksAndNbt() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 3, 0);
        stacks[1] = new ItemStack(PLAIN_ITEM, 1, 1);
        NBTTagCompound requiredNbt = new NBTTagCompound();
        requiredNbt.setString("id", "Chest");
        stacks[2] = new ItemStack(TAGGED_ITEM, 2, 0);
        stacks[2].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, requiredNbt.copy());
        stacks[3] = new ItemStack(TAGGED_ITEM, 5, 0);

        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);
        SurvivalModeAdapter.decrementInventory(inventory, Arrays.asList(
            RequiredItemStack.of(PLAIN_ITEM, 0, null),
            RequiredItemStack.of(PLAIN_ITEM, 0, null),
            RequiredItemStack.of(TAGGED_ITEM, 0, requiredNbt)));

        assertEquals(1, stacks[0].stackSize);
        assertEquals(1, stacks[1].stackSize);
        assertEquals(1, stacks[2].stackSize);
        assertEquals(5, stacks[3].stackSize);
    }

    @Test
    public void decrementRejectsShortageBeforeTouchingAnySlot() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        assertThrows(IllegalStateException.class, () -> SurvivalModeAdapter.decrementInventory(
            inventory,
            Arrays.asList(RequiredItemStack.of(PLAIN_ITEM, 0, null), RequiredItemStack.of(PLAIN_ITEM, 0, null))));
        assertEquals(1, stacks[0].stackSize);
    }

    @Test
    public void decrementRestoresConsumedSlotsOnMidwayFailure() {
        final ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 1, 0);
        stacks[1] = new ItemStack(PLAIN_ITEM, 1, 0);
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
            Arrays.asList(RequiredItemStack.of(PLAIN_ITEM, 0, null), RequiredItemStack.of(PLAIN_ITEM, 0, null))));

        assertEquals("failed decrement must restore the consumed slot", 1, stacks[0].stackSize);
        assertEquals(1, stacks[1].stackSize);
    }

    @Test
    public void aggregateMergesCountsPerIdentity() {
        List<RequiredItemStack> required = new ArrayList<RequiredItemStack>();
        for (int i = 0; i < 3; i++) {
            required.add(RequiredItemStack.of(PLAIN_ITEM, 0, null));
        }
        required.add(RequiredItemStack.of(PLAIN_ITEM, 1, null));

        assertEquals(2, SurvivalModeAdapter.aggregate(required).size());
    }
}
