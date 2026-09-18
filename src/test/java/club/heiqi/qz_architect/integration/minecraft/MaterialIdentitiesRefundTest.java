package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/**
 * 容器 → 玩家的归还语义（{@link MaterialIdentities#refund}）。
 *
 * <p><b>为什么必须有</b>：取消投影时容器里的材料必须回到玩家手里——投影一消失，它既没有归属
 * 也再取不出来（不变量 P5）。这条链一旦静默失败，玩家损失的是已经托管出去的真实材料，
 * 而界面上只看到"投影已取消"。</p>
 *
 * <p><b>还原入口为什么是注入的</b>：生产实现走原版物品注册表，而纯 JVM 里注册表既查不到
 * （{@code getNameForObject} 返回 null）也注册不进（{@code addObject} 会拉起 FML Loader）。
 * 因此本用例覆盖的是"怎么还"——拆堆、放不下则掉落、还原不出来则跳过；"从注册表取物品"
 * 那一步只能由实机覆盖。</p>
 */
public class MaterialIdentitiesRefundTest {

    private static final Item ITEM = new Item().setUnlocalizedName("test:refund");

    /** 数量超过单堆上限时必须拆成多堆：一个 {@code stackSize=100} 的堆在原版里是非法状态。 */
    @Test
    public void refundSplitsAmountsAboveTheStackLimit() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(new MaterialKey("test:refund", 0, null), 100L);
        RecordingSink sink = new RecordingSink(true);

        long refunded = MaterialIdentities.refund(sink, buffer, key -> new ItemStack(ITEM, 1, 0));

        assertEquals(100L, refunded);
        assertEquals("必须拆成两堆", 2, sink.given.size());
        assertEquals(64, sink.given.get(0).stackSize);
        assertEquals(36, sink.given.get(1).stackSize);
        assertTrue("放得下就不该掉落", sink.dropped.isEmpty());
    }

    /** 背包放不下时掉落在脚下：不能静默丢弃（取消投影本就保留已建成的方块，材料更不该消失）。 */
    @Test
    public void refundDropsWhatTheSinkRefuses() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(new MaterialKey("test:refund", 0, null), 3L);
        RecordingSink sink = new RecordingSink(false);

        assertEquals(3L, MaterialIdentities.refund(sink, buffer, key -> new ItemStack(ITEM, 1, 0)));

        assertTrue("背包拒收时不得假装收下", sink.given.isEmpty());
        assertEquals(1, sink.dropped.size());
        assertEquals(3, sink.dropped.get(0).stackSize);
    }

    /** 还原不出物品的身份跳过，<b>且不计入归还总数</b>——记账不能因为还不了就假装还了。 */
    @Test
    public void refundSkipsIdentitiesThatCannotBeResolved() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(new MaterialKey("test:refund", 0, null), 2L);
        buffer.deposit(new MaterialKey("test:gone", 0, null), 5L);
        RecordingSink sink = new RecordingSink(true);

        long refunded = MaterialIdentities.refund(
            sink, buffer, key -> "test:refund".equals(key.getName()) ? new ItemStack(ITEM, 1, 0) : null);

        assertEquals("只有还原得出来的那部分才算归还", 2L, refunded);
        assertEquals(1, sink.given.size());
        assertTrue(sink.dropped.isEmpty());
    }

    /** 记录去向：收下就进 {@code given}，拒收就转给 {@code drop}。 */
    private static final class RecordingSink implements MaterialIdentities.RefundSink {

        private final boolean accepts;
        private final List<ItemStack> given = new ArrayList<ItemStack>();
        private final List<ItemStack> dropped = new ArrayList<ItemStack>();

        private RecordingSink(boolean accepts) {
            this.accepts = accepts;
        }

        @Override
        public boolean give(ItemStack stack) {
            if (!accepts) {
                return false;
            }
            given.add(stack);
            return true;
        }

        @Override
        public void drop(ItemStack stack) {
            dropped.add(stack);
        }
    }
}
