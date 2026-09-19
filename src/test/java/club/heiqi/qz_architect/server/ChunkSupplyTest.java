package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;

import org.junit.Assert;
import org.junit.Test;

/**
 * 区块供给层：三类结论（就绪 / 让出 / 失败）、去重与释放、限额、超时、重试、归因，全部在纯 JVM 层定死。
 *
 * <p><b>为什么这层必须有用例</b>：这些语义在真实服务端上要跑几分钟才看得出后果，而后果都是「服务器卡住」
 * 或「世界原本加载的区块被作业顺手卸掉」这类不可逆的事。用假平台把 {@link ChunkSupplyPlatform} 换掉之后，
 * 「每 tick 到底发起了几次加载」「释放时到底卸了谁」都能逐条断言，于是限额与卸载纪律就有了真正的防线。</p>
 *
 * <p><b>覆盖的回归面</b>：限额被绕过（一次把手里的区块全要下来）、释放时不区分「谁加载的」（污染世界）、
 * 超时缺席（卡住的加载让作业永远 PENDING）、重试缺席（一次偶发读盘失败就整次失败）、失败丢归因
 * （玩家只看到「失败」而不知道是哪一块）。</p>
 */
public class ChunkSupplyTest {

    private static final long TIMEOUT = 30_000L;

    /** 可控时钟：超时判定必须能在用例里被推动，而不是靠 sleep。 */
    private static final class FakeClock implements LongSupplier {

        private long now = 1_000_000L;

        @Override
        public long getAsLong() {
            return now;
        }
    }

    /** 假平台：把「加载/生成/卸载」变成可断言的记账，不做任何真实 IO。 */
    private static final class FakePlatform implements ChunkSupplyPlatform {

        private final Set<Long> loaded = new HashSet<Long>();
        private final Set<Long> generated = new HashSet<Long>();
        private final List<Long> loadCalls = new ArrayList<Long>();
        private final List<Long> unloadCalls = new ArrayList<Long>();
        private boolean providerAvailable = true;
        private int failNextLoads;
        private int resident = 7;

        @Override
        public boolean providerAvailable() {
            return providerAvailable;
        }

        @Override
        public boolean loaded(int chunkX, int chunkZ) {
            return loaded.contains(key(chunkX, chunkZ));
        }

        @Override
        public boolean generated(int chunkX, int chunkZ) {
            return generated.contains(key(chunkX, chunkZ));
        }

        @Override
        public void load(int chunkX, int chunkZ) throws IOException {
            loadCalls.add(Long.valueOf(key(chunkX, chunkZ)));
            if (failNextLoads > 0) {
                failNextLoads--;
                throw new IOException("simulated chunk read failure");
            }
            // 原版语义：已生成则读盘、未生成则当场生成——两条路都以「进了内存」收尾
            generated.add(Long.valueOf(key(chunkX, chunkZ)));
            loaded.add(Long.valueOf(key(chunkX, chunkZ)));
        }

        @Override
        public void markUnload(int chunkX, int chunkZ) {
            unloadCalls.add(Long.valueOf(key(chunkX, chunkZ)));
        }

        @Override
        public int residentChunks() {
            return resident;
        }

        private int loadCount() {
            return loadCalls.size();
        }
    }

    private static ChunkSupplyLimits limits(int perTick, int maxResident, long timeout, int retries, long maxGen) {
        return new ChunkSupplyLimits(perTick, maxResident, timeout, retries, maxGen);
    }

    private static ChunkSupply supply(FakePlatform platform, FakeClock clock) {
        // 选区取 16×16 个区块列（够大，能容纳多需求用例；读数总数会随用例设定变化）
        return new ChunkSupply(platform, 0, 15, 0, 15, clock);
    }

    /** 本来就在内存里的区块当场给结论，而且这份可用性不是作业挣来的：释放时不得标记卸载。 */
    @Test
    public void alreadyLoadedChunkIsReadyImmediatelyAndNeverMarkedForUnload() {
        FakePlatform platform = new FakePlatform();
        platform.loaded.add(Long.valueOf(key(3, 4)));
        ChunkSupply supply = supply(platform, new FakeClock());

        ChunkSupply.Demand demand = supply.demand(3, 4);

        Assert.assertEquals(ChunkSupply.Conclusion.READY, demand.conclusion());
        Assert.assertEquals(0, supply.heldChunks());
        supply.release(3, 4);
        Assert.assertTrue("世界本来加载的区块绝不能被作业标记卸载", platform.unloadCalls.isEmpty());
    }

    /** 缺区块不再是失败：一次推进把它准备好，结论从 PENDING 变 READY。 */
    @Test
    public void missingChunkIsPreparedInsteadOfFailingTheJob() {
        FakePlatform platform = new FakePlatform();
        platform.generated.add(Long.valueOf(key(1, 1)));
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);

