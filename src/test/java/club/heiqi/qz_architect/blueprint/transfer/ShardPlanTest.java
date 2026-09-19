package club.heiqi.qz_architect.blueprint.transfer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 片划分的纯逻辑用例（S7-1）。
 *
 * <p>钉住三件事：整除与余数划分、每片覆盖的 cell 区间自洽（不重叠、不遗漏）、非法入参 fail-fast。
 * 空蓝图没有片（调用方直接产出 header）也被钉住。</p>
 */
public class ShardPlanTest {

    @Test
    public void shardsSplitEvenlyWhenTheCellCountDivides() {
        ShardPlan plan = ShardPlan.of(10L, 5);
        assertEquals(2, plan.shardCount());
        assertEquals(0L, plan.fromCell(0));
        assertEquals(5L, plan.toCell(0));
        assertEquals(5L, plan.fromCell(1));
        assertEquals(10L, plan.toCell(1));
        assertEquals(5, plan.cellsInShard(0));
        assertEquals(5, plan.cellsInShard(1));
    }

    @Test
    public void theLastShardCarriesTheRemainder() {
        ShardPlan plan = ShardPlan.of(11L, 5);
        assertEquals(3, plan.shardCount());
        assertEquals(1, plan.cellsInShard(2));
        assertEquals(10L, plan.fromCell(2));
        assertEquals(11L, plan.toCell(2));
    }

    @Test
    public void aBlueprintSmallerThanOneShardYieldsASingleShard() {
        ShardPlan plan = ShardPlan.of(3L, 5);
        assertEquals(1, plan.shardCount());
        assertEquals(3, plan.cellsInShard(0));
        assertEquals(3L, plan.toCell(0));
    }

    @Test
    public void anEmptyBlueprintHasNoShards() {
        ShardPlan plan = ShardPlan.of(0L, 5);
        assertEquals(0, plan.shardCount());
        assertTrue(plan.isEmpty());
        assertThrows(IndexOutOfBoundsException.class, () -> plan.fromCell(0));
    }

    @Test
    public void everyCellBelongsToExactlyOneShard() {
        ShardPlan plan = ShardPlan.of(1000L, 7);
        long covered = 0L;
        for (int shard = 0; shard < plan.shardCount(); shard++) {
            for (long cell = plan.fromCell(shard); cell < plan.toCell(shard); cell++) {
                assertEquals("cell " + cell + " 必须落在自己的片里", shard, plan.shardOf(cell));
            }
            covered += plan.cellsInShard(shard);
        }
        assertEquals("片必须覆盖全部 cell 且不重叠", 1000L, covered);
    }

    /**
     * 片数溢出必须拒绝，不能退化成「负片数」划分（第 64 路 R64-O2）。
     *
     * <p>旧写法 {@code (cellCount + cellsPerShard - 1) / cellsPerShard} 在 cellCount 接近
     * {@code Long.MAX_VALUE} 时先溢出成负数，得到的是一个既不拒绝也不正确的划分。</p>
     */
    @Test
    public void aShardCountBeyondTheIntegerDomainIsRejectedInsteadOfOverflowing() {
        assertThrows(IllegalArgumentException.class, () -> ShardPlan.of(Long.MAX_VALUE, 2));
        assertThrows(IllegalArgumentException.class, () -> ShardPlan.of(1L << 32, 1));
    }

    @Test
    public void invalidArgumentsFailFast() {
        assertThrows(IllegalArgumentException.class, () -> ShardPlan.of(-1L, 5));
        assertThrows(IllegalArgumentException.class, () -> ShardPlan.of(10L, 0));
        ShardPlan plan = ShardPlan.of(10L, 5);
        assertThrows(IndexOutOfBoundsException.class, () -> plan.fromCell(2));
        assertThrows(IndexOutOfBoundsException.class, () -> plan.toCell(-1));
        assertThrows(IllegalArgumentException.class, () -> plan.shardOf(10L));
        assertThrows(IllegalArgumentException.class, () -> plan.shardOf(-1L));
    }
}
