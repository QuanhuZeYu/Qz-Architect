package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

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
 * 自建 Item 实例承担两种物品身份，而不是 {@code Blocks.stone}/{@code Blocks.chest}。</p>
 *
 * <p>需求以 {@link MaterialRequirements} 表达：<b>聚合发生在集合内部</b>，消费方拿到的就是
 * "每身份一条 + 数量"。这正是"与体积同阶的逐格对象"被拆掉的地方——巨构下每格一个新对象，
 * 而三处消费方本来就只用聚合结果。</p>
 */
public class PlacementInventoryLogicTest {

    private static final Item PLAIN_ITEM = new Item().setUnlocalizedName("test:plain");
    private static final Item TAGGED_ITEM = new Item().setUnlocalizedName("test:tagged");

    @Test
    public void verifyInventoryAggregatesIdenticalRequirements() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 2, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        MaterialRequirements threeStone = requirements(PLAIN_ITEM, 0, null, 3);

        // 3 条相同需求必须先合并成“共需 3 个”再与库存总量比较：逐条独立比较（各需 1 个、库存 2 个）
        // 会误判为充足，因此这里断言的是“总量不足”这一可区分行为。
        assertFalse(SurvivalModeAdapter.verifyInventory(inventory, threeStone).isSufficient());
        assertEquals("三条相同需求必须合并成一条", 1, threeStone.size());
        assertEquals(3, threeStone.entries().get(0).getCount());
    }

    @Test
    public void verifyInventoryReportsShortage() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        InventoryVerdict verdict = SurvivalModeAdapter.verifyInventory(
            inventory, requirements(PLAIN_ITEM, 0, null, 2));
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
            inventory, requirements(TAGGED_ITEM, 0, requiredNbt, 1)).isSufficient());

        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, requiredNbt.copy());
        assertTrue(SurvivalModeAdapter.verifyInventory(
            inventory, requirements(TAGGED_ITEM, 0, requiredNbt, 1)).isSufficient());
    }

    @Test
    public void emptyContainerRequirementMatchesAndConsumesAPlainContainerStack() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(TAGGED_ITEM, 1, 0);
        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);

        MaterialRequirements required = requirements(TAGGED_ITEM, 0, null, 1);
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

        MaterialRequirements required = new MaterialRequirements();
        required.add(RequiredItemStack.of(PLAIN_ITEM, 0, null));
        required.add(RequiredItemStack.of(PLAIN_ITEM, 0, null));
        required.add(RequiredItemStack.of(TAGGED_ITEM, 0, requiredNbt));

        SurvivalModeAdapter.ConsumableInventory inventory = SurvivalModeAdapter.wrap(stacks);
        SurvivalModeAdapter.decrementInventory(inventory, required);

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
            inventory, requirements(PLAIN_ITEM, 0, null, 2)));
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
            inventory, requirements(PLAIN_ITEM, 0, null, 2)));

        assertEquals("failed decrement must restore the consumed slot", 1, stacks[0].stackSize);
        assertEquals(1, stacks[1].stackSize);
    }

    /**
     * 回归防线：需求集合的内部条目数只与<b>物品身份数</b>同阶，与"记入格数"无关。
     *
     * <p>这条挡住的正是本次拆掉的那类内存——"每格一个对象再聚合"。若哪天有人把聚合挪回消费处，
     * 这个用例会以"条目数随格数增长"失败。</p>
     */
    @Test
    public void requirementsStayBoundedByItemIdentitiesNotByPlacedSlots() {
        MaterialRequirements required = new MaterialRequirements();
        for (int index = 0; index < 10_000; index++) {
            required.add(RequiredItemStack.of(index % 2 == 0 ? PLAIN_ITEM : TAGGED_ITEM, 0, null));
        }
        required.add(RequiredItemStack.of(PLAIN_ITEM, 1, null));

        assertEquals("一万格只应留下 3 条身份条目", 3, required.size());
        assertEquals("格数照常累计", 10_001L, required.getTotalCount());
        MaterialRequirements.Entry first = required.entries().get(0);
        assertEquals("首条按首次出现顺序，数量正确", 5_000, first.getCount());
    }

    private static MaterialRequirements requirements(Item item, int damage, NBTTagCompound nbt, int count) {
        MaterialRequirements required = new MaterialRequirements();
        for (int index = 0; index < count; index++) {
            required.add(RequiredItemStack.of(item, damage, nbt));
        }
        return required;
    }
}
