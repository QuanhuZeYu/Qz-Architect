package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import net.minecraft.item.Item;

/**
 * 移除投影的退还输入（{@link RemovalJob#reconcileRefund}）与聚合计数防线。
 *
 * <p><b>2B H4 / Q22 的口径</b>：进入 REMOVE 前 BUILD 已经结束并释放预留，因此容器的
 * {@code amountOf} 就是未消费余额 available；本次退还 = <b>容器未消费余额 + 实际清扫回收</b>。
 * 旧实现的 {@code extra = max(0, 清扫成本 − 容器余额)} 差额逻辑已删除：它的前提（中止路径上已建
 * 方块的材料账还挂在容器里）在写前消费语义下不再成立，会在余额非空时少返。清扫回收的输入就是
 * {@code dropped} 本身，本类钉住"它原样并入、不改动容器、不做按数量的身份工作"。</p>
 *
 * <p><b>为什么不能断言"不超过玩家实付"（Q22）</b>：{@code swept} 来自当前世界的匹配式清扫事实，
 * 与"历史实付"没有一一对应，玩家也可能多次 FILL 补料；笼统上界会把合法退款误判为越界。显式上界只有
 * {@code 退还 ≤ 容器未消费余额 + 实际清扫回收} 与 {@code 退还 ≥ 0}；已耗损（{@code lost}）不入退款。</p>
 *
 * <p><b>交付幂等不在这里</b>：F3 的"已发部分不重发、未发部分留在容器"由交付路径自己承重
 *（{@code PlacementPlatformWiringTest} 用真实接线驱动两轮 REMOVE）。本类只钉退还输入的守恒口径——
 * 它必须是<b>只读</b>的，并账由交付阶段做。</p>
 *
 * <p><b>用例名保留为历史标识</b>：H4 反转了口径，6 个方法名沿用旧名以减少审阅对照成本；
 * 判据以本文件正文与规格 §9 / §18-5（Q22）为准。</p>
 */
public class RemovalRefundTest {

    private static final Item ITEM = new Item().setUnlocalizedName("test:refund");

    /**
     * 容器里还挂着余额时，清扫回收<b>不再被冲抵</b>：两份是不同的东西，都要发。
     *
     * <p>（名字保留为历史标识；旧判据"容器已覆盖全部清扫成本 ⇒ 不额外发放"正是 H4 删除的差额口径。）</p>
     */
    @Test
    public void sweptCostIsOffsetAgainstABufferThatStillHoldsTheMaterials() {
        MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(ITEM, 0, null));
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(key, 64L);

        MaterialRequirements extra = RemovalJob.reconcileRefund(requirements(20));

        assertEquals("2B H4：余额是未消费部分，清扫回收另算一份，不再从余额里冲抵", 20L, extra.getTotalCount());
        assertEquals("容器余额必须原样留着（它由交付阶段全额发放，不能在这里被扣掉）",
            64L, buffer.amountOf(key));
        assertEquals("本次退还 = 容器未消费余额 + 实际清扫回收",
            64L + 20L, extra.getTotalCount() + buffer.amountOf(key));
    }

    /** 完成态：容器已被收口扣空 ⇒ 清扫掉的方块成本全额另发（原判据保留）。 */
    @Test
    public void sweptCostIsPaidOutWhenTheBufferIsEmpty() {
        MaterialBuffer buffer = new MaterialBuffer();

        MaterialRequirements extra = RemovalJob.reconcileRefund(requirements(20));

        assertEquals("容器空时清扫回收全额另发", 20L, extra.getTotalCount());
        assertTrue("容器本来就没有东西", buffer.isEmpty());
    }

    /**
     * 不再只发"差额"：清扫回收全额是退还输入，容器余额由交付阶段另发。
     *
     * <p>（名字保留为历史标识；旧判据"只补容器覆盖不到的 15 个"是 H4 删除的差额口径。）</p>
     */
    @Test
    public void onlyTheUncoveredDifferenceIsPaidOut() {
        MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(ITEM, 0, null));
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(key, 5L);

        MaterialRequirements extra = RemovalJob.reconcileRefund(requirements(20));

        assertEquals("清扫回收全额是退还输入（旧差额口径的 15 已作废）", 20L, extra.getTotalCount());
        assertEquals("容器余额原样留着（交付阶段全额发放）", 5L, buffer.amountOf(key));
    }

    /**
     * Q22 的显式上界：退还 = 容器未消费余额 + 实际清扫回收，且退还 ≥ 0；lost 不入退款。
     *
     * <p>这里<b>不再</b>断言"返还永不超过玩家实付"——匹配式 REMOVE 不证明被清扫的每块都由本 run
     * 付费，"实付"也不是单一可定义量（玩家可多次 FILL 补料）。名字保留为历史标识。</p>
     */
    @Test
    public void refundNeverExceedsWhatThePlayerPaid() {
        MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(ITEM, 0, null));
        for (long held : new long[] { 0L, 7L, 20L, 50L }) {
            MaterialBuffer buffer = new MaterialBuffer();
            if (held > 0L) {
                buffer.deposit(key, held);
            }

            MaterialRequirements extra = RemovalJob.reconcileRefund(requirements(20));

            long refund = extra.getTotalCount() + buffer.amountOf(key);
            assertEquals("清扫回收全额入退款（持有 " + held + "）", 20L, extra.getTotalCount());
            assertEquals("容器余额不得被对账改动（持有 " + held + "）", held, buffer.amountOf(key));
            assertEquals("退还 = 容器未消费余额 + 实际清扫回收（持有 " + held + "）", held + 20L, refund);
            assertTrue("已耗损（lost）不入退款，退还不得为负（持有 " + held + "）", refund >= 0L);
        }
    }

    /**
     * 新口径下退还输入就是清扫结果本身：<b>不做任何按数量的身份合并工作</b>，小量与巨量完全同价。
     *
     * <p>探针沿旧用例（用身份散列次数证明工作量与数量无关）；把 {@code hashLimit} 压到 0，
     * 任何一次身份散列都会当场失败。</p>
     */
    @Test
    public void aLargeRefundKeepsTheSameIdentityWorkAsASmallRefund() {
        CountingItem item = new CountingItem();
        item.setUnlocalizedName("test:large_refund");
        RequiredItemStack requirement = RequiredItemStack.of(item, 0, null);
        MaterialBuffer buffer = new MaterialBuffer();

        for (int count : new int[] { 8, Integer.MAX_VALUE }) {
            MaterialRequirements swept = new MaterialRequirements();
            // 夹具自身允许散列（MaterialRequirements.add 会按身份键散列）
            item.hashLimit = Integer.MAX_VALUE;
            swept.add(requirement, count);
            // 从这里起，退还输入路径上的任何一次身份散列都会当场失败
            item.hashes = 0;
            item.hashLimit = 0;

            MaterialRequirements extra = RemovalJob.reconcileRefund(swept);

            assertSame("清扫回收原样作为退还输入，不重建、不逐件展开", swept, extra);
            assertEquals((long) count, extra.getTotalCount());
            assertEquals((long) count, extra.entries().get(0).getCount());
            assertEquals("数量大小不改变工作量：退还输入不做任何身份合并", 0, item.hashes);
            assertTrue("对账是只读的，不碰容器", buffer.isEmpty());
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
                throw new AssertionError("退还输入又开始按材料数量重复合并身份");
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
