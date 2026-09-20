package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import net.minecraft.item.Item;

/**
 * 移除投影的返还对账（{@link RemovalJob#reconcileRefund}）。
 *
 * <p><b>为什么单独立一条</b>：容器只在建造成功收口时被扣减；中止（取消 / 再编辑）与失败回滚路径上，
 * "已经建成的那批方块"的材料账<b>还挂在容器里</b>，而清扫又按格把它们的成本累加了一遍。
 * 两份都发就是同一批材料发两遍——独立审查实测（建造中止后移除投影）会凭空造出与已建方块等量的材料。
 * 本类把"返还总量 = max(容器存量, 清扫成本) ≤ 玩家实付量"钉住。</p>
 *
 * <p><b>交付幂等不在这里</b>：F3 的"已发部分不重发、未发部分留在容器"由交付路径自己承重
 *（{@code PlacementPlatformWiringTest} 用真实接线驱动两轮 REMOVE）。本类只钉 {@code reconcileRefund}
 * 的守恒口径——它必须是<b>只读</b>的，并账由交付阶段做。</p>
 */
public class RemovalRefundTest {

    private static final Item ITEM = new Item().setUnlocalizedName("test:refund");

    /** 中止态：容器里还记着整份材料 ⇒ 清扫成本先从容器冲抵，不再另发。 */
    @Test
    public void sweptCostIsOffsetAgainstABufferThatStillHoldsTheMaterials() {
        MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(ITEM, 0, null));
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(key, 64L);

        MaterialRequirements extra = RemovalJob.reconcileRefund(requirements(20), buffer);

        assertTrue("容器已覆盖全部清扫成本：不该再额外发放", extra.isEmpty());
        assertEquals("容器余额必须原样留着（它由交付阶段全额发放，不能在这里被扣掉）",
            64L, buffer.amountOf(key));
    }

    /** 完成态：容器已被收口扣空 ⇒ 清扫掉的方块成本全额另发。 */
    @Test
    public void sweptCostIsPaidOutWhenTheBufferIsEmpty() {
        MaterialBuffer buffer = new MaterialBuffer();

        MaterialRequirements extra = RemovalJob.reconcileRefund(requirements(20), buffer);

        assertEquals("容器空时清扫成本全额另发", 20L, extra.getTotalCount());
        assertTrue("容器本来就没有东西", buffer.isEmpty());
    }

    /** 部分覆盖：只发差额。 */
    @Test
    public void onlyTheUncoveredDifferenceIsPaidOut() {
        MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(ITEM, 0, null));
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(key, 5L);

        MaterialRequirements extra = RemovalJob.reconcileRefund(requirements(20), buffer);

        assertEquals("只补容器覆盖不到的 15 个", 15L, extra.getTotalCount());
        assertEquals("容器余额原样留着（交付阶段全额发放）", 5L, buffer.amountOf(key));
    }

    /** 守恒：额外发放 + 容器余额 == max(容器原量, 清扫成本)。 */
    @Test
    public void refundNeverExceedsWhatThePlayerPaid() {
        MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(ITEM, 0, null));
        for (long held : new long[] { 0L, 7L, 20L, 50L }) {
            MaterialBuffer buffer = new MaterialBuffer();
            if (held > 0L) {
                buffer.deposit(key, held);
            }

            MaterialRequirements extra = RemovalJob.reconcileRefund(requirements(20), buffer);

            assertEquals("返还总量必须等于两者中较大的那个（持有 " + held + "）",
                Math.max(held, 20L), extra.getTotalCount() + buffer.amountOf(key));
        }
    }

    /** 用身份散列次数证明对账工作量与数量无关，避免依赖机器速度的耗时断言。 */
    @Test
    public void aLargeRefundKeepsTheSameIdentityWorkAsASmallRefund() {
        CountingItem item = new CountingItem();
        item.setUnlocalizedName("test:large_refund");
        RequiredItemStack requirement = RequiredItemStack.of(item, 0, null);
        MaterialKey key = MaterialIdentities.keyOf(requirement);
        MaterialBuffer buffer = new MaterialBuffer();
        long held = 3L;
        buffer.deposit(key, held);
        int referenceHashes = 0;
        for (int count : new int[] { 8, Integer.MAX_VALUE }) {
            item.hashLimit = Integer.MAX_VALUE;
            MaterialRequirements swept = new MaterialRequirements();
            swept.add(requirement, count);
            item.hashes = 0;
            if (referenceHashes > 0) {
                item.hashLimit = referenceHashes;
            }

            MaterialRequirements extra = RemovalJob.reconcileRefund(swept, buffer);

            assertEquals((long) count - held, extra.getTotalCount());
            assertEquals((long) count - held, extra.entries().get(0).getCount());
            assertEquals(held, buffer.amountOf(key));
            assertEquals((long) count, swept.getTotalCount());
            if (referenceHashes == 0) {
                referenceHashes = item.hashes;
                assertTrue("探针必须观察到真实身份聚合", referenceHashes > 0);
            } else {
                assertEquals("巨量差额只合并一次身份", referenceHashes, item.hashes);
            }
        }
    }

    /** 计数不能回绕成负值，也不能只更新总账或条目中的一份。 */
    @Test
    public void aggregateOverflowLeavesTheExistingBalanceIntact() {
        RequiredItemStack requirement = RequiredItemStack.of(ITEM, 0, null);
        MaterialRequirements swept = new MaterialRequirements();
        swept.add(requirement, Integer.MAX_VALUE);
        try {
            swept.add(requirement);
            org.junit.Assert.fail("超出既有 int 计数范围必须明确失败");
        } catch (ArithmeticException expected) {
            assertEquals((long) Integer.MAX_VALUE, swept.getTotalCount());
            assertEquals(Integer.MAX_VALUE, swept.entries().get(0).getCount());
        }
    }

    private static final class CountingItem extends Item {

        private int hashes;
        private int hashLimit = Integer.MAX_VALUE;

        @Override
        public int hashCode() {
            hashes++;
            if (hashes > hashLimit) {
                throw new AssertionError("对账又开始按材料数量重复合并身份");
            }
            return System.identityHashCode(this);
        }
    }

    private static MaterialRequirements requirements(int count) {
        MaterialRequirements required = new MaterialRequirements();
        for (int index = 0; index < count; index++) {
            required.add(RequiredItemStack.of(ITEM, 0, null));
        }
        return required;
    }
}
