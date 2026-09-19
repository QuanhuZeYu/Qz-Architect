package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

import club.heiqi.qz_architect.QzArchitect;

/**
 * 区块供给层：只回答一件事——<b>「我要读这个区块，它现在能不能读？不能的话你在为它做什么？什么时候有结论？」</b>
 *
 * <p><b>职责边界</b>（设计稿 §四.1）：本类不读方块、不切片、不决定推进节奏、不决定作业结局。它把
 * 「这个区块现在能不能读」做成一个可查询、可归因、有界的状态机，好让创建侧（捕获）与放置侧（写入）
 * 共用同一份语义（用户 2026-09-19 裁定 ②）。</p>
 *
 * <p><b>为什么区块可用性值得单独一层</b>：1.7.10 的 {@code ChunkProviderServer.loadChunk} 是同步阻塞的
 * ——已生成则读盘，未生成则当场生成并级联生成邻居。实机那次 501×93×501 捕获跨 961 个区块列、视距只有 12，
 * 旧实现「进编码阶段之前预扫全选区，任一区块不在内存就整次失败」，于是必然失败。把这件事交给一层状态机
 * 之后，缺区块不再是失败，而是「还没轮到」；真正需要失败时（卡住、读盘坏、超预算）又能说清是哪一块、为什么。</p>
 *
 * <p><b>推进契约</b>：调用方每 server tick 调一次 {@link #advance(ChunkSupplyLimits)}。任何
 * {@link Conclusion#PENDING} 的需求都只意味着「让出本 tick」，不意味着失败——失败是
 * {@link Conclusion#FAILED} 加上 {@link Demand#failure()} 里那个具体原因。</p>
 *
 * <p><b>读数口径</b>（{@link Snapshot}）：四类之和恒等于总数，且<b>全部是增量维护</b>的，不做全选区扫描。
 * 选区在「不设尺寸上限」的口径下可以有几百万个区块列，逐块探测会把读数本身变成负载；而玩家真正要看的
 * 是「这次捕获推进到什么程度」，不是「这个世界内存里有多少区块」。</p>
 *
 * <p><b>不污染纪律</b>：只有本作业真正触发过加载的区块才会在释放时被标记卸载；世界原本就加载的区块
 * 一概不碰（{@link Demand#ours}）。</p>
 */
public final class ChunkSupply {

    /** 单个区块需求的结论。 */
    public enum Conclusion {

        /** 现在就能读：要么它本来就在内存里，要么本作业刚把它准备好。 */
        READY,

        /** 还没轮到或正在准备：调用方应当让出本 tick，<b>不是</b>失败。 */
        PENDING,

        /** 有结论了：这个区块给不出来。调用方按 {@link Demand#failure()} 归因并收口。 */
        FAILED
    }

    /**
     * 需求失败的原因（供给层语义）。
     *
     * <p>映射到协议状态码是创建侧的事（批次 157）：这一层只说清「为什么」，不替协议决定分成几个码。</p>
     */
    public enum Failure {

        /** 区块提供者不可用（世界正在卸载 / 维度切换）。 */
        PROVIDER_UNAVAILABLE,

        /** 加载或生成反复不成（抛异常，或调用返回后仍不可读），重试次数已耗尽。 */
        READ_FAILED,

        /** 从提出需求起已经超过 {@code chunkLoadTimeoutMillis} 仍未就绪。 */
        TIMEOUT,

        /** 本次捕获新生成的区块数已达到 {@code maxGeneratedChunks}（裁定 ① 的「限额」）。 */
        BUDGET_EXCEEDED
    }

    /** 选区读数：玩家可见的供给进度，四类之和恒等于 {@link #total()}。 */
    public static final class Snapshot {

        private final long total;
        private final int ready;
        private final int loading;
        private final int waiting;
        private final int failed;

        private Snapshot(long total, int ready, int loading, int waiting, int failed) {
            this.total = total;
            this.ready = ready;
            this.loading = loading;
            this.waiting = waiting;
            this.failed = failed;
        }

        /** @return 本次捕获需要触碰的区块列总数（选区尺寸算出，与推进进度无关） */
        public long total() {
            return total;
        }

        /** @return 已经可读的区块列数（「加载数量」） */
        public int ready() {
            return ready;
        }

        /** @return 已经登记、正在准备的区块列数（「正在加载数量」，含排队、加载与生成） */
        public int loading() {
            return loading;
        }

        /** @return 还没轮到的区块列数（「未加载数量」，含尚未表达需求的与尚未扫描到的） */
        public int waiting() {
            return waiting;
        }

        /** @return 已判定给不出来的区块列数 */
        public int failed() {
            return failed;
        }

        @Override
        public String toString() {
            return "ChunkSupplySnapshot[total=" + total + ", ready=" + ready + ", loading=" + loading
                + ", waiting=" + waiting + ", failed=" + failed + "]";
        }
    }

    /**
     * 一条区块需求：一个区块列（16 个垂直 CubicCell 共用）一份，按坐标去重并计数。
     *
     * <p>引用计数决定「什么时候可以释放」：该列不再被任何后续 cell 需要时才允许标记卸载。</p>
     */
    public static final class Demand {

