package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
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
 * <h3>两套彼此独立的语义（第 77 路 F1 的修复要点）</h3>
 *
 * <p>「这一列现在能不能读」（{@link Demand#conclusion()}，面向作业）与「玩家看到这次捕获推进到哪了」
 * （{@link Snapshot}，面向 HUD）<b>不是同一件事</b>，混成一个字段就会同时失真：释放过的列明明已经读过
 * （读数应当保持「已就绪」），但它随时可能被原版卸掉（可用性必须回到「待准备」）。所以：</p>
 * <ul>
 *   <li>{@link Demand#conclusion()} 是<b>当下可用性</b>，会随释放回退到 PENDING；</li>
 *   <li>读数桶 {@code Bucket} 是<b>单调进度</b>，一旦进入 READY / FAILED 就再也不回退，且每个区块列
 *       最多计一次。</li>
 * </ul>
 *
 * <h3>推进契约</h3>
 *
 * <p>调用方每 server tick 调一次 {@link #advance(ChunkSupplyLimits)}。任何 {@link Conclusion#PENDING}
 * 的需求都只意味着「让出本 tick」，不意味着失败——失败是 {@link Conclusion#FAILED} 加上
 * {@link Demand#failure()} 里那个具体原因。</p>
 *
 * <h3>需求索引与推进成本</h3>
 *
 * <p>{@code active} 按坐标保存仍被引用的需求；{@code pending} 只索引其中 PENDING 的同一批对象，
 * 按登记顺序推进，不复制结论或计数桶。READY 足迹即使一直驻留，也不参与每 tick 遍历。
 * 已释放的列只往 {@code settled} 留结算结论，保证每列只计一次；{@link #snapshot} 直接读计数桶。
 * 因而推进代价只与当前 PENDING 数相关，读数为常数时间；索引随终态与最终释放移除。</p>
 *
 * <p>2B 的 BUILD 逐列走 {@link #retire(int, int)} 把已完成列从 {@code settled} 真正遗忘，
 * 因此 {@code settled} 的条目数与已处理总列数无关（只与活动窗口同阶）；被退休的列落进第五类
 * 读数桶 {@code retired}，让「各桶之和 == 选区列数」这条自承诺口径继续成立。</p>
 *
 * <h3>不污染纪律</h3>
 *
 * <p>只有本作业真正触发过加载的区块（{@link Demand#ours}）才会在释放时被标记卸载；世界原本就加载的
 * 区块一概不碰。释放后再次需要同一列时，走的是 {@code platform.load()} 那条路——原版 {@code loadChunk}
 * 的第一件事就是把它从 {@code chunksToUnload} 里摘掉，所以「已释放」的列不会带着待卸载标记被报成
 * READY（第 77 路 F1 的第 2 条）。</p>
 */
public final class ChunkSupply {

    /** 单个区块需求的结论（<b>当下可用性</b>，会随释放回退）。 */
    public enum Conclusion {

        /** 现在就能读。 */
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

        /** 区块提供者不可用。<b>契约防御分支</b>：经仓内唯一实现（{@code MinecraftChunkSupplyPlatform}）在已核源码里不可达（第 77 路 F8）。 */
        PROVIDER_UNAVAILABLE,

        /**
         * 加载或生成反复不成：生成期抛异常，或 {@code load()} 返回后区块仍不可读（例如空区块）。
         *
         * <p><b>不含「读盘 IO 异常」</b>：1.7.10 的 {@code ChunkProviderServer.safeLoadChunk} 把异常
         * catch 成 null，随后 {@code originalLoadChunk} 转而走 {@code provideChunk} 当场生成——读盘
         * 异常根本到不了本层（第 77 路 F4，机制与后果登记在 {@code MinecraftChunkSupplyPlatform}）。</p>
         */
        READ_FAILED,

        /** 从提出需求起已经超过 {@code chunkLoadTimeoutMillis} 仍未就绪。 */
        TIMEOUT,

        /** 本次捕获新生成的区块数已达到 {@code maxGeneratedChunks}（裁定 ① 的「限额」）。 */
        BUDGET_EXCEEDED
    }

    /**
     * 需求在读数里的归属桶。
     *
     * <p><b>每个区块列在任一时刻只属于一个桶，且只在「失败」时允许从 READY 迁到 FAILED</b>：
     * 一条列已经就绪过、后来又被判定给不出来时，读数必须跟着结论走——否则 HUD 会显示「全部就绪」
     * 而捕获其实已经失败（第 78 路 F78-1）。除这一次迁移外，桶只前进不回退，所以「读过的列不退数」
     * 这条单调性仍然成立。</p>
     */
    private enum Bucket {
        PENDING,
        READY,
        FAILED
    }

    /**
     * 一列离开活动表时留下的结算结论：它落在哪个桶、失败时为什么。
     *
     * <p>原因必须一起记住（第 78 路 F78-2）：重登记时改写原因会给玩家错误的排查方向——TIMEOUT 的修法是
     * 「重试并查服务端日志」，BUDGET_EXCEEDED 的修法是「让服主调大 maxGeneratedChunks」，两者完全不同。</p>
     */
    private static final class Settlement {

        private final Bucket bucket;
        /** 仅 FAILED 桶有值。 */
        private final Failure failure;

        private Settlement(Bucket bucket, Failure failure) {
            this.bucket = bucket;
            this.failure = failure;
        }
    }

    /**
     * 选区读数：玩家可见的供给进度，五类之和恒等于 {@link #total()}。
     *
     * <p><b>{@code retired} 只服务放置侧有界性（2B §3.4 / Q23）</b>：BUILD 的活动窗口逐列
     * {@link #retire(int, int)} 时把该列从 {@code settled} 真正遗忘，读数上落进这一桶，使
     * 「各桶之和 == 选区列数」这条自承诺口径仍然成立。捕获侧的 {@code ServerBlueprintCaptureManager}
     * 从不调用 {@code retire}，所以它看到的 {@code retired} 恒为 0——<b>不得把它当作"已完成"读</b>，
     * 也不上 capture HUD 文案（Q23）。</p>
     *
     * <p><b>这条恒等式有一个例外，如实登记</b>：四个正项（ready / loading / failed / retired）之和超过
     * {@code total} 时，{@code waiting} 被 {@code max(0, …)} 压到 0，和式随之破掉（第 82 路 F82-4
     * 实测：{@code total=1, ready=2} ⇒ 和 = 2）。那是记账已经错到无法自洽的形态——此时既不满足恒等式、
     * 也不满足「任何一项非负」之外的任何口径，函数能做的只有夹到非负并留 WARN。
     * <b>它不是"不可达"的</b>：2B 的 retire 记账缺陷就真的走到了这里——20×3 选区（{@code total=60}）
     * 上内部五项为 {@code ready=40, loading=0, failed=0, retired=60, undecided=-2}（派生量
     * {@code undecided = total - ready - loading - failed - retired} 为负）；<b>为负的是内部
     * {@code undecided}，公开的 {@code waiting()} 已被 {@code max(0, …)} 夹成 0</b>，所以当时
     * {@code snapshot()} 报的是 {@code ready=40, loading=0, waiting=0, failed=0, retired=60}
     * （四个正项之和 100 > total 60，和式已破）。水位模型修好之后该缺陷不再存在，但这条夹取与 WARN 作为
     * "记账坏了也要看得见"的最后一道防线保留，不声称不可达。</p>
     *
     * <p>全部按 long 计：世界边界可达 ±30M 格 ⇒ 选区最多 ~375 万 × ~375 万列，int 装不下（第 77 路 F7）。</p>
     */
    public static final class Snapshot {

        private final long total;
        private final long ready;
        private final long loading;
        private final long waiting;
        private final long failed;
        private final long retired;

        private Snapshot(long total, long ready, long loading, long waiting, long failed, long retired) {
            this.total = total;
            this.ready = ready;
            this.loading = loading;
            this.waiting = waiting;
            this.failed = failed;
            this.retired = retired;
        }

        /** @return 本次作业需要触碰的区块列总数（选区尺寸算出，与推进进度无关） */
        public long total() {
            return total;
        }

        /** @return 已经可读过的区块列数（「加载数量」；含已释放的；退休会把它搬进 {@link #retired()}） */
        public long ready() {
            return ready;
        }

        /** @return 已经登记、正在准备的区块列数（「正在加载数量」，含排队、加载与生成） */
        public long loading() {
            return loading;
        }

        /** @return 还没轮到的区块列数（「未加载数量」） */
        public long waiting() {
            return waiting;
        }

        /** @return 已判定给不出来的区块列数 */
        public long failed() {
            return failed;
        }

        /**
         * @return 列序已越过退休水位、且当前未被重新登记的区块列数（只服务放置侧有界性；
         *         捕获侧恒为 0，见类注释与 Q23）。
         *
         *         <p><b>它不等于"结算结论被真正遗忘的列数"</b>（订正）：{@link #retire(int, int)} 把
         *         {@code (retiredFrontier, order]} 整段计入本桶，其中包含<b>从未被触碰</b>的列（内容全不
         *         支持、因而没有自己的段）与水位推进时已结算的列；重登记会把该列从本桶取回。它只被判据
         *         与测试消费，不上 capture HUD。</p>
         */
        public long retired() {
            return retired;
        }

        @Override
        public String toString() {
            return "ChunkSupplySnapshot[total=" + total + ", ready=" + ready + ", loading=" + loading
                + ", waiting=" + waiting + ", failed=" + failed + ", retired=" + retired + "]";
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
        private long requestedAt;

        private Conclusion conclusion = Conclusion.PENDING;
        /**
         * 本需求在读数里的归属桶。
         *
         * <p>与 {@link #conclusion} 是两套语义：结论是「现在能不能读」（会随释放回退），桶是「读数计到哪」
         * （单调）。两者只在一种情况下不同步：重登记一条已结算为 READY 的列时，桶直接继承 READY
         * （那一列早已计过数），而结论重新从 PENDING 开始判定。</p>
         */
        private Bucket bucket = Bucket.PENDING;
        private Failure failure;
        private int references;
        private int attempts;
        /** 本作业为它真正发起过加载（决定释放时是否标记卸载）；世界原本加载的区块保持 false。 */
        private boolean ours;
        /** 本作业此刻还持有着它（释放后置假）。 */
        private boolean held;
        /** 本作业是否已在平台端口登记共享持有；只有它被登记过，释放时才需要撤销（见 release）。 */
        private boolean retained;
        private boolean unloadPending;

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

        /** @return 当下可用性（<b>不是</b>读数进度：释放过的列会回到 {@link Conclusion#PENDING}） */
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
    /** 状态迁移的同步失败事件；已结算重登记直接沿用结论，捕获侧仍查询失败发生序。 */
    private final Consumer<Demand> failureListener;
    private final int minChunkX;
    private final int maxChunkX;
    private final int minChunkZ;
    private final int maxChunkZ;
    /** 选区内的区块列总数（与推进进度无关）。 */
    private final long total;
    /** 还被引用的需求：负责坐标去重与租约生命周期，不参与每 tick 扫描。 */
    private final Map<Long, Demand> active = new LinkedHashMap<Long, Demand>();
    /** 仅索引 active 中的 PENDING，重试保留原登记位置；重新登记追加到末尾。 */
    private final Set<Demand> pending = new LinkedHashSet<Demand>();
    /**
     * 已结算的列 → 结算结论（保证读数单调、每列只计一次）。
     *
     * <p><b>为什么是一张表而不是两张</b>：一列在任一时刻只属于一个桶，这是「各读数桶之和恒等于总数」
     * 这条口径的前提。拆成 settledReady + settledFailed 两张表时，READY → FAILED 迁移会让同一列
     * <b>同时留在两张表里</b>（迁移只改 Demand 的桶，不会把 key 从另一张表里摘掉），而 {@link #demand}
     * 的查表顺序会让重登记命中错误的那一张——第 79 路 F79-1 实测：readyCount 被减成 <b>负数</b>，
     * 各桶之和 ≠ 总数，而 {@link #snapshot} 的 WARN 判据（只看 undecided < 0）永远抓不到。
     * 合并成一张表之后，「一列只有一个桶」是<b>结构保证</b>，不再依赖「记得在两处 remove」。</p>
     */
    private final Map<Long, Settlement> settled = new LinkedHashMap<Long, Settlement>();

    private long readyCount;
    private long loadingCount;
    private long failedCount;
    /**
     * 已退休的列数：第五类读数桶（语义见 {@link Snapshot#retired()}——是"列序已越过水位且当前未持有"
     * 的列数，不是"结算结论被真正遗忘"的列数）。
     *
     * <p>它只服务放置侧有界性（{@link #retire(int, int)}）；捕获侧从不退休，因此恒为 0。</p>
     */
    private long retiredCount;
    /**
     * 已退休水位：order ≤ {@code retiredFrontier} 的列都算已退休（除非出现在
     * {@link #unretiredHoles}）。order 是列在选区内的线性序（见 {@link #orderOf}）。
     *
     * <p><b>为什么是单调水位而不是有限容量的记忆表</b>：旧实现把刚退休的 key 记进容量 16 的
     * {@code recentlyRetired}，靠"伙伴只跨正负 1 列、老 key 不可能再被登记"推断记忆够用。该推断已被
     * 证伪——朝后伙伴列（床朝北摆落在上一列）可能整行之后才被重新登记，容量 16 一淘汰，重登记就不再减
     * {@code retiredCount}，同一列同时计 retired 与 ready，五桶恒等式被破。实测（20×3 选区、
     * {@code total=60}）：内部五项为 {@code ready=40, loading=0, failed=0, retired=60, undecided=-2}
     * （负的是内部 {@code undecided}，公开 {@code waiting()} 被夹成 0），首处不一致在 z=2 x=0。
     * 水位 + 有界"未退休洞"不依赖有限记忆：
     * {@code retiredCount = retiredFrontier + 1 - unretiredHoles.size()}。</p>
     */
    private long retiredFrontier = -1L;
    /**
     * 水位内"当前未退休"的列 order：重新登记把列从 retired 取回时加入，再次退休时移除。
     *
     * <p>上界 = 当前活动窗口的列数（只有被重新登记、且尚未再次退休的列会在这里），
     * 因此它不随已处理总列数增长。</p>
     */
    private final Set<Long> unretiredHoles = new LinkedHashSet<Long>();
    /** 本作业逻辑持有的「自己加载的」区块数（释放即减，不等原版真的卸掉）。 */
    private int heldCount;
    /** 本次捕获真正触发过生成的区块数（对齐 {@code maxGeneratedChunks}）。 */
    private long generatedCount;
    /** 首个失败的需求：作业收口时要报「哪一块、为什么」，此处保留归因。 */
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
        this(platform, minChunkX, maxChunkX, minChunkZ, maxChunkZ, clock, null);
    }

    ChunkSupply(
        ChunkSupplyPlatform platform,
        int minChunkX,
        int maxChunkX,
        int minChunkZ,
        int maxChunkZ,
        LongSupplier clock,
        Consumer<Demand> failureListener) {
        this.platform = platform;
        this.clock = clock;
        this.failureListener = failureListener;
        this.minChunkX = minChunkX;
        this.maxChunkX = maxChunkX;
        this.minChunkZ = minChunkZ;
        this.maxChunkZ = maxChunkZ;
        long columns = (long) maxChunkX - (long) minChunkX + 1L;
        long rows = (long) maxChunkZ - (long) minChunkZ + 1L;
        this.total = columns <= 0L || rows <= 0L ? 0L : columns * rows;
    }

    /**
     * 表达一次需求（幂等：同一区块重复调用只增加引用计数）。
     *
     * <p>需求不改变供给节奏：它只登记「这一列我要用」，真正发起加载是
     * {@link #advance(ChunkSupplyLimits)} 的事。两者分开才能让作业按 cell 顺序按需触碰区块，而不是一次
     * 性把整个选区都要下来（那样驻留会等于选区大小，「有界性」当场失效）。</p>
     *
     * <p><b>「已知可读」的快路径只登记、不加载</b>：命中「已在内存」时当场给结论并登记共享持有，
     * 但<b>不调用</b> {@code platform.load()}——发起加载（含撤销待卸载队列）是
     * {@link #advance(ChunkSupplyLimits)} 的职责，由每 tick 限额兜住。快路径里加载会绕过
     * {@code chunksPerTick}，把"需求只登记"的契约变成"逐格触碰即加载"。代价：别人刚排下的待卸载标记
     * 要等下一次 advance 才可能被摘掉（列若真被卸掉，随后退回重新登记并重读，属自愈路径）。</p>
     *
     * <p><b>结算过的失败列是终态：重登记当场返回 FAILED，不再重试</b>（第 79 路处置引入的行为变更，
     * 第 80 路实测确认）。理由是失败结论已经带着原因（{@code TIMEOUT} / {@code READ_FAILED} /
     * {@code BUDGET_EXCEEDED}），而作业在任何 FAILED 结论上都会立刻 {@code finish} 收口——重试一个
     * 已知给不出来的列只会把同一个失败推迟一 tick，还会让「这一列到底为什么失败」在两次登记之间漂移。
     * 这个变更对唯一的生产调用者（{@code CaptureJob}，每作业一份实例）无行为影响。</p>
     *
     * <p><b>已被 {@link #retire(int, int)} 退休的列不在这条终态之列</b>：它的结算结论已被真正遗忘，
     * 重登记按<b>新需求</b>重新判定（这是"settled 不随已处理总列数增长"换来的代价；退休只发生在
     * 放置侧）。<b>"只可能被相邻列紧接着重新触碰"的旧推断已被证伪</b>：朝后伙伴列（床朝北摆落在
     * 上一列）可能整行之后才回来，所以重登记必须能对账——靠水位 + 未退休洞，不靠有限记忆（见 retire）。</p>
     *
     * @throws IllegalArgumentException 坐标不在本供给层的选区内
     */
    public Demand demand(int chunkX, int chunkZ) {
        if (chunkX < minChunkX || chunkX > maxChunkX || chunkZ < minChunkZ || chunkZ > maxChunkZ) {
            // 需求坐标从不校验会让「各桶之和 == 总列数」这条口径当场失去意义（第 77 路 F7）
            throw new IllegalArgumentException(
                "Chunk (" + chunkX + ", " + chunkZ + ") is outside the selection ["
                    + minChunkX + ".." + maxChunkX + "] x [" + minChunkZ + ".." + maxChunkZ + "]");
        }
        long key = keyOf(chunkX, chunkZ);
        Demand existing = active.get(key);
        if (existing != null) {
            existing.references++;
            return existing;
        }
        Demand created = new Demand(chunkX, chunkZ, clock.getAsLong());
        created.references = 1;
        // 曾落在已退休水位内的列重新登记：先把这一列从 retired 桶取回（记成"未退休的洞"），
        // 否则它会同时占 retired 与 ready/loading 两个桶。水位模型不依赖有限记忆，见 retire。
        long order = orderOf(chunkX, chunkZ);
        if (order <= retiredFrontier && !unretiredHoles.contains(Long.valueOf(order))) {
            unretiredHoles.add(Long.valueOf(order));
            retiredCount--;
        }
        Settlement previous = settled.get(Long.valueOf(key));
        if (previous != null && previous.bucket == Bucket.FAILED) {
            // 这一列已被判定给不出来：重登记当场沿用同一个结论与<b>同一个原因</b>，不重复计数
            created.bucket = Bucket.FAILED;
            created.conclusion = Conclusion.FAILED;
            created.failure = previous.failure == null ? Failure.READ_FAILED : previous.failure;
        } else if (previous != null) {
            // 这一列早就在读数里计过「已就绪」：再需求不得重复计数，可用性则重新判定
            created.bucket = Bucket.READY;
            created.conclusion = Conclusion.PENDING;
        } else if (platform.providerAvailable() && platform.loaded(chunkX, chunkZ)) {
            // 「已知可读」的快路径：这一列本来就在内存里，当场给结论。它**只登记需求、不发起加载**——
            // 加载（含从待卸载队列里摘除）归 advance，受每 tick 限额约束。
            // 这份可用性不是本作业挣来的：retain 以 loadedByThisHolder=false 登记共享持有，
            // 释放到最后一个持有者时也不会把世界原本加载的列标记卸载。
            created.bucket = Bucket.READY;
            created.conclusion = Conclusion.READY;
            created.held = true;
            created.retained = true;
            platform.retain(chunkX, chunkZ, false);
            readyCount++;
        } else {
            loadingCount++;
        }
        active.put(key, created);
        if (created.conclusion == Conclusion.PENDING) {
            pending.add(created);
        }
        return created;
    }

    /** 每次观察或效果前复检同一需求；失效重排队不重复登记作业引用。 */
    public Conclusion availability(Demand demand) {
        if (active.get(keyOf(demand.chunkX, demand.chunkZ)) != demand || demand.references <= 0) {
            return Conclusion.PENDING;
        }
        if (demand.conclusion != Conclusion.READY) return demand.conclusion;
        if (!platform.providerAvailable()) {
            fail(demand, Failure.PROVIDER_UNAVAILABLE);
            return demand.conclusion;
        }
        if (platform.loaded(demand.chunkX, demand.chunkZ)) return Conclusion.READY;
        // 宿主资源已经消失，只撤销旧宿主持有记录；作业需求身份与引用数保持不变。
        if (demand.retained) {
            platform.releaseRetained(demand.chunkX, demand.chunkZ);
            demand.retained = false;
        }
        if (demand.ours && demand.held) heldCount--;
        demand.held = false;
        demand.conclusion = Conclusion.PENDING;
        demand.requestedAt = clock.getAsLong();
        demand.attempts = 0;
        pending.add(demand);
        return Conclusion.PENDING;
    }

    /**
     * 撤销一次需求（引用计数减一）。归零时：本作业加载过的区块标记卸载，世界原本加载的一概不碰。
     *
     * <p>标记只是标记——原版每 tick 的 {@code unloadQueuedChunks} 才真的卸，且 spawn 128 格内不会被卸。
     * 所以持有限额按逻辑记账（{@code heldCount}）而不是按内存实测判定，否则被 spawn 保护住的区块会让作业
     * 永远等不到配额。</p>
     *
     * <p><b>共享持有（F4 修复要点）</b>：同一列可能被多个作业同时使用（一个作业加载、另一个把结论直接
     * 判成 READY）。释放因此必须经平台的租约记账：最后一个持有者撤销时，只有这一列确实是本层加载的
     * （{@code ours}）才交给平台决定是否标记卸载，而平台还会再叠加「当前有玩家在看 / 有强制加载票据」
     * 两条判据（见 {@link ChunkSupplyPlatform#releaseRetained}）。</p>
     *
     * <p>条目同时从活动表结算出去，并进 {@code settled} 以保住读数的单调性：没读出结论就放弃的列回到
     * 「未轮到」，已读出结论的列<b>不退数</b>。</p>
     */

    public void release(int chunkX, int chunkZ) {
        long key = keyOf(chunkX, chunkZ);
        Demand demand = active.get(key);
        if (demand == null) {
            return;
        }
        if (demand.references > 0) demand.references--;
        if (demand.references > 0) {
            return;
        }
        if (demand.retained) {
            // 共享持有：同一列可能同时被多个作业 / 多条采集需求持有。只有最后一个持有者释放、且这一列
            // 确实是本层加载出来的，才允许交给平台标记卸载（世界原本加载的列一律不碰）。平台那边还会
            // 再叠加"当前有玩家在看 / 有强制加载票据"两条判据，见 ChunkSupplyPlatform#releaseRetained。
            demand.unloadPending = platform.releaseRetained(chunkX, chunkZ);
            demand.retained = false;
        }
        if (demand.unloadPending) {
            platform.markUnload(chunkX, chunkZ);
            demand.unloadPending = false;
        }
        if (demand.ours && demand.held) {
            heldCount--;
        }
        demand.held = false;
        pending.remove(demand);
        active.remove(key);
        if (demand.bucket == Bucket.PENDING) {
            // 还没读出结论就放弃：读数回到「未轮到」，不占任何桶
            loadingCount--;
        } else {
            // 结论落进唯一那张结算表：一列只有一个桶，重登记时不会再出现「同时命中两张表」
            settled.put(Long.valueOf(key), new Settlement(demand.bucket, demand.failure));
        }
    }

    /**
     * <b>真正遗忘一列已完成列的结算结论</b>（2B 的 BUILD 有界性入口；捕获侧从不调用）。
     *
     * <p><b>只允许对已 {@link #release(int, int)} 的列调用</b>：仍被 {@code active} 持有的列不许退休
     * ——那会让同一列同时留在活动表与 retired 桶里，破坏记账。此时 <b>no-op 并记 WARN</b>；
     * 选区外的坐标同样 no-op（否则会给派生量 {@code waiting} 记出负数）。</p>
     *
     * <p><b>语义</b>：</p>
     * <ol>
     *   <li>从 {@code settled} 摘除该列的结算条目——这是"真正遗忘已完成列"，入口的条目数因此
     *       只与活动窗口同阶、与已处理总列数无关；</li>
     *   <li>把该列计入第五类读数桶 {@code retired}：原桶（READY / FAILED）随之减一，一列仍只属于
     *       一个桶；"还没读出结论就放弃"的列本就在派生的 {@code waiting} 里，退休只把它挪进
     *       {@code retired}；</li>
     *   <li><b>绝不动 {@link #generatedCount}</b>：它是 run 累计"真正触发过生成"的配额（对齐
     *       {@code maxGeneratedChunks}），遗忘已完成列不得重置它——重置等于绕过生成限额；</li>
     *   <li>{@code heldCount} 已在 {@link #release(int, int)} 减过，这里<b>不再重复减</b>。</li>
     * </ol>
     *
     * <p><b>重登记为什么必须能对账</b>：被退休的列若之后又被 {@link #demand(int, int)} 重新登记，
     * 必须不再重复计数。本实现用单调水位 {@link #retiredFrontier} + 有界"未退休洞"
     * {@link #unretiredHoles}：order ≤ 水位的列默认计为已退休，重登记时把该 order 记为"洞"并让
     * {@code retiredCount} 减一；再次退休时填洞、计数加回。水位只前进不回退，洞的数量以当前活动窗口为界，
     * 因此既不依赖"容量 16 的记忆表"那种会被淘汰击穿的有限记忆，也不随已处理总列数增长。这正是
     * 「已释放结论表不随已处理总列数增长」与「每列只计一次」能同时成立的关键。</p>
     *
     * <p><b>只保证最终自洽，不保证过程中任意时刻自洽</b>（如实登记）：水位推进会把
     * {@code (retiredFrontier, order]} 整段计入 {@code retiredCount}，若这段里还有<b>仍被持有</b>的列，
     * 它们会在被释放前就计进 retired——此时"各桶之和"可以大于 {@code total}。最小反例：
     * {@code demand(1,0); demand(0,0); release(1,0); retire(1,0)} ⇒ 内部 {@code ready=1}、
     * {@code retired=2}（{@code total=2}），和 3。调用方负责不跨过仍被持有的靠前列：放置闸门的
     * {@code releaseAll} 已按列序排序退休（批次内过程也自洽），而单列 {@code releaseColumn} 仍可能
     * 短暂跨过；终态始终自洽（靠前列随后退休会把账补齐）。</p>
     */
    public void retire(int chunkX, int chunkZ) {
        if (chunkX < minChunkX || chunkX > maxChunkX || chunkZ < minChunkZ || chunkZ > maxChunkZ) {
            QzArchitect.LOG.warn(
                "Chunk ({}, {}) is outside the selection; retire ignored", Integer.valueOf(chunkX),
                Integer.valueOf(chunkZ));
            return;
        }
        Long key = Long.valueOf(keyOf(chunkX, chunkZ));
        if (active.containsKey(key)) {
            QzArchitect.LOG.warn(
                "Chunk ({}, {}) is still held by an active demand; retire is only allowed after release",
                Integer.valueOf(chunkX), Integer.valueOf(chunkZ));
            return;
        }
        Settlement previous = settled.remove(key);
        if (previous != null) {
            // 一列只有一个桶：退休把它从原桶搬进 retired，而不是在原桶之外再记一次。
            if (previous.bucket == Bucket.READY) {
                readyCount--;
            } else if (previous.bucket == Bucket.FAILED) {
                failedCount--;
            }
        }
        long order = orderOf(chunkX, chunkZ);
        if (order <= retiredFrontier) {
            // 已在水位内：只有"未退休的洞"需要补记，其余是幂等重复退休。
            if (unretiredHoles.remove(Long.valueOf(order))) {
                retiredCount++;
            }
            return;
        }
        // 水位推进：把 (retiredFrontier, order] 一并计为退休。这些列要么已经退休过，要么从未被触碰
        //（列序在它们之前，却因内容全不支持而没有自己的段）——后者仍落在 retired 桶，因此
        //"各桶之和 == total"继续成立。
        retiredCount += order - retiredFrontier;
        retiredFrontier = order;
    }

    /** @return 该列在选区内的线性序（Z 外层、X 内层），与段网格的列序一致 */
    private long orderOf(int chunkX, int chunkZ) {
        long width = (long) maxChunkX - (long) minChunkX + 1L;
        return ((long) chunkZ - (long) minChunkZ) * width + ((long) chunkX - (long) minChunkX);
    }

    /**
     * 按限额推进一轮（调用方每 server tick 调一次）。
     *
     * <p>三类结果泾渭分明：<b>就绪</b>（结论 READY）、<b>让出</b>（仍是 PENDING，本 tick 不做更多）、
     * <b>失败</b>（结论 FAILED 带原因）。超时先于推进判定，否则一个卡住的需求会把整次捕获永远挂在
     * 「正在准备」，而玩家什么也看不到。</p>
     */
    public void advance(ChunkSupplyLimits limits) {
        advance(limits, () -> true);
    }

    /** 已进入的单列平台调用不可抢占；时间检查不消费列配额。 */
    void advance(ChunkSupplyLimits limits, java.util.function.BooleanSupplier hasTimeLeft) {
        advance(limits, hasTimeLeft, () -> true);
    }

    /** 创建、放置与供料共享同 tick 的截止时间及列配额。 */
    void advance(ChunkSupplyLimits limits, CellWorkBudget work) {
        advance(limits, work::hasTimeLeft, work::tryStartChunk);
    }

    private void advance(ChunkSupplyLimits limits, java.util.function.BooleanSupplier hasTimeLeft,
        java.util.function.BooleanSupplier acquireChunk) {
        if (!hasTimeLeft.getAsBoolean() || pending.isEmpty()) {
            return;
        }
        if (!platform.providerAvailable()) {
            failEveryPending(Failure.PROVIDER_UNAVAILABLE);
            return;
        }
        long now = clock.getAsLong();
        Iterator<Demand> timeouts = pending.iterator();
        while (timeouts.hasNext() && hasTimeLeft.getAsBoolean()) {
            Demand demand = timeouts.next();
            if (now - demand.requestedAt >= limits.chunkLoadTimeoutMillis()) {
                timeouts.remove();
                fail(demand, Failure.TIMEOUT);
            }
        }
        int budget = limits.chunksPerTick();
        Iterator<Demand> work = pending.iterator();
        while (work.hasNext()) {
            if (!hasTimeLeft.getAsBoolean() || budget <= 0 || heldCount >= limits.maxResidentChunks()) {
                // 本 tick 到此为止：剩下的留到下一 tick，既不是失败也不是空转
                return;
            }
            if (!acquireChunk.getAsBoolean()) return;
            Demand demand = work.next();
            advanceOne(demand, limits);
            if (demand.conclusion != Conclusion.PENDING) {
                work.remove();
            }
            // 重试保留在原位置；当前迭代器只走一次，不能在本轮重新消耗它的加载预算。
            budget--;
        }
    }

    private void advanceOne(Demand demand, ChunkSupplyLimits limits) {
        int chunkX = demand.chunkX;
        int chunkZ = demand.chunkZ;
        if (demand.held && platform.loaded(chunkX, chunkZ)) {
            markReady(demand);
            return;
        }
        boolean alreadyGenerated = platform.generated(chunkX, chunkZ);
        if (!alreadyGenerated && generatedCount >= limits.maxGeneratedChunks()) {
            // 裁定 ① 的「限额」：允许生成，但不允许无上限地生成。已生成的区块只差读盘，不吃这条限额
            // ——否则把该键调小就等于把「读盘」也一起拒了（第 77 路 M8）。
            fail(demand, Failure.BUDGET_EXCEEDED);
            return;
        }
        boolean wasLoaded = platform.loaded(chunkX, chunkZ);
        try {
            // 已在内存时原版只做「从待卸载队列摘掉 + 取表」，不读盘也不生成；这正是释放后重新需求
            // 必须走这条路的原因（第 77 路 F1）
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
            // 只有真正由本作业加载出来的区块才归我们卸载，也才算进持有限额
            demand.ours = !wasLoaded;
            demand.held = true;
            demand.retained = true;
            platform.retain(chunkX, chunkZ, demand.ours);
            if (demand.ours) {
                heldCount++;
            }
            markReady(demand);
            return;
        }
        // 调用返回了但区块仍不可读：1.7.10 的 loadChunk 在区块提供者异常时可能给出空区块
        retryOrFail(demand, limits);
    }

    private void retryOrFail(Demand demand, ChunkSupplyLimits limits) {
        demand.attempts++;
        if (demand.attempts > limits.chunkLoadRetries()) {
            fail(demand, Failure.READ_FAILED);
        }
    }

    /** 结论转就绪。读数桶若是 PENDING 才前进——已计过 READY 的列不重复计数（单调）。 */
    private void markReady(Demand demand) {
        demand.conclusion = Conclusion.READY;
        if (demand.bucket == Bucket.PENDING) {
            demand.bucket = Bucket.READY;
            loadingCount--;
            readyCount++;
        }
    }

    private void fail(Demand demand, Failure failure) {
        demand.conclusion = Conclusion.FAILED;
        demand.failure = failure;
        if (demand.bucket == Bucket.PENDING) {
            demand.bucket = Bucket.FAILED;
            loadingCount--;
            failedCount++;
        } else if (demand.bucket == Bucket.READY) {
            // 曾经就绪过、这次又失败：读数必须跟着结论走。任何两趟扫描都会命中这条路径
            //（前一趟读过的列，后一趟回来时又被判定失败）。不改的话 HUD 会显示「全部就绪」，
            // 而聊天栏已经在报某个区块超时失败，用它算出来的「预计剩余」还是 0
            // ——第 78 路 F78-1 的阻塞项。
            demand.bucket = Bucket.FAILED;
            readyCount--;
            failedCount++;
        }
        if (firstFailure == null) {
            firstFailure = demand;
        }
        if (failureListener != null) {
            failureListener.accept(demand);
        }
        QzArchitect.LOG.warn(
            "Chunk ({}, {}) could not be prepared for blueprint work: {}", demand.chunkX, demand.chunkZ, failure);
    }

    private void failEveryPending(Failure failure) {
        Iterator<Demand> work = pending.iterator();
        while (work.hasNext()) {
            Demand demand = work.next();
            work.remove();
            fail(demand, failure);
        }
    }

    /**
     * @return 选区读数快照（玩家可见的供给进度）
     *
     * <p>记账出错时记一条 WARN，并把负数夹到 0——不能静默给玩家一个错数
     * （第 77 路 F1 的前身就是被 {@code undecided < 0 ? 0} 吞掉的）。判据见
     * {@link #bookkeepingIsConsistent}，例外见 {@link Snapshot} 类注释。</p>
     */
    public Snapshot snapshot() {
        long undecided = total - readyCount - loadingCount - failedCount - retiredCount;
        if (!bookkeepingIsConsistent(readyCount, loadingCount, failedCount, retiredCount, undecided)) {
            QzArchitect.LOG.warn(
                "Chunk supply bookkeeping is inconsistent (total={}, ready={}, loading={}, failed={}, retired={})",
                Long.valueOf(total), Long.valueOf(readyCount), Long.valueOf(loadingCount),
                Long.valueOf(failedCount), Long.valueOf(retiredCount));
            // 夹取必须**保住「各桶之和 == total」**这条 Snapshot 自己承诺的口径（第 81 路 F81-3 实测：
            // 逐项夹取而不重算 undecided 会让和式破——注入 ready=-1 时旧式得 64、逐项夹得 65）。
            // 做法：先把四个正项夹到非负，再用它们**重算** undecided（它是派生量，本就该这么来）。
            // 唯一的例外是四个正项之和已超过 total（记账错到无法自洽，见 Snapshot 类注释里登记的例外）：
            // 那时 max(0, …) 会把 waiting 压成 0、和式随之破——这是函数能做的全部，WARN 已经留痕。
            long ready = Math.max(0L, readyCount);
            long loading = Math.max(0L, loadingCount);
            long failed = Math.max(0L, failedCount);
            long retired = Math.max(0L, retiredCount);
            long waiting = Math.max(0L, total - ready - loading - failed - retired);
            return new Snapshot(total, ready, loading, waiting, failed, retired);
        }
        return new Snapshot(total, readyCount, loadingCount, undecided, failedCount, retiredCount);
    }

    /**
     * 记账自检判据：<b>五个计数一个都不能为负</b>。
     *
     * <p><b>为什么必须逐项判负，而不是只看 {@code undecided < 0}</b>：第 79 路 F79-1 实测——{@code readyCount}
     * 被多减成 -1 时，{@code undecided = 1 - (-1) - 0 - 2} 恰好仍是 0，于是那条「记账出错要能被发现」的保险
     * <b>一次都没响</b>，读数带着负数一路画到了 HUD 上。每一列在任一时刻只属于一个桶，所以任何一项为负都是
     * 记账错误的确定信号。</p>
     *
     * <p><b>它并非不可达</b>（订正）：2B 的 retire 记账缺陷在真实状态机里触发了它（20×3 选区、
     * {@code total=60}：内部 {@code ready=40 / retired=60 / undecided=-2}，公开读数里
     * {@code waiting} 已被夹成 0）；水位模型修好之后该路径重新闭合，但本条判据作为
     * "记账坏了也要看得见"的防线保留，不再声称"不可由状态机触发"。抽成包内可见的纯函数是为了让它
     * <b>可被独立断言</b>（否则只能靠反射注入计数才能验证判据本身，而那种用例读起来像在测私有字段）；
     * 它同时是给将来改动留的边界：谁把 {@code snapshot} 的夹取逻辑改回去，用例当场变红。</p>
     *
     * @param ready     已就绪桶计数
     * @param loading   正在准备桶计数
     * @param failed    失败桶计数
     * @param retired   已退休桶计数（2B 新增第五桶，见 {@link #retire(int, int)}）
     * @param undecided 还没轮到的列数（由总数减另外四项算出）
     * @return true 表示五个计数都非负
     */
    static boolean bookkeepingIsConsistent(long ready, long loading, long failed, long retired, long undecided) {
        return ready >= 0L && loading >= 0L && failed >= 0L && retired >= 0L && undecided >= 0L;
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

    /** @return 当前还被引用的需求数（包含仍驻留的 READY 足迹） */
    public int outstandingDemands() {
        return active.size();
    }

    /** @return 当前驻留区块数（转发平台观测；不参与限额判定，见 {@link #release}） */
    public int residentChunks() {
        return platform.providerAvailable() ? platform.residentChunks() : 0;
    }

    /** @return 选区内的区块列总数（与推进进度无关） */
    public long totalChunks() {
        return total;
    }

    /** 区块列键（X 高 32 位、Z 低 32 位）：同包的 {@code PlacementChunkGate} 登记表复用同一份定义。 */
    static long keyOf(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }
}
