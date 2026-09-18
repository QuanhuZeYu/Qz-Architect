package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.Escrow;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 生存模式「把差额材料托管进投影容器」的语义（{@link SurvivalModeAdapter} 的包私有物品栏接缝）。
 *
 * <p>被测逻辑只使用 Item 身份、损害值、堆大小与 NBT 匹配，不读原版注册表；纯 JUnit JVM 无法
 * 初始化原版注册表（FML {@code GameData} 的注册路径要求 LaunchClassLoader），因此这里用两个
 * 自建 Item 实例承担两种物品身份，而不是 {@code Blocks.stone}/{@code Blocks.chest}。</p>
 *
 * <p><b>为什么按差额而不是按整个需求搬运</b>：容器跨会话存在。建造失败退回待填充时材料留在容器里
 * （玩家不能从容器取物），再次填充只应补差额；按完整需求再搬一次会把同一份材料收两遍，
 * 而多收的那一份既退不出去也用不掉。</p>
 */
public class PlacementInventoryLogicTest {

    private static final Item PLAIN_ITEM = new Item().setUnlocalizedName("test:plain");
    private static final Item TAGGED_ITEM = new Item().setUnlocalizedName("test:tagged");

    /** 容器只补到需求为止：背包里多出来的部分必须留下。 */
    @Test
    public void escrowMovesOnlyTheMissingAmountIntoTheContainer() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 5, 0);
        MaterialBuffer buffer = new MaterialBuffer();
        MaterialKey stone = key(PLAIN_ITEM, 0, null);
        buffer.deposit(stone, 1L);

        Escrow outcome = SurvivalModeAdapter.escrow(
            SurvivalModeAdapter.wrap(stacks), requirements(PLAIN_ITEM, 0, null, 3), buffer);

        assertTrue(outcome.getVerdict().isSufficient());
        assertEquals("容器必须补到需求为止", 3L, buffer.amountOf(stone));
        assertEquals("只从背包搬走差额", 3, stacks[0].stackSize);
    }

    /** 容器已经够了的条目一件都不搬（否则会把玩家背包里同种物品吸干）。 */
    @Test
    public void escrowSkipsRequirementsTheContainerAlreadyCovers() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 2, 0);
        MaterialBuffer buffer = new MaterialBuffer();
        MaterialKey stone = key(PLAIN_ITEM, 0, null);
        buffer.deposit(stone, 4L);

        assertTrue(SurvivalModeAdapter.escrow(
            SurvivalModeAdapter.wrap(stacks), requirements(PLAIN_ITEM, 0, null, 3), buffer)
            .getVerdict().isSufficient());
        assertEquals("存量已够：一件都不搬", 2, stacks[0].stackSize);
        assertEquals(4L, buffer.amountOf(stone));
    }

    /**
     * <b>短缺时两侧都不动</b>：先扣后校验会留下"已经搬走的半份材料"——它既过不了需求、
     * 也回不到玩家手里（不变量 P5：玩家不能从容器取物）。
     */
    @Test
    public void escrowReportsShortageAndTouchesNeitherSide() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 2, 0);
        MaterialBuffer buffer = new MaterialBuffer();

        Escrow outcome = SurvivalModeAdapter.escrow(
            SurvivalModeAdapter.wrap(stacks), requirements(PLAIN_ITEM, 0, null, 3), buffer);

        assertFalse(outcome.getVerdict().isSufficient());
        assertTrue("短缺描述必须带缺多少", outcome.getVerdict().getDescription().contains("1"));
        assertEquals("短缺时一件都不能扣", 2, stacks[0].stackSize);
        assertTrue("短缺时容器必须保持原样", buffer.isEmpty());
    }

    /**
     * <b>两条需求指着同一堆时，只能有一条拿到货</b>，容器也必须按实际扣到的量记账。
     *
     * <p>预检是<b>逐条</b>数可用量的：背包里只有 1 个带 NBT 的箱子时，"无 NBT 需求"（匹配任何同物品堆）
     * 与"带 NBT 需求"（只匹配那一个堆）都会看到"可用 1 个"而各自通过。施加阶段先满足第一条，
     * 第二条就拿不到——若仍按整份入账，容器会凭空多记一份材料（独立审查探针实测：实搬 1 件、记账 2 件）。</p>
     */
    @Test
    public void sharedStackCannotSatisfyTwoRequirementsAtOnce() {
        NBTTagCompound requiredNbt = new NBTTagCompound();
        requiredNbt.setString("id", "Chest");
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(TAGGED_ITEM, 1, 0);
        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, requiredNbt.copy());
        MaterialBuffer buffer = new MaterialBuffer();
        MaterialRequirements required = new MaterialRequirements();
        required.add(RequiredItemStack.of(TAGGED_ITEM, 0, null));
        required.add(RequiredItemStack.of(TAGGED_ITEM, 0, requiredNbt));

        Escrow outcome = SurvivalModeAdapter.escrow(
            SurvivalModeAdapter.wrap(stacks), required, buffer);

        assertFalse("同一堆不可能满足两条需求：必须如实短缺", outcome.getVerdict().isSufficient());
        assertTrue("整份拒绝，容器不得留下任何记账", buffer.isEmpty());
        assertEquals("背包必须原样（一件都不能少）", 1, stacks[0].stackSize);
    }

    /**
     * <b>撤销把两侧一起还原</b>：托管的最后一步（容器状态落盘）在调用方那一侧，它失败时材料
     * 必须能原样退回——只撤容器会让玩家凭空拿到材料，只还原背包会让容器里留着一份无人认领的账。
     */
    @Test
    public void escrowUndoRestoresBothSides() {
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 5, 0);
        MaterialKey stone = key(PLAIN_ITEM, 0, null);
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(stone, 1L);

        Escrow outcome = SurvivalModeAdapter.escrow(
            SurvivalModeAdapter.wrap(stacks), requirements(PLAIN_ITEM, 0, null, 3), buffer);
        assertEquals("前置：差额已搬", 3L, buffer.amountOf(stone));
        assertEquals("前置：背包已扣", 3, stacks[0].stackSize);

        outcome.undo();

        assertEquals("撤销后容器必须回到调用前", 1L, buffer.amountOf(stone));
        assertEquals("撤销后背包必须回到调用前", 5, stacks[0].stackSize);
    }

    /** 带 NBT 的需求只认带对应 {@code BlockEntityTag} 的堆。 */
    @Test
    public void nbtCarryingRequirementOnlyMatchesTaggedStacks() {
        NBTTagCompound requiredNbt = new NBTTagCompound();
        requiredNbt.setString("id", "Chest");
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(TAGGED_ITEM, 1, 0);
        MaterialBuffer buffer = new MaterialBuffer();

        assertFalse(SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),
            requirements(TAGGED_ITEM, 0, requiredNbt, 1), buffer).getVerdict().isSufficient());
        assertTrue(buffer.isEmpty());

        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, requiredNbt.copy());
        assertTrue(SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),
            requirements(TAGGED_ITEM, 0, requiredNbt, 1), buffer).getVerdict().isSufficient());
        assertEquals(1L, buffer.amountOf(key(TAGGED_ITEM, 0, requiredNbt)));
    }

    /**
     * 不带 NBT 的需求匹配任何同物品同损害值的堆，<b>记账身份按需求一侧记</b>。
     *
     * <p>若按堆的自然身份（带 NBT）记账，收口时会拿"不带 NBT 的需求身份"去扣容器里的
     * "带 NBT 的堆身份"，扣不动——建到一半失败。</p>
     */
    @Test
    public void plainRequirementEscrowsTaggedStackUnderThePlainIdentity() {
        NBTTagCompound stackNbt = new NBTTagCompound();
        stackNbt.setString("id", "Chest");
        ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(TAGGED_ITEM, 1, 0);
        stacks[0].setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, stackNbt.copy());
        MaterialBuffer buffer = new MaterialBuffer();

        assertTrue(SurvivalModeAdapter.escrow(SurvivalModeAdapter.wrap(stacks),
            requirements(TAGGED_ITEM, 0, null, 1), buffer).getVerdict().isSufficient());
        assertEquals("身份必须取需求那一侧（无 NBT）",
            1L, buffer.amountOf(key(TAGGED_ITEM, 0, null)));
        assertEquals(0L, buffer.amountOf(key(TAGGED_ITEM, 0, stackNbt)));
    }

    /**
     * 施加阶段中途失败时，<b>已扣槽位与已记条目都要还原</b>：物品栏与容器必须一起原子移动。
     *
     * <p>做法：两条需求（两种物品），第一条成功搬完，第二条扣减时槽位写入抛异常。
     * 校验通过后失败的路径在生产里极罕见（槽位写入极少抛），但它是"半份材料"唯一可能的来源。</p>
     */
    @Test
    public void escrowRestoresInventoryAndContainerOnMidwayFailure() {
        final ItemStack[] stacks = new ItemStack[36];
        stacks[0] = new ItemStack(PLAIN_ITEM, 1, 0);
        stacks[1] = new ItemStack(TAGGED_ITEM, 1, 0);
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
                if (setCalls++ == 1) {
                    throw new IllegalStateException("injected slot failure");
                }
                stacks[index] = stack;
            }
        };
        MaterialRequirements required = new MaterialRequirements();
        required.add(RequiredItemStack.of(PLAIN_ITEM, 0, null));
        required.add(RequiredItemStack.of(TAGGED_ITEM, 0, null));
        MaterialBuffer buffer = new MaterialBuffer();

        assertThrows(IllegalStateException.class,
            () -> SurvivalModeAdapter.escrow(inventory, required, buffer));

        assertEquals("第一条需求已扣的槽位必须还原", 1, stacks[0].stackSize);
        assertEquals("第二条需求失败时槽位保持原样", 1, stacks[1].stackSize);
        assertTrue("已记入容器的条目必须撤回", buffer.isEmpty());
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

    private static MaterialKey key(Item item, int damage, NBTTagCompound nbt) {
        return MaterialIdentities.keyOf(RequiredItemStack.of(item, damage, nbt));
    }

    private static MaterialRequirements requirements(Item item, int damage, NBTTagCompound nbt, int count) {
        MaterialRequirements required = new MaterialRequirements();
        for (int index = 0; index < count; index++) {
            required.add(RequiredItemStack.of(item, damage, nbt));
        }
        return required;
    }
}
