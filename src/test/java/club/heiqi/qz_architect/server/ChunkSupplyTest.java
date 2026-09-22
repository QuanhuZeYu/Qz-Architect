package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

import org.junit.Assert;
import org.junit.Test;

/**
 * 区块供给层：三类结论（就绪 / 让出 / 失败）、去重与释放、限额、超时、重试、归因、读数桶，全部在纯 JVM 层定死。
 *
 * <p><b>为什么这层必须有用例</b>：这些语义在真实服务端上要跑几分钟才看得出后果，而后果都是「服务器卡住」
 * 或「世界原本加载的区块被作业顺手卸掉」这类不可逆的事。用假平台把 {@link ChunkSupplyPlatform} 换掉之后，
 * 「每 tick 到底发起了几次加载」「释放时到底卸了谁」「需求有没有绕过限额自己去加载」「advance 加载有没有
 * 撤销待卸载标记」都能逐条断言。</p>
 *
 * <p><b>覆盖的回归面</b>（括号内为第 77 路审查实测的防线缺口）：限额被绕过、释放时不分「谁加载的」、
 * 超时缺席、重试缺席、失败丢归因、<b>重复 demand/release 让读数漂移</b>（F1）、
 * <b>已生成区块被生成限额误拒</b>（M8）、<b>失败后读数仍占着「正在准备」</b>（M10）、
 * <b>provider 守卫被删</b>（M12）、<b>已释放条目留在活动表里</b>（M14）。</p>
 *
 * <p><b>断言纪律</b>：读数的每条断言都落在<b>某一个具体的桶</b>上；五桶和式仍只是派生量
 *（{@code waiting} 由其余桶减出），只能作为辅助自洽检查，不能单独用来抓「计数从一个桶挪到另一个桶」
 * 的破坏（第 77 路 F2 实测）。</p>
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

    /**
     * 假平台：把「加载 / 生成 / 卸载」变成可断言的记账，不做任何真实 IO。
     *
     * <p>刻意对齐 1.7.10 的两条行为：{@code loadChunk} 的第一件事是把该区块从待卸载队列里摘掉；
     * {@code unloadQueuedChunks} 之后区块才真的离开内存。</p>
     */
    private static final class FakePlatform implements ChunkSupplyPlatform {

        private final Set<Long> loaded = new HashSet<Long>();
        private final Set<Long> generated = new HashSet<Long>();
        /** 已标记卸载、等待原版每 tick 执行的区块。 */
        private final Set<Long> pendingUnload = new HashSet<Long>();
        private final List<Long> loadCalls = new ArrayList<Long>();
        private final List<Long> unloadCalls = new ArrayList<Long>();
        /** 因为再次加载而撤销掉的待卸载标记（第 77 路 F1 的核心观测点）。 */
        private final List<Long> unloadCancellations = new ArrayList<Long>();
        /** 共享持有计数与"这一列是否由租约加载"（F4 的平台记账，与生产实现同语义）。 */
        private final Map<Long, Integer> holders = new HashMap<Long, Integer>();
        private final Set<Long> loadedByLease = new HashSet<Long>();
        private boolean providerAvailable = true;
        private int failNextLoads;
        private boolean failNextUnload;
        private Runnable onLoad;
        private int resident = 7;

        @Override
        public boolean providerAvailable() {
            return providerAvailable;
        }

        @Override
        public boolean loaded(int chunkX, int chunkZ) {
            requireProvider();
            return loaded.contains(key(chunkX, chunkZ));
        }

        @Override
        public boolean generated(int chunkX, int chunkZ) {
            requireProvider();
            return generated.contains(key(chunkX, chunkZ));
        }

        @Override
        public void load(int chunkX, int chunkZ) throws IOException {
            requireProvider();
            long key = key(chunkX, chunkZ);
            loadCalls.add(Long.valueOf(key));
            if (onLoad != null) onLoad.run();
            if (failNextLoads > 0) {
                failNextLoads--;
                throw new IOException("simulated chunk load failure");
            }
            // 原版 loadChunk 首行：把该区块从待卸载队列里摘掉
            if (pendingUnload.remove(Long.valueOf(key))) {
                unloadCancellations.add(Long.valueOf(key));
            }
            // 原版语义：已生成则读盘、未生成则当场生成——两条路都以「进了内存」收尾
            generated.add(Long.valueOf(key));
            loaded.add(Long.valueOf(key));
        }

        @Override
        public void retain(int chunkX, int chunkZ, boolean loadedByThisHolder) {
            Long key = Long.valueOf(key(chunkX, chunkZ));
            Integer current = holders.get(key);
            holders.put(key, Integer.valueOf((current == null ? 0 : current.intValue()) + 1));
            if (loadedByThisHolder) {
                loadedByLease.add(key);
            }
        }

        @Override
        public boolean releaseRetained(int chunkX, int chunkZ) {
            Long key = Long.valueOf(key(chunkX, chunkZ));
            Integer current = holders.get(key);
            if (current == null) {
                return false;
            }
            if (current.intValue() > 1) {
                holders.put(key, Integer.valueOf(current.intValue() - 1));
                return false;
            }
            holders.remove(key);
            return loadedByLease.remove(key);
        }

        @Override
        public void markUnload(int chunkX, int chunkZ) {
            if (failNextUnload) {
                failNextUnload = false;
                throw new IllegalStateException("simulated unload failure");
            }
            unloadCalls.add(Long.valueOf(key(chunkX, chunkZ)));
            pendingUnload.add(Long.valueOf(key(chunkX, chunkZ)));
        }

        @Override
        public int residentChunks() {
            requireProvider();
            return resident;
        }

        /** 模拟原版每 tick 的 {@code unloadQueuedChunks}：待卸载的区块真的离开内存。 */
        private void runVanillaUnload() {
            for (Long key : new ArrayList<Long>(pendingUnload)) {
                loaded.remove(key);
            }
            pendingUnload.clear();
        }

        private int loadCount() {
            return loadCalls.size();
        }

        private void requireProvider() {
            if (!providerAvailable) {
                throw new IllegalStateException("chunk provider is unavailable");
            }
        }
    }

    private static ChunkSupplyLimits limits(int perTick, int maxResident, long timeout, int retries, long maxGen) {
        return new ChunkSupplyLimits(perTick, maxResident, timeout, retries, maxGen);
    }

    private static ChunkSupplyLimits defaults() {
        return limits(8, 256, TIMEOUT, 3, Long.MAX_VALUE);
    }

    /** 默认选区：8×8 个区块列（total=64），用例坐标都落在这里面。 */
    private static ChunkSupply supply(FakePlatform platform, FakeClock clock) {
        return new ChunkSupply(platform, 0, 7, 0, 7, clock);
    }

    private static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }

    @Test
    public void unloadFailureRetainsCleanupWithoutReleasingSharedHolderTwice() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        supply.demand(0, 0);
        supply.advance(defaults());
        platform.failNextUnload = true;
        try {
            supply.release(0, 0);
            Assert.fail("应保留卸载失败");
        } catch (IllegalStateException expected) {
            Assert.assertEquals("simulated unload failure", expected.getMessage());
        }
        Assert.assertTrue(platform.holders.isEmpty());
        supply.release(0, 0);
        Assert.assertEquals(1, platform.unloadCalls.size());
        supply.release(0, 0);
        Assert.assertEquals(1, platform.unloadCalls.size());
    }

    /** 资源失效必须重用原需求；否则每次复检都会泄漏一次引用。 */
    @Test
    public void lostChunkIsReacquiredWithoutAddingAReference() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        ChunkSupply.Demand demand = supply.demand(0, 0);
        supply.advance(defaults());
        Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.availability(demand));
        platform.loaded.remove(Long.valueOf(key(0, 0)));
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, supply.availability(demand));
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, supply.availability(demand));
        supply.advance(defaults());
        Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.availability(demand));
        Assert.assertEquals(2, platform.loadCalls.size());
        supply.release(0, 0);
        Assert.assertTrue(platform.holders.isEmpty());
        Assert.assertEquals(1, platform.unloadCalls.size());
        supply.release(0, 0);
        Assert.assertEquals(1, platform.unloadCalls.size());
    }

    /** 两个真实供给实例必须消费同一计数配额，不能因重入或换作业重获加载次数。 */
    @Test
    public void independentSuppliesShareTheSameTickChunkQuota() throws Exception {
        FakePlatform firstPlatform = new FakePlatform();
        FakePlatform secondPlatform = new FakePlatform();
        ChunkSupply first = supply(firstPlatform, new FakeClock());
        ChunkSupply second = supply(secondPlatform, new FakeClock());
        ChunkSupply.Demand firstDemand = first.demand(0, 0);
        ChunkSupply.Demand secondDemand = second.demand(1, 0);
        CellWorkBudget work = PlacementJobTest.tickBudget();
        java.lang.reflect.Field remaining = CellWorkBudget.class.getDeclaredField("remainingChunks");
        remaining.setAccessible(true);
        remaining.setInt(work, 1);
        first.advance(defaults(), work);
        second.advance(defaults(), work);
        first.advance(defaults(), work);
        Assert.assertEquals(ChunkSupply.Conclusion.READY, firstDemand.conclusion());
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, secondDemand.conclusion());
        Assert.assertEquals(1, firstPlatform.loadCalls.size());
        Assert.assertEquals(0, secondPlatform.loadCalls.size());
        second.advance(defaults(), PlacementJobTest.tickBudget());
        Assert.assertEquals(ChunkSupply.Conclusion.READY, secondDemand.conclusion());
        first.release(0, 0);
        second.release(1, 0);
    }

    @Test
    public void slowLoadLeavesTheNextColumnPendingUntilANewBudget() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        ChunkSupply.Demand first = supply.demand(0, 0);
        ChunkSupply.Demand second = supply.demand(1, 0);
        platform.onLoad = () -> {
            try {
                Thread.sleep(120L);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
        };
        CellWorkBudget work = PlacementJobTest.tickBudget();
        supply.advance(defaults(), work::hasTimeLeft);
        Assert.assertEquals("第一列慢回调后不能启动第二列", 1, platform.loadCalls.size());
        Assert.assertEquals(ChunkSupply.Conclusion.READY, first.conclusion());
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, second.conclusion());
        platform.onLoad = null;
        CellWorkBudget next = PlacementJobTest.tickBudget();
        supply.advance(defaults(), next::hasTimeLeft);
        Assert.assertEquals(2, platform.loadCalls.size());
        Assert.assertEquals(ChunkSupply.Conclusion.READY, second.conclusion());
        supply.release(0, 0);
        supply.release(1, 0);
    }

    /** 已驻留的巨构足迹不得增加推进遍历；操作计数比耗时阈值更稳定。 */
    @Test
    public void advanceVisitsOnlyPendingAmongThousandsOfReadyColumns() throws Exception {
        FakePlatform platform = new FakePlatform();
        FakeClock clock = new FakeClock();
        int last = 4098;
        ChunkSupply supply = new ChunkSupply(platform, 0, last, 0, 0, clock);
        int ready = 0;
        for (int x = 0; x <= last; x++) {
            if (x % 2049 != 0) {
                platform.loaded.add(Long.valueOf(key(x, 0)));
                ready++;
            }
            supply.demand(x, 0);
        }
        CountingMap<Long, ChunkSupply.Demand> active = countMap(supply, "active");
        CountingSet<ChunkSupply.Demand> pending = countSet(supply, "pending");
        platform.failNextLoads = 1;
        supply.advance(limits(2, last + 1, TIMEOUT, 3, Long.MAX_VALUE));
        Assert.assertEquals("先扫三条超时，再尝试两条；失败不能本轮重试", 3 + 2, pending.visits);
        Assert.assertEquals(java.util.Arrays.asList(key(0, 0), key(2049, 0)), platform.loadCalls);
        Assert.assertEquals(2, pending.size());

        supply.advance(limits(1, last + 1, TIMEOUT, 3, Long.MAX_VALUE));
        Assert.assertEquals("下一轮仍优先重试原登记位置", Long.valueOf(key(0, 0)), platform.loadCalls.get(2));
        Assert.assertEquals(3 + 2 + 2 + 1, pending.visits);
        Assert.assertEquals(1, pending.size());
        platform.providerAvailable = false;
        supply.advance(defaults());
        Assert.assertEquals(ChunkSupply.Failure.PROVIDER_UNAVAILABLE, supply.firstFailure().failure());
        Assert.assertEquals(1 + 3 + 2 + 2 + 1, pending.visits);
        Assert.assertTrue(pending.isEmpty());
        supply.advance(defaults());
        Assert.assertEquals("无 PENDING 时不扫描任何历史条目", 1 + 3 + 2 + 2 + 1, pending.visits);
        Assert.assertEquals("active 只作坐标索引，不能再扫描 READY 足迹", 0, active.entries.visits);
        Assert.assertEquals(ready + 2L, supply.snapshot().ready());
        Assert.assertEquals(1L, supply.snapshot().failed());
        Assert.assertEquals(0L, supply.snapshot().loading());
    }

    /** 索引跟随租约与重登记，桶仍按历史进度计数；每轮限额必须取新值。 */
    @Test
    public void pendingLifecyclePreservesReleaseOrderAndDynamicLimits() throws Exception {
        FakePlatform platform = new FakePlatform();
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);
        ChunkSupply.Demand first = supply.demand(0, 0);
        Assert.assertSame(first, supply.demand(0, 0));
        supply.demand(1, 0);
        supply.demand(2, 0);
        CountingSet<ChunkSupply.Demand> pending = countSet(supply, "pending");
        supply.release(0, 0);
        Assert.assertEquals("非最终 release 仍应推进", 3, pending.size());
        supply.release(1, 0);
        Assert.assertEquals(2, pending.size());
        supply.demand(1, 0);
        supply.advance(limits(1, 1, TIMEOUT, 3, 1));
        supply.advance(limits(8, 1, TIMEOUT, 3, 1));
        Assert.assertEquals("达到驻留限额后不能加载", 1, platform.loadCount());
        platform.generated.add(Long.valueOf(key(2, 0)));
        supply.advance(limits(8, 2, TIMEOUT, 3, 1));
        Assert.assertEquals("驻留限额上调即生效，已生成列不占生成配额",
            java.util.Arrays.asList(key(0, 0), key(2, 0)), platform.loadCalls);
        supply.advance(limits(8, 3, TIMEOUT, 3, 2));
        Assert.assertEquals("重新登记追加在原等待者之后，生成限额上调即生效",
            java.util.Arrays.asList(key(0, 0), key(2, 0), key(1, 0)), platform.loadCalls);
        Assert.assertTrue(pending.isEmpty());
        Assert.assertEquals(2L, supply.generatedChunks());
        supply.release(0, 0);
        ChunkSupply.Demand again = supply.demand(0, 0);
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, again.conclusion());
        Assert.assertEquals(1, pending.size());
        Assert.assertEquals("历史 READY 再登记不重复进入 loading 桶", 0L, supply.snapshot().loading());
        supply.advance(limits(8, 3, 0, 3, 2));
        Assert.assertEquals("动态超时优先于加载", ChunkSupply.Failure.TIMEOUT, again.failure());
        Assert.assertEquals(3, platform.loadCount());
        Assert.assertEquals(2L, supply.snapshot().ready());
        Assert.assertEquals(1L, supply.snapshot().failed());
        Assert.assertTrue(pending.isEmpty());
        supply.release(0, 0);
        Assert.assertEquals(ChunkSupply.Failure.TIMEOUT, supply.demand(0, 0).failure());
        Assert.assertTrue("已失败重登记仍是终态，不重新入队", pending.isEmpty());
        ChunkSupply.Demand retry = supply.demand(3, 0);
        platform.failNextLoads = 2;
        supply.advance(limits(8, 3, TIMEOUT, 3, 3));
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, retry.conclusion());
        supply.advance(limits(8, 3, TIMEOUT, 0, 3));
        Assert.assertEquals("重试限额下调也必须立即生效", ChunkSupply.Failure.READ_FAILED, retry.failure());
        Assert.assertEquals("同轮不能用剩余预算重复重试", 3 + 1 + 1, platform.loadCount());
        Assert.assertTrue(pending.isEmpty());
    }

    /** 超时先发生也不能抢走登记更早的失败归因；READY 重登记尤其会倒转两种顺序。 */
    @Test
    public void gateFailureUsesOriginalRegistrationOrderWithoutScanningHeldHistory() throws Exception {
        FakePlatform platform = new FakePlatform();
        FakeClock clock = new FakeClock();
        // 扩大测试窗口以验证大量已登记列不会使失败查询退化为线性扫描。
        java.lang.reflect.Constructor<PlacementChunkGate> constructor = PlacementChunkGate.class
            .getDeclaredConstructor(ChunkSupplyPlatform.class, int.class, int.class, int.class, int.class,
                int.class, int.class);
        constructor.setAccessible(true);
        PlacementChunkGate gate = constructor.newInstance(platform, 0, 4097, 0, 0, 4098, 4098);
        Object forward = field(gate, "forward").get(gate);
        ChunkSupply supply = (ChunkSupply) field(forward, "supply").get(forward);
        field(supply, "clock").set(supply, clock);
        platform.loaded.add(Long.valueOf(key(0, 0)));
        Assert.assertTrue(gate.ready(0, 0));
        Assert.assertFalse(gate.ready(16, 0));
        for (int x = 2; x <= 4097; x++) {
            platform.loaded.add(Long.valueOf(key(x, 0)));
            Assert.assertTrue(gate.ready(x << 4, 0));
        }
        CountingMap<Long, Object> held = countMap(forward, "held");
        Assert.assertNull(gate.failureStatus());
        clock.now += TIMEOUT;
        platform.loaded.remove(Long.valueOf(key(0, 0)));
        Assert.assertFalse(gate.ready(0, 0));
        platform.failNextLoads = 1;
        supply.advance(limits(8, 4098, TIMEOUT, 0, Long.MAX_VALUE));
        Assert.assertEquals("供给层既有首次发生失败语义不变", 1, supply.firstFailure().chunkX());
        Assert.assertEquals(ChunkSupply.Failure.TIMEOUT, supply.firstFailure().failure());
        for (int i = 0; i < 100; i++) {
            Assert.assertEquals(club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status.CHUNK_READ_FAILED,
                gate.failureStatus());
            Assert.assertEquals(8, gate.failureX());
            Assert.assertEquals(8, gate.failureZ());
        }
        Assert.assertEquals("失败查询及失败事件不扫描历史足迹", 0, held.entries.visits);
        gate.releaseAll();
        Assert.assertFalse("世界原本加载的共享列不能被卸载", platform.unloadCalls.contains(key(2, 0)));
        Assert.assertNull(gate.failureStatus());
        Assert.assertTrue(platform.holders.isEmpty());

        // 逐列释放/退休口径（2B §3.4）：终态兜底把已释放列真正遗忘进 retired 桶——
        // settled 不再随已处理总列数增长，而首失败归因不因退休丢失。
        ChunkSupply.Snapshot retired = supply.snapshot();
        Assert.assertEquals("释放的 4098 列必须全部退休（settled 与已处理总列数无关）",
            4098L, retired.retired());
        Assert.assertEquals("退休不得改变首失败归因（供给层）", 1, supply.firstFailure().chunkX());
        Assert.assertEquals(ChunkSupply.Failure.TIMEOUT, supply.firstFailure().failure());
        assertFiveBuckets(retired);
    }

    private static java.lang.reflect.Field field(Object target, String name) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @SuppressWarnings("unchecked")
    private static <K, V> CountingMap<K, V> countMap(Object target, String name) throws Exception {
        java.lang.reflect.Field field = field(target, name);
        CountingMap<K, V> counted = new CountingMap<K, V>((Map<K, V>) field.get(target));
        field.set(target, counted);
        return counted;
    }

    @SuppressWarnings("unchecked")
    private static <E> CountingSet<E> countSet(Object target, String name) throws Exception {
        java.lang.reflect.Field field = field(target, name);
        CountingSet<E> counted = new CountingSet<E>((Set<E>) field.get(target));
        field.set(target, counted);
        return counted;
    }

    /** 仅测试侧包装真实集合；计的是被遍历条目数，不用源码快照或运行时间猜成本。 */
    private static final class CountingSet<E> extends java.util.AbstractSet<E> {

        private final Set<E> delegate;
        private int visits;

        private CountingSet(Set<E> delegate) {
            this.delegate = delegate;
        }

        @Override
        public java.util.Iterator<E> iterator() {
            java.util.Iterator<E> iterator = delegate.iterator();
            return new java.util.Iterator<E>() {

                @Override
                public boolean hasNext() {
                    return iterator.hasNext();
                }

                @Override
                public E next() {
                    visits++;
                    return iterator.next();
                }

                @Override
                public void remove() {
                    iterator.remove();
                }
            };
        }

        @Override
        public int size() {
            return delegate.size();
        }

        @Override
        public boolean add(E value) {
            return delegate.add(value);
        }

        @Override
        public boolean remove(Object value) {
            return delegate.remove(value);
        }
    }

    private static final class CountingMap<K, V> extends java.util.AbstractMap<K, V> {

        private final Map<K, V> delegate;
        private final CountingSet<Map.Entry<K, V>> entries;

        private CountingMap(Map<K, V> delegate) {
            this.delegate = delegate;
            this.entries = new CountingSet<Map.Entry<K, V>>(delegate.entrySet());
        }

        @Override
        public Set<Map.Entry<K, V>> entrySet() {
            return entries;
        }

        @Override
        public V get(Object key) {
            return delegate.get(key);
        }

        @Override
        public V put(K key, V value) {
            return delegate.put(key, value);
        }

        @Override
        public V remove(Object key) {
            return delegate.remove(key);
        }

        @Override
        public int size() {
            return delegate.size();
        }

        @Override
        public void clear() {
            delegate.clear();
        }
    }

    // ---------- 三类结论 ----------

    /** 本来就在内存里的区块当场给结论、**不发起加载**，而且这份可用性不是作业挣来的：释放时不得标记卸载。 */
    @Test
    public void alreadyLoadedChunkIsReadyImmediatelyAndNeverMarkedForUnload() {
        FakePlatform platform = new FakePlatform();
        platform.loaded.add(Long.valueOf(key(3, 4)));
        ChunkSupply supply = supply(platform, new FakeClock());

        ChunkSupply.Demand demand = supply.demand(3, 4);

        Assert.assertEquals(ChunkSupply.Conclusion.READY, demand.conclusion());
        Assert.assertEquals(1L, supply.snapshot().ready());
        Assert.assertEquals("需求只登记，不得绕过 chunksPerTick 发起加载", 0, platform.loadCount());
        supply.advance(defaults());
        Assert.assertEquals("已经是 READY 的列在 advance 里也不重载", 0, platform.loadCount());
        supply.release(3, 4);
        Assert.assertTrue("世界本来加载的区块绝不能被作业标记卸载", platform.unloadCalls.isEmpty());
        Assert.assertEquals(0, supply.heldChunks());
    }

    /**
     * <b>需求不加载、加载归 advance 且受每 tick 预算约束</b>：已在内存的列 demand 当场 READY 且零加载；
     * 缺列的 demand 仍是 PENDING，由 advance 按 {@code chunksPerTick} 逐个补上。
     *
     * <p>这条钉住"快路径不得自己发起加载"：若把 {@code platform.load()} 塞回 demand，第一条断言与
     * 本次推进的加载计数都会变红；若 advance 不再加载，缺列永远备不齐。</p>
     */
    @Test
    public void demandOnlyRegistersWhileAdvancePaysTheLoadBudget() {
        FakePlatform platform = new FakePlatform();
        platform.loaded.add(Long.valueOf(key(3, 4)));
        platform.generated.add(Long.valueOf(key(1, 1)));
        platform.generated.add(Long.valueOf(key(2, 1)));
        ChunkSupply supply = supply(platform, new FakeClock());

        ChunkSupply.Demand loaded = supply.demand(3, 4);
        ChunkSupply.Demand missing = supply.demand(1, 1);
        supply.demand(2, 1);

        Assert.assertEquals(ChunkSupply.Conclusion.READY, loaded.conclusion());
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, missing.conclusion());
        Assert.assertEquals("需求阶段一次加载都不许发起", 0, platform.loadCount());

        supply.advance(limits(1, 256, TIMEOUT, 3, Long.MAX_VALUE));

        Assert.assertEquals("每 tick 预算只允许一次加载", 1, platform.loadCount());
        Assert.assertEquals("这一格加载的必须是缺列的 PENDING 需求",
            Long.valueOf(key(1, 1)), platform.loadCalls.get(0));
        Assert.assertEquals(ChunkSupply.Conclusion.READY, missing.conclusion());
    }

    /** 缺区块不再是失败：一次推进把它准备好，结论从 PENDING 变 READY。 */
    @Test
    public void missingChunkIsPreparedInsteadOfFailingTheJob() {
        FakePlatform platform = new FakePlatform();
        platform.generated.add(Long.valueOf(key(1, 1)));
        ChunkSupply supply = supply(platform, new FakeClock());

        ChunkSupply.Demand demand = supply.demand(1, 1);
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, demand.conclusion());

        supply.advance(defaults());

        Assert.assertEquals(ChunkSupply.Conclusion.READY, demand.conclusion());
        Assert.assertEquals(1, platform.loadCount());
        Assert.assertEquals("作业自己加载的区块要记进持有限额", 1, supply.heldChunks());
        Assert.assertNull(supply.firstFailure());
    }

    // ---------- 限额 ----------

    /** 每 tick 发起数受限：超出的需求只是留到下一 tick，不能被当成失败。 */
    @Test
    public void perTickBudgetDefersRemainingDemandsInsteadOfFailing() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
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

    /** 磁盘上已经生成的区块不算「新生成」，不得吃掉生成限额——否则把该键调小会把纯读盘也拒掉。 */
    @Test
    public void generationBudgetNeverRejectsAlreadyGeneratedChunks() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        // 先让一次真实生成把限额用满
        supply.demand(0, 0);
        supply.advance(limits(8, 256, TIMEOUT, 3, 1L));
        Assert.assertEquals(1L, supply.generatedChunks());

        platform.generated.add(Long.valueOf(key(1, 0)));
        ChunkSupply.Demand diskOnly = supply.demand(1, 0);
        supply.advance(limits(8, 256, TIMEOUT, 3, 1L));

        Assert.assertEquals("只差读盘的区块不得被生成限额拒掉", ChunkSupply.Conclusion.READY, diskOnly.conclusion());
        Assert.assertEquals("读盘不得计入生成限额", 1L, supply.generatedChunks());
    }

    /** 生成限额（裁定 ① 的「限额」）：允许生成，但不允许无上限地生成；超限要带位置。 */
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

    // ---------- 去重与释放 ----------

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

        supply.advance(defaults());
        Assert.assertEquals(1, platform.loadCount());

        supply.release(5, 5);
        Assert.assertTrue("还有引用时不得卸载", platform.unloadCalls.isEmpty());
        supply.release(5, 5);
        Assert.assertEquals(1, platform.unloadCalls.size());
        Assert.assertEquals(0, supply.heldChunks());
    }

    /**
     * 释放过的列再次需求时，必须真的走一次 {@code load()}。
     *
     * <p>第 77 路 F1 的第 2 条：旧实现只信 {@code platform.loaded()}，于是「已释放但卸载还没执行」的列
     * 会被报成 READY，而它的待卸载标记仍挂在原版队列上——原版执行卸载后供给层依旧报 READY。</p>
     */
    @Test
    public void releasedChunkIsReloadedAndDetachedFromTheUnloadQueueBeforeBeingReadyAgain() {
        FakePlatform platform = new FakePlatform();
        platform.generated.add(Long.valueOf(key(1, 1)));
        ChunkSupply supply = supply(platform, new FakeClock());

        supply.demand(1, 1);
        supply.advance(defaults());
        supply.release(1, 1);
        Assert.assertEquals(1, platform.unloadCalls.size());
        Assert.assertEquals("释放后待卸载标记必须挂着", 1, platform.pendingUnload.size());

        ChunkSupply.Demand again = supply.demand(1, 1);
        Assert.assertEquals("释放过的列不得直接报 READY", ChunkSupply.Conclusion.PENDING, again.conclusion());
        supply.advance(defaults());

        Assert.assertEquals(ChunkSupply.Conclusion.READY, again.conclusion());
        Assert.assertEquals("再次需求必须真的走一次 load（它才会撤销待卸载标记）", 2, platform.loadCount());
        Assert.assertTrue("待卸载标记必须被撤销，否则这一列随时会被原版卸掉", platform.pendingUnload.isEmpty());
        Assert.assertEquals(1, platform.unloadCancellations.size());
    }

    /** 释放后原版真的执行了卸载：再次需求必须把它重新加载回来，而不是报 READY。 */
    @Test
    public void releasedChunkThatIsReallyUnloadedIsLoadedAgainOnNextDemand() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());

        supply.demand(2, 2);
        supply.advance(defaults());
        supply.release(2, 2);
        platform.runVanillaUnload();
        Assert.assertFalse(platform.loaded(2, 2));

        ChunkSupply.Demand again = supply.demand(2, 2);
        Assert.assertEquals(ChunkSupply.Conclusion.PENDING, again.conclusion());
        supply.advance(defaults());
        Assert.assertEquals(ChunkSupply.Conclusion.READY, again.conclusion());
        Assert.assertTrue(platform.loaded(2, 2));
    }

    /** 世界原本就加载的列不占本作业配额——反复持有它不得让持有限额泄漏。 */
    @Test
    public void worldLoadedChunksNeverConsumeTheResidentBudget() {
        FakePlatform platform = new FakePlatform();
        platform.loaded.add(Long.valueOf(key(0, 0)));
        ChunkSupply supply = supply(platform, new FakeClock());

        for (int round = 0; round < 3; round++) {
            supply.demand(0, 0);
            supply.advance(limits(8, 1, TIMEOUT, 3, Long.MAX_VALUE));
            supply.release(0, 0);
            Assert.assertEquals("世界原本加载的区块不占本作业配额", 0, supply.heldChunks());
        }
    }

    /** 已释放的列不得留在活动表里：巨构下那是 O(选区) 的每 tick 遍历。 */
    @Test
    public void activeDemandTableDoesNotGrowWithReleasedColumns() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = new ChunkSupply(platform, 0, 3, 0, 3, new FakeClock());

        for (int round = 0; round < 3; round++) {
            for (int x = 0; x <= 3; x++) {
                for (int z = 0; z <= 3; z++) {
                    supply.demand(x, z);
                    supply.release(x, z);
                }
            }
        }

        Assert.assertEquals("三轮全部释放之后活动表必须为空", 0, supply.outstandingDemands());
    }

    /** retire 必须真正遗忘已完成列：settled 条目数不随已处理列数增长，退休计数进入第五桶。 */
    @Test
    public void retireForgetsSettledColumnsWithoutGrowingTheConclusionTable() throws Exception {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = new ChunkSupply(platform, 0, 15, 0, 15, new FakeClock());
        CountingMap<Long, Object> settled = countMap(supply, "settled");

        for (int x = 0; x < 4; x++) {
            platform.loaded.add(Long.valueOf(key(x, 0)));
            supply.demand(x, 0);
            supply.release(x, 0);
            // 每轮只需求/释放当前列，且上一轮已退休：结算表恒只保留当前这一列的结论
            Assert.assertEquals("释放把当前列的结论落进结算表", 1, settled.size());
            supply.retire(x, 0);
            Assert.assertEquals("退休必须真正摘除该列的结算条目", 0, settled.size());
        }
        Assert.assertEquals("settled 条目数不得随已处理列数增长", 0, settled.size());
        Assert.assertEquals(4L, supply.snapshot().retired());
        Assert.assertEquals("退休把列从原桶搬进 retired，不是两处都记", 0L, supply.snapshot().ready());

        // 仍被 active 持有的列不许退休：no-op，且不动记账
        supply.demand(5, 0);
        supply.retire(5, 0);
        Assert.assertEquals("仍被 active 持有的列不得退休", 4L, supply.snapshot().retired());
        Assert.assertEquals(1, supply.outstandingDemands());
    }

    /** 遗忘已完成列不得重置 run 累计生成配额（对齐 maxGeneratedChunks）。 */
    @Test
    public void retireNeverTouchesTheGeneratedBudget() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        // 真正触发过一次生成：占掉 1 个生成配额
        supply.demand(0, 0);
        supply.advance(limits(8, 256, TIMEOUT, 3, 1L));
        Assert.assertEquals(1L, supply.generatedChunks());
        supply.release(0, 0);
        supply.retire(0, 0);

        Assert.assertEquals("退休不得重置 run 累计生成额度", 1L, supply.generatedChunks());

        // 配额只有 1：下一列要现场生成，必须仍被限额挡住（退休没有悄悄放宽额度）
        ChunkSupply.Demand blocked = supply.demand(1, 0);
        supply.advance(limits(8, 256, TIMEOUT, 3, 1L));
        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, blocked.conclusion());
        Assert.assertEquals(ChunkSupply.Failure.BUDGET_EXCEEDED, blocked.failure());
    }

    /** 五桶恒等式必须在退休与重登记之间都成立：重登记把列从 retired 取回，不得与其它桶重复计数。 */
    @Test
    public void retireKeepsTheFiveBucketIdentityAcrossReregistration() {
        FakePlatform platform = new FakePlatform();
        platform.loaded.add(Long.valueOf(key(0, 0)));
        ChunkSupply supply = new ChunkSupply(platform, 0, 3, 0, 3, new FakeClock());

        Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.demand(0, 0).conclusion());
        supply.release(0, 0);
        supply.retire(0, 0);
        ChunkSupply.Snapshot retired = supply.snapshot();
        Assert.assertEquals(1L, retired.retired());
        Assert.assertEquals("退休把这一列从 ready 桶搬走", 0L, retired.ready());
        assertFiveBuckets(retired);

        // 重登记：列从 retired 取回，按新需求重新走一遍（这里仍在内存，当场 READY）
        ChunkSupply.Demand again = supply.demand(0, 0);
        Assert.assertEquals(ChunkSupply.Conclusion.READY, again.conclusion());
        ChunkSupply.Snapshot reregistered = supply.snapshot();
        Assert.assertEquals("重登记必须把列从 retired 取回，不得与其它桶重复计数", 0L, reregistered.retired());
        Assert.assertEquals(1L, reregistered.ready());
        assertFiveBuckets(reregistered);
    }

    /**
     * <b>退休记忆不能是有限容量表</b>：一列退休、隔了超过旧容量（16）次退休之后再重新登记，
     * 也必须把 {@code retiredCount} 减回去。
     *
     * <p>旧实现把刚退休的 key 记进容量 16 的 {@code recentlyRetired}，第 17 次退休把它淘汰；重登记时
     * 找不到 key 就不再减 retired，同一列同时计 retired 与 ready。实测（20×3 选区、{@code total=60}）：
     * 内部五项 {@code ready=40, retired=60, undecided=-2}（负的是内部派生量 {@code undecided}，公开
     * {@code waiting()} 已被 {@code max(0, …)} 夹成 0），首处不一致 {@code z=2 x=0}。本条用 20 列直接压这条路径。</p>
     */
    @Test
    public void reregistrationLongAfterRetirementStillBalancesTheBuckets() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = new ChunkSupply(platform, 0, 19, 0, 0, new FakeClock());
        for (int x = 0; x < 20; x++) {
            platform.loaded.add(Long.valueOf(key(x, 0)));
        }

        // 每列依次 demand → release → retire：水位推进到 19，20 列全部计为 retired
        for (int x = 0; x < 20; x++) {
            Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.demand(x, 0).conclusion());
            supply.release(x, 0);
            supply.retire(x, 0);
        }
        ChunkSupply.Snapshot retired = supply.snapshot();
        Assert.assertEquals(20L, retired.retired());
        Assert.assertEquals(0L, retired.ready());
        assertFiveBuckets(retired);

        // 第 0 列在第 1..19 列之前退休：旧的容量 16 记忆表早已把它淘汰。重新登记必须把列从 retired 取回。
        ChunkSupply.Demand again = supply.demand(0, 0);
        Assert.assertEquals(ChunkSupply.Conclusion.READY, again.conclusion());
        ChunkSupply.Snapshot reregistered = supply.snapshot();
        Assert.assertEquals("重登记必须把列从 retired 取回，不得与其它桶重复计数", 19L, reregistered.retired());
        Assert.assertEquals(1L, reregistered.ready());
        assertFiveBuckets(reregistered);

        // 再次释放 + 退休：洞被填回，计数回到 20
        supply.release(0, 0);
        supply.retire(0, 0);
        ChunkSupply.Snapshot closed = supply.snapshot();
        Assert.assertEquals(20L, closed.retired());
        Assert.assertEquals(0L, closed.ready());
        assertFiveBuckets(closed);
    }

    /**
     * <b>水位列本身重登记再退休：退休计数必须回到原值（水位判定是 {@code <=}，不是 {@code <}）。</b>
     *
     * <p>既有"隔很久重登记"用例重登记的是第 0 列，远离水位列；把 {@link ChunkSupply#retire} 的水位判定
     * 从 {@code order <= retiredFrontier} 改成 {@code order < retiredFrontier} 时，水位列本身走不到
     * "填洞"分支，重登记减掉的 1 永远补不回来。五桶和式因 {@code waiting} 是派生量而看不出来
     * （它会顶上来），因此必须直接断言 {@code retired}。</p>
     */
    @Test
    public void frontierColumnRearmRestoresTheRetiredCount() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = new ChunkSupply(platform, 0, 3, 0, 0, new FakeClock());
        platform.loaded.add(Long.valueOf(key(3, 0)));

        // 只退休水位列本身（order 3）：水位推到 3，(frontier, order] 把四列全部计为 retired
        Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.demand(3, 0).conclusion());
        supply.release(3, 0);
        supply.retire(3, 0);
        Assert.assertEquals(4L, supply.snapshot().retired());

        // 重登记水位列本身：列从 retired 取回，retired 减 1
        Assert.assertEquals(ChunkSupply.Conclusion.READY, supply.demand(3, 0).conclusion());
        Assert.assertEquals(3L, supply.snapshot().retired());

        // 再退休：必须回到 4（水位判定必须包含 order == retiredFrontier 这一档）
        supply.release(3, 0);
        supply.retire(3, 0);
        ChunkSupply.Snapshot closed = supply.snapshot();
        Assert.assertEquals("水位列本身的退休必须能被重登记与再退休对账", 4L, closed.retired());
        Assert.assertEquals(0L, closed.ready());
        assertFiveBuckets(closed);
    }

    /**
     * <b>同列 demand → release → demand 不得把 retired 减两次（"未退休洞"去重守卫）。</b>
     *
     * <p>洞是集合，同一列重复登记只应让 {@code retiredCount} 减一次。去掉 {@code unretiredHoles.contains}
     * 守卫后第二次 demand 会再减一次，内部计数变成 -1——它被 {@code snapshot()} 的夹取与 {@code waiting}
     * 重算吸收，五桶和式照样成立，所以必须直接断言内部 {@code retiredCount}。</p>
     */
    @Test
    public void repeatingTheDemandOnARetiredColumnDoesNotDecrementTwice() throws Exception {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = new ChunkSupply(platform, 0, 3, 0, 0, new FakeClock());
        platform.loaded.add(Long.valueOf(key(0, 0)));

        supply.demand(0, 0);
        supply.release(0, 0);
        supply.retire(0, 0);
        Assert.assertEquals(1L, supply.snapshot().retired());

        // 第一次重登记：把列从 retired 取回（记一个未退休洞）
        supply.demand(0, 0);
        Assert.assertEquals(0L, supply.snapshot().retired());
        supply.release(0, 0);

        // 第二次重登记：同一列已在洞里，不得再减一次
        supply.demand(0, 0);
        Assert.assertEquals("同一列的未退休洞只能记一次", 0L, retiredCountOf(supply));
        Assert.assertEquals("公开读数不得因内部负数而被夹成假自洽", 0L, supply.snapshot().retired());
    }

    /** 直接读内部第五桶计数：公开 {@code snapshot()} 会把负数夹成 0，掩盖重复减计。 */
    private static long retiredCountOf(ChunkSupply supply) throws Exception {
        return ((Number) field(supply, "retiredCount").get(supply)).longValue();
    }

    /** 五桶和式只是派生量（waiting 由其余桶减出），只能与"落在具体桶上"的断言一起用。 */
    private static void assertFiveBuckets(ChunkSupply.Snapshot snapshot) {
        Assert.assertEquals("五桶之和必须恒等于总列数", snapshot.total(),
            snapshot.ready() + snapshot.loading() + snapshot.waiting() + snapshot.failed() + snapshot.retired());
        Assert.assertTrue("任何一桶都不可能为负", snapshot.ready() >= 0L && snapshot.loading() >= 0L
            && snapshot.waiting() >= 0L && snapshot.failed() >= 0L && snapshot.retired() >= 0L);
    }

    // ---------- 超时与重试 ----------

    /** 超时必须存在：否则一个卡住的加载会让作业永远停在「正在准备」。 */
    @Test
    public void demandThatWaitsTooLongFailsWithTimeoutAndLeavesTheLoadingBucket() {
        FakePlatform platform = new FakePlatform();
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);
        supply.demand(0, 0);
        supply.demand(1, 0);
        Assert.assertEquals(2L, supply.snapshot().loading());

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

        ChunkSupply.Snapshot snapshot = supply.snapshot();
        Assert.assertEquals("超时的那一列不得继续占着「正在准备」", 0L, snapshot.loading());
        Assert.assertEquals(1L, snapshot.failed());
        Assert.assertEquals(1L, snapshot.ready());
        Assert.assertEquals(62L, snapshot.waiting());
    }

    /** 偶发加载失败要自动重试；重试耗尽才失败，且归因是 READ_FAILED，读数也要跟着换桶。 */
    @Test
    public void transientLoadFailureIsRetriedAndExhaustionMovesTheBucketToFailed() {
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
        Assert.assertEquals(1L, stubbornSupply.snapshot().loading());
        for (int i = 0; i < 5; i++) {
            stubbornSupply.advance(limits(8, 256, TIMEOUT, 2, Long.MAX_VALUE));
        }
        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, failing.conclusion());
        Assert.assertEquals(ChunkSupply.Failure.READ_FAILED, failing.failure());
        Assert.assertEquals("失败之后不得继续占着「正在准备」", 0L, stubbornSupply.snapshot().loading());
        Assert.assertEquals(1L, stubbornSupply.snapshot().failed());
    }

    // ---------- provider 不可用 ----------

    /** provider 不可用时既不能把区块当成可读，也不能让需求永远空转。 */
    @Test
    public void unavailableProviderKeepsNewDemandsPendingAndFailsThemOnAdvance() {
        FakePlatform platform = new FakePlatform();
        platform.providerAvailable = false;
        ChunkSupply supply = supply(platform, new FakeClock());

        ChunkSupply.Demand demand = supply.demand(0, 0);
        Assert.assertEquals(
            "provider 不可用时不得把区块当成可读（该守卫是 null 安全前置条件）",
            ChunkSupply.Conclusion.PENDING, demand.conclusion());

        supply.advance(defaults());
        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, demand.conclusion());
        Assert.assertEquals(ChunkSupply.Failure.PROVIDER_UNAVAILABLE, demand.failure());
    }

    // ---------- 读数 ----------

    /** 每条读数都必须落在具体的桶上，而不是靠「四数之和 == 总数」这条恒等式。 */
    @Test
    public void snapshotReportsEachBucketExplicitly() {
        FakePlatform platform = new FakePlatform();
        platform.loaded.add(Long.valueOf(key(0, 0)));
        ChunkSupply supply = new ChunkSupply(platform, 0, 3, 0, 3, new FakeClock());

        ChunkSupply.Snapshot empty = supply.snapshot();
        Assert.assertEquals(16L, empty.total());
        Assert.assertEquals(0L, empty.ready());
        Assert.assertEquals(0L, empty.loading());
        Assert.assertEquals(0L, empty.failed());
        Assert.assertEquals("尚未表达需求时全部算「未加载」", 16L, empty.waiting());

        supply.demand(0, 0);
        supply.demand(1, 0);
        supply.advance(defaults());

        ChunkSupply.Snapshot progress = supply.snapshot();
        Assert.assertEquals(16L, progress.total());
        Assert.assertEquals("本来就在内存 + 刚准备完", 2L, progress.ready());
        Assert.assertEquals(0L, progress.loading());
        Assert.assertEquals(0L, progress.failed());
        Assert.assertEquals(14L, progress.waiting());
    }

    /**
     * 同一列反复 demand/release 不得让读数漂移。
     *
     * <p>第 77 路 F1 的探针实测：旧实现在第 5 轮就出现 {@code ready=5} 而选区只有 4 列。</p>
     */
    @Test
    public void repeatedDemandAndReleaseDoesNotDriftTheSnapshot() {
        FakePlatform platform = new FakePlatform();
        platform.loaded.add(Long.valueOf(key(0, 0)));
        ChunkSupply supply = new ChunkSupply(platform, 0, 1, 0, 1, new FakeClock());

        ChunkSupply.Demand first = supply.demand(0, 0);
        Assert.assertEquals(ChunkSupply.Conclusion.READY, first.conclusion());
        supply.release(0, 0);
        Assert.assertEquals("同一列只计一次", 1L, supply.snapshot().ready());

        for (int round = 0; round < 4; round++) {
            // demand() 是引用计数语义：读结论要持有返回的 Demand，反复调 demand() 会把它自己钉住
            ChunkSupply.Demand demand = supply.demand(0, 0);
            Assert.assertEquals(
                "释放过的列必须重新确认可用性，不得直接报 READY",
                ChunkSupply.Conclusion.PENDING, demand.conclusion());
            supply.advance(defaults());
            Assert.assertEquals(ChunkSupply.Conclusion.READY, demand.conclusion());
            supply.release(0, 0);

            ChunkSupply.Snapshot snapshot = supply.snapshot();
            Assert.assertEquals(4L, snapshot.total());
            Assert.assertEquals("同一列重复需求不得重复计数", 1L, snapshot.ready());
            Assert.assertEquals(0L, snapshot.loading());
            Assert.assertEquals(0L, snapshot.failed());
            Assert.assertEquals(3L, snapshot.waiting());
        }
    }

    /** 没读出结论就放弃的列必须回到「未轮到」，不能永远占着「正在准备」。 */
    @Test
    public void releasedWithoutConclusionReturnsTheColumnToWaiting() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = supply(platform, new FakeClock());
        supply.demand(0, 0);
        Assert.assertEquals(1L, supply.snapshot().loading());
        Assert.assertEquals(63L, supply.snapshot().waiting());

        supply.release(0, 0);

        ChunkSupply.Snapshot snapshot = supply.snapshot();
        Assert.assertEquals(0L, snapshot.loading());
        Assert.assertEquals(0L, snapshot.ready());
        Assert.assertEquals(64L, snapshot.waiting());
    }

    /**
     * 已经就绪过的列再次失败时，读数必须跟着结论走。
     *
     * <p>第 78 路 F78-1 的阻塞项：任何两趟扫描都会命中这条路径（前一趟读过的列，后一趟回来时又被判定
     * 失败）。旧实现只在「尚未就绪」时给 failed 计数，于是 HUD 会显示「全部就绪」而聊天栏已经在报某个
     * 区块超时——用它算「预计剩余」还会算出 0。</p>
     */
    @Test
    public void aColumnThatFailsAfterBeingReadyLeavesTheReadyBucket() {
        FakePlatform platform = new FakePlatform();
        platform.generated.add(Long.valueOf(key(0, 0)));
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);

        supply.demand(0, 0);
        supply.advance(defaults());
        supply.release(0, 0);
        Assert.assertEquals(1L, supply.snapshot().ready());

        // 第二趟又需要这一列，而这次它没能按时准备好
        ChunkSupply.Demand again = supply.demand(0, 0);
        clock.now += TIMEOUT;
        supply.advance(defaults());

        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, again.conclusion());
        Assert.assertEquals(ChunkSupply.Failure.TIMEOUT, again.failure());
        ChunkSupply.Snapshot snapshot = supply.snapshot();
        Assert.assertEquals("失败的那一列必须离开「已就绪」桶", 0L, snapshot.ready());
        Assert.assertEquals(1L, snapshot.failed());
        Assert.assertEquals(0L, snapshot.loading());
        Assert.assertEquals(63L, snapshot.waiting());
    }

    /** 失败原因必须跟着坐标一起记住：重登记时改写成别的码会给玩家错误的排查方向（第 78 路 F78-2）。 */
    @Test
    public void aFailedColumnRemembersWhyItFailed() {
        FakePlatform platform = new FakePlatform();
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);

        supply.demand(0, 0);
        clock.now += TIMEOUT;
        supply.advance(defaults());
        Assert.assertEquals(ChunkSupply.Failure.TIMEOUT, supply.firstFailure().failure());
        supply.release(0, 0);

        ChunkSupply.Demand again = supply.demand(0, 0);
        Assert.assertEquals(ChunkSupply.Conclusion.FAILED, again.conclusion());
        Assert.assertEquals("重登记必须沿用真实原因，不得改写成 READ_FAILED",
            ChunkSupply.Failure.TIMEOUT, again.failure());
    }

    /**
     * <b>同一列跑两轮「就绪 → 失败」时，读数仍然自洽</b>——第 79 路 F79-1 的阻塞项。
     *
     * <p>触发序列（独立审查深度 8 有向穷举 65536 条里命中的唯一一条，最短形式 {@code DARDTRDT}）：
     * 一列先就绪、释放、再登记、失败、释放、再登记、再失败。旧实现下第 8 步读出
     * {@code ready=-1, failed=2, total=1}——<b>ready 变成负数</b>，四类之和 ≠ 总数，而
     * {@code snapshot()} 的 WARN 判据（只看 {@code undecided < 0}）恰好一次都不触发。</p>
     *
     * <p>根因不是「减错了桶」，而是<b>结算表有两张</b>：{@code release()} 把就绪过的列放进
     * settledReady，第二趟失败时 READY → FAILED 迁移只改了 Demand 的桶，key 仍留在 settledReady 里，
     * 于是重登记时命中错误的那张表——已经计过一次的列被当成「还没计过」，再减一次就成负数。
     * 修法是合并成一张 {@code settled} 表（一列只有一个桶是结构保证），失败结论优先。</p>
     *
     * <p><b>为什么必须单列一条用例</b>：全仓 661 例原本一条都抓不到它——M19（删掉迁移）被现有用例杀死，
     * 但「两轮都失败」这条路径没有任何用例走过。</p>
     */
    @Test
    public void aSecondFailureOnTheSameColumnKeepsTheReadoutConsistent() {
        FakePlatform platform = new FakePlatform();
        platform.generated.add(Long.valueOf(key(0, 0)));
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);

        // 第一轮：就绪
        supply.demand(0, 0);
        supply.advance(defaults());
        supply.release(0, 0);
        Assert.assertEquals(1L, supply.snapshot().ready());

        // 第二轮：这一列没能按时准备好
        supply.demand(0, 0);
        clock.now += TIMEOUT;
        supply.advance(defaults());
        supply.release(0, 0);
        Assert.assertEquals(0L, supply.snapshot().ready());
        Assert.assertEquals(1L, supply.snapshot().failed());

        // 第三轮：再登记、再失败——旧实现就是在这里把 ready 减成负数的
        ChunkSupply.Demand third = supply.demand(0, 0);
        Assert.assertEquals("已判定给不出来的列，重登记必须当场沿用同一个结论",
            ChunkSupply.Conclusion.FAILED, third.conclusion());
        Assert.assertEquals("重登记必须沿用真实原因", ChunkSupply.Failure.TIMEOUT, third.failure());

        ChunkSupply.Snapshot snapshot = supply.snapshot();
        Assert.assertEquals("每一列只属于一个桶，任何一项都不可能为负：ready", 0L, snapshot.ready());
        Assert.assertEquals("每一列只属于一个桶，任何一项都不可能为负：loading", 0L, snapshot.loading());
        Assert.assertEquals("失败列数不得随「失败次数」累加——这一列只失败过一次",
            1L, snapshot.failed());
        Assert.assertEquals("四类读数之和必须恒等于总列数",
            snapshot.total(), snapshot.ready() + snapshot.loading() + snapshot.waiting() + snapshot.failed());
    }

    /**
     * 同一列被两趟扫描读到（释放后重新需求、再次就绪）时，「已加载」不得重复计数。
     *
     * <p>这是 F79-1 同一根因的<b>另一半</b>：Y 层回访会让同一区块列被访问多次（真实作业实测
     * {@code loadCalls} 是列数的两倍），而读数口径是「每列最多计一次」。上一条用例走的是「第二趟失败」
     * 那条分支，这条走「第二趟又成功」——两条分支都由 {@code settled} 表回答「这一列计过没有」，
     * 合并成一张表之后两者不可能给出互相矛盾的答案。</p>
     */
    @Test
    public void aColumnReadTwiceIsCountedReadyOnlyOnce() {
        FakePlatform platform = new FakePlatform();
        platform.generated.add(Long.valueOf(key(0, 0)));
        FakeClock clock = new FakeClock();
        ChunkSupply supply = supply(platform, clock);

        supply.demand(0, 0);
        supply.advance(defaults());
        supply.release(0, 0);

        ChunkSupply.Demand again = supply.demand(0, 0);
        Assert.assertEquals("释放过的列不得直接报 READY（它的待卸载标记还挂着）",
            ChunkSupply.Conclusion.PENDING, again.conclusion());
        supply.advance(defaults());
        Assert.assertEquals(ChunkSupply.Conclusion.READY, again.conclusion());

        ChunkSupply.Snapshot snapshot = supply.snapshot();
        Assert.assertEquals("同一列读两趟，「已加载」仍然只算一次", 1L, snapshot.ready());
        Assert.assertEquals("第二趟不得把这一列算成别的桶", 0L, snapshot.failed());
        Assert.assertEquals("四类读数之和必须恒等于总列数",
            snapshot.total(), snapshot.ready() + snapshot.loading() + snapshot.waiting() + snapshot.failed());
    }

    /**
     * 记账自检判据必须<b>逐项判负</b>，而不是只看「未轮到」为负。
     *
     * <p>第 79 路 F79-1 的阻塞项留下的正是这个缺口：{@code readyCount} 被多减成 -1 时，
     * {@code undecided = total - ready - loading - failed} 恰好仍是 0，于是那条保险一次都没响，
     * 负数一路画到 HUD 上（玩家会看到「已加载 -1 / 共 1 区块列」）。第 80 路 M12 实测：把判据改回
     * 「只判 undecided < 0」，全仓 680 例零反应——所以这条判据本身需要用例，而不能只靠状态机触发
     * （F79-1 修好之后状态机已经产不出负计数：有向穷举 530 万条 + 随机 20 万步均 0 命中）。</p>
     */
    @Test
    public void bookkeepingCheckFlagsEveryNegativeCounter() {
        Assert.assertTrue("全部非负才算一致", ChunkSupply.bookkeepingIsConsistent(1L, 2L, 3L, 4L, 5L));
        Assert.assertTrue("全零也一致", ChunkSupply.bookkeepingIsConsistent(0L, 0L, 0L, 0L, 0L));

        Assert.assertFalse("已就绪桶为负必须被抓住（这正是 F79-1 的形态：undecided 恰为 0）",
            ChunkSupply.bookkeepingIsConsistent(-1L, 0L, 2L, 0L, 0L));
        Assert.assertFalse("正在准备桶为负必须被抓住",
            ChunkSupply.bookkeepingIsConsistent(0L, -1L, 0L, 0L, 1L));
        Assert.assertFalse("失败桶为负必须被抓住",
            ChunkSupply.bookkeepingIsConsistent(0L, 0L, -1L, 0L, 1L));
        Assert.assertFalse("退休桶为负必须被抓住（2B 新增第五桶同样逐项判非负）",
            ChunkSupply.bookkeepingIsConsistent(0L, 0L, 0L, -1L, 1L));
        Assert.assertFalse("未轮到为负必须被抓住",
            ChunkSupply.bookkeepingIsConsistent(1L, 1L, 1L, 0L, -1L));
    }

    /**
     * 记账出错时快照必须把负数夹到 0，<b>且和式仍成立</b>。
     *
     * <p>两个断言缺一不可。第 81 路 F81-3 实测：只夹取、不重算派生量的话，注入 {@code readyCount = -1}
     * 会让「各桶之和 == total」破掉（旧式得 64、逐项夹得 65）——而那条和式是 {@link ChunkSupply.Snapshot}
     * 自己承诺的口径。</p>
     *
     * <p><b>三项都要注入</b>：只注入 ready 时，「只夹 ready 一项」的变异也能存活（第 81 路 M5 实测），
     * 所以逐项各来一遍。</p>
     */
    @Test
    public void snapshotClampsEveryNegativeCounterAndKeepsTheSum() throws Exception {
        for (String field : new String[] { "readyCount", "loadingCount", "failedCount", "retiredCount" }) {
            ChunkSupply supply = supply(new FakePlatform(), new FakeClock());
            long total = supply.snapshot().total();

            // 反射注入一个坏计数：状态机已经产不出负数（F79-1 修好之后穷举 0 命中），
            // 而「夹取」这条兜底必须能被独立验证——它守的是玩家眼前那一行读数。
            java.lang.reflect.Field counter = ChunkSupply.class.getDeclaredField(field);
            counter.setAccessible(true);
            counter.setLong(supply, -1L);

            ChunkSupply.Snapshot snapshot = supply.snapshot();
            Assert.assertTrue(field + " 为负时必须夹到非负", snapshot.ready() >= 0L
                && snapshot.loading() >= 0L && snapshot.waiting() >= 0L && snapshot.failed() >= 0L
                && snapshot.retired() >= 0L);
            Assert.assertEquals("夹取之后和式仍必须等于总列数（" + field + " 为负）",
                total, snapshot.ready() + snapshot.loading() + snapshot.waiting() + snapshot.failed()
                    + snapshot.retired());
        }
    }

    /**
     * 记账不一致必须<b>留痕</b>，不能只是悄悄夹掉。
     *
     * <p>第 81 路 F81-4 实测：把 {@code snapshot()} 里那句 {@code LOG.warn} 删掉，682 例全绿——
     * 判据本身有防线（上一条用例），但「出错要能被发现」这条承诺没有。而它正是第 77 路 F1 的原始诉求：
     * 当时的 {@code undecided < 0 ? 0} 就是被静默吞掉的。</p>
     */
    @Test
    public void inconsistentBookkeepingLeavesAWarningInTheLog() throws Exception {
        ChunkSupply supply = supply(new FakePlatform(), new FakeClock());
        java.lang.reflect.Field ready = ChunkSupply.class.getDeclaredField("readyCount");
        ready.setAccessible(true);
        ready.setLong(supply, -1L);

        CapturedWarnings warnings = CapturedWarnings.attach();
        try {
            supply.snapshot();
        } finally {
            warnings.detach();
        }

        Assert.assertEquals("记账不一致必须恰好留一条 WARN", 1, warnings.messages.size());
        Assert.assertTrue("WARN 必须报出四个计数，便于定位：" + warnings.messages,
            warnings.messages.get(0).contains("bookkeeping is inconsistent"));
    }

    /**
     * 抓 {@code qz_architect} 这一个 logger 的 WARN 消息（log4j2，本仓日志实现）。
     *
     * <p>只挂一个内存 Appender 并在 finally 里摘掉：logger 是进程级单例，夹具必须自己保证不污染
     * 其它用例（本类其余用例不读日志，但失败时 JUnit 的输出仍应正常）。</p>
     */
    private static final class CapturedWarnings extends org.apache.logging.log4j.core.appender.AbstractAppender {

        private final List<String> messages = new ArrayList<String>();

        private CapturedWarnings() {
            super("qz-test-capture", null, null);
        }

        @Override
        public void append(org.apache.logging.log4j.core.LogEvent event) {
            messages.add(event.getMessage().getFormattedMessage());
        }

        private static CapturedWarnings attach() {
            CapturedWarnings appender = new CapturedWarnings();
            appender.start();
            coreLogger().addAppender(appender);
            return appender;
        }

        private void detach() {
            coreLogger().removeAppender(this);
            stop();
        }

        private static org.apache.logging.log4j.core.Logger coreLogger() {
            return (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager
                .getLogger(club.heiqi.qz_architect.QzArchitect.MODID);
        }
    }

    /** 选区尺寸按区块列数算，且不受推进进度影响（巨构要能在开始前就告诉玩家总数）。 */
    @Test
    public void selectionSizeIsCountedInChunkColumns() {
        FakePlatform platform = new FakePlatform();
        ChunkSupply supply = new ChunkSupply(platform, -2, 2, 10, 13, new FakeClock());
        Assert.assertEquals(5L * 4L, supply.totalChunks());
        Assert.assertEquals(5L * 4L, supply.snapshot().waiting());
    }

    /** 选区外的需求必须当场拒绝：否则「四类之和 == 总列数」这条口径会当场失去意义。 */
    @Test(expected = IllegalArgumentException.class)
    public void demandOutsideTheSelectionIsRejected() {
        ChunkSupply supply = new ChunkSupply(new FakePlatform(), 0, 1, 0, 1, new FakeClock());
        supply.demand(2, 0);
    }
}