        private final int chunkX;
        private final int chunkZ;
        private final long requestedAt;

        private Conclusion conclusion = Conclusion.PENDING;
        private Failure failure;
        private int references;
        private int attempts;
        /** 本作业为它发起过加载（决定释放时是否标记卸载）；世界原本加载的区块保持 false。 */
        private boolean ours;

        private Demand(int chunkX, int chunkZ, long requestedAt) {
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.requestedAt = requestedAt;
        }

        public int chunkX() {
            return chunkX;
        }

        public int chunkZ() {
            return chunkZ;
        }

        public Conclusion conclusion() {
            return conclusion;
        }

        /** @return 失败原因；未失败时为 null */
        public Failure failure() {
            return failure;
        }

        /** @return 当前引用计数（还有多少个 cell 需要这个区块列） */
        public int references() {
            return references;
        }

        @Override
        public String toString() {
            return "ChunkDemand[x=" + chunkX + ", z=" + chunkZ + ", conclusion=" + conclusion
                + ", failure=" + failure + ", refs=" + references + "]";
        }
    }

    private final ChunkSupplyPlatform platform;
    private final LongSupplier clock;
    /** 选区（区块坐标，闭区间）：只用于算读数总数，供给本身是按需的。 */
    private final long total;
    private final Map<Long, Demand> demands = new LinkedHashMap<Long, Demand>();

    private int readyCount;
    private int loadingCount;
    private int failedCount;
    /** 本作业逻辑持有的「自己加载的」区块数（释放即减，不等原版真的卸掉）。 */
    private int heldCount;
    /** 本次捕获真正触发过生成的区块数（对齐 {@code maxGeneratedChunks}）。 */
    private long generatedCount;
    /** 首个失败的需求：作业收口时要报「哪一块、为什么」，此处保留归因直到供给层被丢弃。 */
    private Demand firstFailure;

    /**
     * @param platform 平台端口（唯一的 MC 触点）
     * @param minChunkX 选区最小区块 X（含）
     * @param maxChunkX 选区最大区块 X（含）
     * @param minChunkZ 选区最小区块 Z（含）
     * @param maxChunkZ 选区最大区块 Z（含）
     * @param clock 毫秒时钟（可注入：超时判定要能在用例里被推动）
     */
    public ChunkSupply(
        ChunkSupplyPlatform platform,
        int minChunkX,
        int maxChunkX,
        int minChunkZ,
        int maxChunkZ,
        LongSupplier clock) {
        this.platform = platform;
        this.clock = clock;
        long columns = (long) maxChunkX - (long) minChunkX + 1L;
        long rows = (long) maxChunkZ - (long) minChunkZ + 1L;
        // 世界边界可达 ±30M 格 ⇒ 两个轴都可能到 375 万列，乘积会溢出 int，所以总数按 long 算
        this.total = columns <= 0L || rows <= 0L ? 0L : columns * rows;
    }

    /**
     * 表达一次需求（幂等：同一区块重复调用只增加引用计数）。
     *
     * <p>需求不改变供给节奏：它只是登记「这一列我要用」。真正发起加载是
     * {@link #advance(ChunkSupplyLimits)} 的事，两者分开才能让作业按 cell 顺序按需触碰区块，
     * 而不是一次性把整个选区都要下来（那样驻留会等于选区大小，「有界性」当场失效）。</p>
     *
     * @return 该区块列的当前结论（可能当场就是 READY——它本来就在内存里）
     */
    public Demand demand(int chunkX, int chunkZ) {
        long key = keyOf(chunkX, chunkZ);
        Demand existing = demands.get(key);
        if (existing != null) {
            existing.references++;
            return existing;
        }
        Demand created = new Demand(chunkX, chunkZ, clock.getAsLong());
        created.references = 1;
        demands.put(key, created);
        if (platform.providerAvailable() && platform.loaded(chunkX, chunkZ)) {
            // 本来就在内存里：当场给结论，而且这份可用性不是本作业挣来的——释放时不得标记卸载
            created.conclusion = Conclusion.READY;
            readyCount++;
        } else {
            loadingCount++;
        }
        return created;
    }

    /**
     * 撤销一次需求（引用计数减一）。归零时：本作业加载过的区块标记卸载，世界原本加载的一概不碰。
     *
     * <p>标记只是标记——原版每 tick 的 {@code unloadQueuedChunks} 才真的卸，且 spawn 128 格内不会被卸。
     * 所以持有限额按逻辑记账（{@code heldCount}）而不是按内存实测判定，否则被 spawn 保护住的区块会让作业
     * 永远等不到配额。</p>
     */
    public void release(int chunkX, int chunkZ) {
        long key = keyOf(chunkX, chunkZ);
        Demand demand = demands.get(key);
        if (demand == null) {
            return;
        }
        demand.references--;
        if (demand.references > 0) {
            return;
        }
        if (demand.ours) {
            platform.markUnload(chunkX, chunkZ);
            demand.ours = false;
            heldCount--;
        }
        if (demand.conclusion == Conclusion.PENDING) {
            loadingCount--;
        }
        if (demand.conclusion != Conclusion.FAILED) {
            demands.remove(key);
        }
        // 失败的需求留在表里：作业收口时要靠它报出「哪一块、为什么」，此时删掉归因就没了
    }