        ChunkSupply.Demand demand = supply.demand(1, 1);
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, demand.conclusion());

        supply.advance(limits(8, 256, TIMEOUT, 3, Long.MAX_VALUE));

        Assert.assertEquals(ChunkSupply.Conclusion.READY, demand.conclusion());
        Assert.assertEquals(1, platform.loadCount());
        Assert.assertEquals("作业自己加载的区块要记进持有限额", 1, supply.heldChunks());
        Assert.assertNull(supply.firstFailure());
    }

    /** 每 tick 发起数受限：超出的需求只是留到下一 tick，不能被当成失败。 */
    @Test
    public void perTickBudgetDefersRemainingDemandsInsteadOfFailing() {
        FakePlatform platform = new FakePlatform();
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);
        supply.demand(0, 0);
        supply.demand(1, 0);
        supply.demand(2, 0);

        supply.advance(limits(1, 256, TIMEOUT, 3, Long.MAX_VALUE));

        Assert.assertEquals("一次推进只允许发起一个", 1, platform.loadCount());
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, supply.demand(1, 0).conclusion());
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, supply.demand(2, 0).conclusion());

        supply.advance(limits(2, 256, TIMEOUT, 3, Long.MAX_VALUE));
        Assert.assertEquals(3, platform.loadCount());
    }

    /** 持有限额生效时不再发起新加载，且释放一个就立刻能继续——限额不能让作业卡死。 */
    @Test
    public void residentBudgetBlocksNewLoadsUntilSomethingIsReleased() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        supply.demand(0, 0);
        supply.demand(1, 0);

        supply.advance(limits(8, 1, TIMEOUT, 3, Long.MAX_VALUE));
        Assert.assertEquals(1, platform.loadCount());
        Assert.assertEquals(1, supply.heldChunks());

        supply.advance(limits(8, 1, TIMEOUT, 3, Long.MAX_VALUE));
        Assert.assertEquals("持有限额已满，第二次推进不得再发起", 1, platform.loadCount());

        supply.release(0, 0);
        Assert.assertEquals(1, platform.unloadCalls.size());
        supply.advance(limits(8, 1, TIMEOUT, 3, Long.MAX_VALUE));
        Assert.assertEquals("释放腾出配额后必须能继续", 2, platform.loadCount());
    }

    /** 同一区块列被多个 cell 需要时按坐标去重，最后一个引用释放才标记卸载。 */
    @Test
    public void demandsAreDeduplicatedByChunkAndUnloadedOnlyAfterTheLastRelease() {
        FakePlatform platform = new FakePlatform();
        platform.generated.add(Long.valueOf(key(5, 5)));
        ChunkSupply supply = supply(platform, new FakeClock());

        ChunkSupply.Demand first = supply.demand(5, 5);
        ChunkSupply.Demand second = supply.demand(5, 5);
        Assert.assertSame("同一区块必须复用同一条需求", first, second);
        Assert.assertEquals(2, first.references());

        supply.advance(limits(8, 256, TIMEOUT, 3, Long.MAX_VALUE));
        Assert.assertEquals(1, platform.loadCount());

        supply.release(5, 5);
        Assert.assertTrue("还有引用时不得卸载", platform.unloadCalls.isEmpty());
        supply.release(5, 5);
        Assert.assertEquals(1, platform.unloadCalls.size());
        Assert.assertEquals(0, supply.heldChunks());
    }

    /** 超时必须存在：否则一个卡住的加载会让作业永远停在「正在准备」。 */
    @Test
    public void demandThatWaitsTooLongFailsWithTimeout() {
        FakePlatform platform = new FakePlatform();
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);
        supply.demand(0, 0);
        supply.demand(1, 0);

        // 每 tick 只发起一个：第二个需求被留在队列里
        supply.advance(limits(1, 256, TIMEOUT, 3, Long.MAX_VALUE));
        clock.now += TIMEOUT;

        supply.advance(limits(1, 256, TIMEOUT, 3, Long.MAX_VALUE));

        ChunkSupply.Demand waiting = supply.demand(1, 0);
        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, waiting.conclusion());
        Assert.assertEquals(ChunkSupply.Failure.TIMEOUT, waiting.failure());
        Assert.assertSame(waiting, supply.firstFailure());
        Assert.assertEquals("归因必须带位置", 1, waiting.chunkX());
        Assert.assertEquals(0, waiting.chunkZ());
    }

    /** 偶发加载失败要自动重试；重试耗尽才失败，且归因是 READ_FAILED。 */
    @Test
    public void transientLoadFailureIsRetriedAndExhaustionFails() {
        FakePlatform platform = new FakePlatform();
        platform.failNextLoads = 1;
        ChunkSupply supply = supply(platform, new FakeClock());
        ChunkSupply.Demand demand = supply.demand(2, 2);

        supply.advance(limits(8, 256, TIMEOUT, 1, Long.MAX_VALUE));
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, demand.conclusion());

        supply.advance(limits(8, 256, TIMEOUT, 1, Long.MAX_VALUE));
        Assert.assertEquals("一次失败之后必须重试并成功", ChunkSupply.Conclusion.READY, demand.conclusion());

        FakePlatform stubborn = new FakePlatform();
        stubborn.failNextLoads = 99;
        ChunkSupply stubbornSupply = supply(stubborn, new FakeClock());
        ChunkSupply.Demand failing = stubbornSupply.demand(2, 2);
        for (int i = 0; i < 5; i++) {
            stubbornSupply.advance(limits(8, 256, TIMEOUT, 2, Long.MAX_VALUE));
        }
        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, failing.conclusion());
        Assert.assertEquals(ChunkSupply.Failure.READ_FAILED, failing.failure());
    }

    /** 区块提供者不可用是硬失败，并且要一次交代清楚所有未决需求，不能让作业继续空转。 */
    @Test
    public void unavailableProviderFailsEveryPendingDemand() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        supply.demand(0, 0);
        platform.providerAvailable = false;

        supply.advance(limits(8, 256, TIMEOUT, 3, Long.MAX_VALUE));

        ChunkSupply.Demand demand = supply.demand(0, 0);
        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, demand.conclusion());
        Assert.assertEquals(ChunkSupply.Failure.PROVIDER_UNAVAILABLE, demand.failure());
    }

    /** 生成限额（裁定 ① 的「限额」）：允许生成，但不允许无上限地生成。 */
    @Test
    public void generationBeyondBudgetFailsWithBudgetExceeded() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        supply.demand(0, 0);
        supply.demand(1, 0);

        supply.advance(limits(8, 256, TIMEOUT, 3, 1L));

        Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.demand(0, 0).conclusion());
        ChunkSupply.Demand blocked = supply.demand(1, 0);
        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, blocked.conclusion());
        Assert.assertEquals(ChunkSupply.Failure.BUDGET_EXCEEDED, blocked.failure());
        Assert.assertEquals("超限的区块必须带上位置", 1, blocked.chunkX());
        Assert.assertEquals(1, platform.loadCount());
    }

    /** 磁盘上已经生成的区块不算「新生成」，不得吃掉生成限额。 */
    @Test
    public void loadingAnAlreadyGeneratedChunkDoesNotConsumeTheGenerationBudget() {
        FakePlatform platform = new FakePlatform();
        platform.generated.add(Long.valueOf(key(0, 0)));
        platform.generated.add(Long.valueOf(key(1, 0)));
        ChunkSupply supply = supply(platform, new FakeClock());
        supply.demand(0, 0);
        supply.demand(1, 0);

        supply.advance(limits(8, 256, TIMEOUT, 3, 0L + 1L));

        Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.demand(0, 0).conclusion());
        Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.demand(1, 0).conclusion());
        Assert.assertEquals(0L, supply.generatedChunks());
    }

    /** 读数口径：已就绪 + 正在准备 + 尚未轮到 + 已失败恒等于选区总数（玩家看到的就是这四个数）。 */
    @Test
    public void snapshotStaysConsistentWithTheSelectionSize() {
        FakePlatform platform = new FakePlatform();
        platform.loaded.add(Long.valueOf(key(0, 0)));
        ChunkSupply supply = new ChunkSupply(platform, 0, 3, 0, 3, new FakeClock());

        ChunkSupply.Snapshot empty = supply.snapshot();
        Assert.assertEquals(16L, empty.total());
        Assert.assertEquals(0, empty.ready());
        Assert.assertEquals("尚未表达需求时全部算「未加载」", 16, empty.waiting());

        supply.demand(0, 0);
        supply.demand(1, 0);
        supply.advance(limits(8, 256, TIMEOUT, 3, Long.MAX_VALUE));

        ChunkSupply.Snapshot progress = supply.snapshot();
        Assert.assertEquals(16L, progress.total());
        Assert.assertEquals("本来就在内存 + 刚准备完", 2, progress.ready());
        Assert.assertEquals(14, progress.waiting());
        Assert.assertEquals(
            progress.total(),
            (long) progress.ready() + progress.loading() + progress.waiting() + progress.failed());
    }

    /** 选区尺寸按区块列数算，且不受推进进度影响（巨构要能在开始前就告诉玩家总数）。 */
    @Test
    public void selectionSizeIsCountedInChunkColumns() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = new ChunkSupply(platform, -2, 2, 10, 13, new FakeClock());
        Assert.assertEquals(5L * 4L, supply.totalChunks());
    }

    private static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }
}