    /**
     * 按限额推进一轮（调用方每 server tick 调一次）。
     *
     * <p>三类结果泾渭分明：<b>就绪</b>（结论 READY）、<b>让出</b>（仍是 PENDING，本 tick 不做更多）、
     * <b>失败</b>（结论 FAILED 带原因）。超时先于推进判定，否则一个卡住的需求会把整次捕获永远挂在
     * 「正在准备」，而玩家什么也看不到。</p>
     */
    public void advance(ChunkSupplyLimits limits) {
        if (!platform.providerAvailable()) {
            failEveryPending(Failure.PROVIDER_UNAVAILABLE);
            return;
        }
        long now = clock.getAsLong();
        for (Demand demand : demands.values()) {
            if (demand.conclusion == Conclusion.PENDING
                && now - demand.requestedAt >= limits.chunkLoadTimeoutMillis()) {
                fail(demand, Failure.TIMEOUT);
            }
        }
        int budget = limits.chunksPerTick();
        for (Demand demand : demands.values()) {
            if (demand.conclusion != Conclusion.PENDING) {
                continue;
            }
            if (budget <= 0 || heldCount >= limits.maxResidentChunks()) {
                // 本 tick 到此为止：剩下的留到下一 tick，既不是失败也不是空转
                return;
            }
            advanceOne(demand, limits);
            budget--;
        }
    }

    private void advanceOne(Demand demand, ChunkSupplyLimits limits) {
        int chunkX = demand.chunkX;
        int chunkZ = demand.chunkZ;
        if (platform.loaded(chunkX, chunkZ)) {
            markReady(demand);
            return;
        }
        boolean alreadyGenerated = platform.generated(chunkX, chunkZ);
        if (!alreadyGenerated && generatedCount >= limits.maxGeneratedChunks()) {
            // 裁定 ① 的「限额」：允许生成，但不允许无上限地生成
            fail(demand, Failure.BUDGET_EXCEEDED);
            return;
        }
        try {
            platform.load(chunkX, chunkZ);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Could not prepare chunk ({}, {}) for blueprint work", chunkX, chunkZ, failure);
            retryOrFail(demand, limits);
            return;
        }
        if (!alreadyGenerated) {
            generatedCount++;
        }
        if (platform.loaded(chunkX, chunkZ)) {
            // 只有真正由本作业加载出来的区块才归我们卸载
            demand.ours = true;
            heldCount++;
            markReady(demand);
            return;
        }
        // 调用返回了但区块仍不可读：1.7.10 的 loadChunk 在区块提供者被换掉时可能给出空区块
        retryOrFail(demand, limits);
    }

    private void retryOrFail(Demand demand, ChunkSupplyLimits limits) {
        demand.attempts++;
        if (demand.attempts > limits.chunkLoadRetries()) {
            fail(demand, Failure.READ_FAILED);
        }
    }

    private void markReady(Demand demand) {
        demand.conclusion = Conclusion.READY;
        loadingCount--;
        readyCount++;
    }

    private void fail(Demand demand, Failure failure) {
        demand.conclusion = Conclusion.FAILED;
        demand.failure = failure;
        loadingCount--;
        failedCount++;
        if (firstFailure == null) {
            firstFailure = demand;
        }
        QzArchitect.LOG.warn(
            "Chunk ({}, {}) could not be prepared for blueprint work: {}", demand.chunkX, demand.chunkZ, failure);
    }

    private void failEveryPending(Failure failure) {
        // 迭代中 fail() 只改需求自身的字段、不动表结构，所以直接遍历是安全的
        for (Iterator<Demand> iterator = demands.values().iterator(); iterator.hasNext();) {
            Demand demand = iterator.next();
            if (demand.conclusion == Conclusion.PENDING) {
                fail(demand, failure);
            }
        }
    }

    /** @return 选区读数快照（玩家可见的供给进度） */
    public Snapshot snapshot() {
        long undecided = total - readyCount - loadingCount - failedCount;
        return new Snapshot(total, readyCount, loadingCount, undecided < 0L ? 0 : (int) undecided, failedCount);
    }

    /** @return 首个失败的需求（含位置与原因）；尚未出现失败时为 null */
    public Demand firstFailure() {
        return firstFailure;
    }

    /** @return 本作业逻辑持有的「自己加载的」区块数（观测与用例断言用） */
    public int heldChunks() {
        return heldCount;
    }

    /** @return 本次捕获真正触发过生成的区块数 */
    public long generatedChunks() {
        return generatedCount;
    }

    /** @return 当前驻留区块数（转发平台观测；不参与限额判定，见 {@link #release}） */
    public int residentChunks() {
        return platform.providerAvailable() ? platform.residentChunks() : 0;
    }

    /** @return 选区内的区块列总数（与推进进度无关） */
    public long totalChunks() {
        return total;
    }

    private static long keyOf(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }
}
