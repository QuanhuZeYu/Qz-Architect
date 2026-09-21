package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.MinecraftChunkSupplyPlatform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import net.minecraft.world.WorldServer;

/**
 * 放置作业的区块闸门：作业每要碰一个区块列，先问这一层「现在能不能读」。
 *
 * <p><b>为什么放置侧必须有它</b>：1.7.10 的玩家视距只有十几个区块，而一份 501×92×501 的投影覆盖
 * 1024 个区块列（实机存档里那份就是这个尺寸，玩家周围当时只加载了 625 列）。旧实现在受理点与每 tick
 * 各扫一遍整个选区，任一列不在内存就整次拒绝——「巨构必然放不下」不是玩家的操作问题，是判据的问题。
 * 捕获侧早已把同一件事交给 {@link ChunkSupply}（缺列不是失败，而是「还没轮到」），本类就是把那份语义
 * 接到放置侧的唯一落点（用户 2026-09-19 裁定 ②：创建侧与放置侧共用同一份区块可用性语义）。</p>
 *
 * <h3>持有策略：MOVE / REMOVE 足迹整体驻留；BUILD 走活动窗口逐列释放</h3>
 *
 * <p>放置的线性序是 Y 外层、Z 中层、X 内层（见 {@code ScopedPlacementCursor}），同一个区块列在每个
 * Y 层都要再碰一次，而一次建造要完整走六个段级相位。捕获侧「一格用完就释放」的策略在这个访问序下会
 * 退化成「标记卸载 → 从盘重读」的往返：1024 列 × 92 层 = 94,208 次重读，每次都是一次 region 文件解析。
 * 因此 {@link #open(WorldServer, PlacementBounds)}（MOVE / REMOVE 仍走它）的策略是<b>首次触碰即登记、
 * 一直持有到作业收口</b>，每列最多加载一次；代价是驻留量等于足迹本身。</p>
 *
 * <p><b>BUILD 不再走这条足迹策略</b>（2B）：{@link #openWindow(WorldServer, PlacementBounds, int)}
 * 传入工作片有限组闭包窗口（普通薄片至多五列、单格片至多两列），片收敛后全部列即
 * {@link #releaseColumn(int, int)} 归还，因此驻留量不随已处理段数增长。<b>措辞订正</b>：窗口列数经
 * {@link ChunkSupplyLimits#withResidentCeiling(int)} 传入，而该方法<b>只会抬高</b>配置上限
 * （默认 {@code maxResidentChunks=256}），并不会把上限压低到窗口列数——BUILD 上真正约束驻留的是
 * "每片按列序归还全部闭包"，不是供给层的持有限额。配置的 {@code maxResidentChunks} 在 BUILD 与 MOVE / REMOVE 的
 * 足迹路径上都不构成有效上限（见 {@code open} / {@code openWindow} 的日志）。</p>
 *
 * <h3>为什么每次触碰都要复检</h3>
 *
 * <p>{@link ChunkSupply} 的结论是「当下可用性」，但一列被判 READY 之后供给层不会再复检它，而原版仍会
 * 把这一列卸掉：<b>自动存档每 900 tick（45 s）就把「没有玩家在看」的已加载列标记卸载</b>
 * （{@code MinecraftServer.saveAllWorlds(true)} → {@code WorldServer.saveAllChunks} 末尾对每个未被
 * 玩家观看的已加载列调 {@code unloadChunksIfNotNearSpawn} → {@code unloadQueuedChunks} 每 tick 真卸
 * 最多 100 列）；玩家走开、跨维度传送同样会。所以 {@link #ready} 在放行前用 {@code platform.loaded}
 * 复检一次，发现掉了就把它退回重新登记。</p>
 *
 * <p><b>复检防的不是「读到空气」（第 92 路审查订正）</b>：服务端读一个已卸载的区块会<b>惰性同步加载</b>
 * 它——{@code ChunkProviderServer.provideChunk} 在 {@code loadChunkOnProvideRequest}（默认 true）下
 * 走 {@code loadChunk}（读盘或当场生成），{@code defaultEmptyChunk} 只在 {@code findingSpawnPoint}
 * 或该开关关掉时返回，<b>而且不写进 loadedChunkHashMap</b>。「读到空气」是客户端形状
 * （{@code ChunkProviderClient.provideChunk} 给的是共享的 {@code blankChunk}），不是服务端这里。
 * 复检的真实价值有两条：①<b>惰性加载绕不过节流</b>——不先复检的话，逐格读世界会在一次 tick 里同步
 * 读盘/生成任意多列，{@code chunksPerTick} 这个「每 tick 愿意顿多久」的旋钮当场失效；②本作业的
 * 「谁加载的」记账（{@code ours}）会失真，而释放时的<b>不污染纪律</b>正是靠它。</p>
 *
 * <h3>两套需求侧：前向与恢复（F1 修复要点）</h3>
 *
 * <p>供给层对<b>已结算为失败</b>的列是终态：{@link ChunkSupply#demand} 会当场沿用同一个失败结论，
 * 不再重试（见其 javadoc）。这条语义对前向是对的（失败就该收口），但对<b>还原链</b>是致命的——
 * 回滚要读写的，恰恰可能是前向阶段因为超时 / 读失败而被判死的那些列；复用前向需求表就意味着
 * 「一次前向失败永久堵死回滚」，世界停在中间态且再也回不去。因此本闸门持有<b>两套彼此独立的
 * {@link DemandSide}</b>：</p>
 * <ul>
 *   <li>{@link #ready}／{@link #failureStatus(boolean) failureStatus(false)} 走<b>前向侧</b>，语义不变；</li>
 *   <li>{@link #readyForRestore} 走<b>恢复侧</b>，懒建，需求生命周期从头开始；</li>
 *   <li>{@link #advance(boolean)} 每 tick 只推进<b>当前活动的那一侧</b>，所以两侧不会各花一份
 *       {@code chunksPerTick}（每 tick 加载总量守恒）。</li>
 * </ul>
 *
 * <h3>有界预取（F5 修复要点）</h3>
 *
 * <p>登记是按需的：只有当前格子的列会被 {@link #ready} 登记。这会让供给队列在任何时刻通常只有一条需求，
 * 于是 {@code chunksPerTick} 无论调到多大都只能每 tick 加载一列——那是「配置旋钮失效」，不是限流。
 * 修法在调用方（各执行器的相位循环）：在某个缺列上让出时，把紧跟其后的 <b>{@code chunksPerTick}</b> 个
 * 格子的列一并登记（登记不读世界、不推进游标），下一 tick 的 {@link #advance} 就能真正把预算用满。
 * 预取是有界的（窗口 = 当次配置值，且不超过剩余格数），因此不会把「按需加载」退化成「整份选区预取」。</p>
 */
final class PlacementChunkGate {

    /** 首次触碰顺序属于放置侧；区块卸载后的重登记只替换需求，不改变顺序。 */
    private static final class HeldDemand {

        private final int order;
        private ChunkSupply.Demand demand;

        private HeldDemand(int order, ChunkSupply.Demand demand) {
            this.order = order;
            this.demand = demand;
        }
    }

    /**
     * 一侧需求表：前向侧与恢复侧各一份，各自持有独立的 {@link ChunkSupply} 与登记表。
     *
     * <p>独立性的唯一目的见类注释「两套需求侧」：前向的失败结论不得成为恢复的终态。共享的只有
     * 平台端口（{@code platform}）与足迹范围。</p>
     */
    private final class DemandSide {

        private final ChunkSupply supply;
        /** 本侧已登记的列；迭代顺序 ＝ 触碰顺序，失败归因取第一个。 */
        private final Map<Long, HeldDemand> held = new LinkedHashMap<Long, HeldDemand>();
        /**
         * 登记序：<b>单调递增</b>，不是 {@code held.size()}。
         *
         * <p>逐列释放会把条目从 {@code held} 里摘掉，用 {@code held.size()} 当序会让后面的列复用同一个
         * 序号，失败归因随之漂移（2B 的 BUILD 逐列释放路径）。</p>
         */
        private int registrationCounter;
        /**
         * 首失败需求：<b>按对象固化</b>，列被逐列释放时不会跟着丢掉。
         *
         * <p>释放会从 {@code held} 摘下条目；只留 {@code held} 里的引用会让「已释放列曾失败过」这件事
         * 在收口时读不出来。</p>
         */
        private HeldDemand firstFailed;

        private DemandSide() {
            this.supply = new ChunkSupply(
                platform, minChunkX, maxChunkX, minChunkZ, maxChunkZ, System::currentTimeMillis, this::failed);
        }

        private int nextOrder() {
            return registrationCounter++;
        }

        private void advance() {
            supply.advance(ChunkSupplyLimits.fromConfig().withResidentCeiling(residentCeiling));
        }

        /**
         * 放行一个坐标：这一列现在真的读得到吗？
         *
         * @return true ＝ 可以读世界；false ＝ 本 tick 让出（还没轮到，或刚发现掉线并已退回重新登记）
         */
        private boolean ready(int blockX, int blockZ) {
            int chunkX = blockX >> 4;
            int chunkZ = blockZ >> 4;
            Long key = Long.valueOf(ChunkSupply.keyOf(chunkX, chunkZ));
            HeldDemand entry = held.get(key);
            if (entry == null) {
                entry = new HeldDemand(nextOrder(), supply.demand(chunkX, chunkZ));
                held.put(key, entry);
            }
            ChunkSupply.Demand demand = entry.demand;
            if (demand.conclusion() == ChunkSupply.Conclusion.FAILED) {
                // 已结算失败的重登记没有新的迁移事件，直接接住它沿用的终态。
                failed(demand);
            }
            if (demand.conclusion() != ChunkSupply.Conclusion.READY) {
                // PENDING：还没轮到，下一 tick 继续；FAILED：交给 failureStatus() 让作业收口
                return false;
            }
            if (platform.loaded(chunkX, chunkZ)) {
                return true;
            }
            // 结论过期（见类注释）：退回重新登记。release 把「已就绪」留在读数里，随后的 demand 把可用性
            // 判回 PENDING，下一次 advance 会真正再 load 一次。
            supply.release(chunkX, chunkZ);
            entry.demand = supply.demand(chunkX, chunkZ);
            return false;
        }

        private void failed(ChunkSupply.Demand demand) {
            Long key = Long.valueOf(ChunkSupply.keyOf(demand.chunkX(), demand.chunkZ()));
            HeldDemand entry = held.get(key);
            int order = entry == null ? Integer.MAX_VALUE : entry.order;
            if (entry != null) {
                entry.demand = demand;
            } else {
                // 逐列释放后重新登记的列不在 held 里：归因仍要记下来，但它没有原始登记序，
                // 因此排在所有在册列之后（不会顶掉真正的首失败）
                entry = new HeldDemand(order, demand);
            }
            // 失败发生序可能与登记序相反（超时先于加载、READY 重登记）。不能直接用 supply.firstFailure()。
            // 取最小登记序即可保持原归因；firstFailed 按对象固化，逐列释放不会把它丢掉。
            if (firstFailed == null || entry.order < firstFailed.order) {
                firstFailed = entry;
            }
        }

        /**
         * 逐列释放：把这一列从 held 摘除、交回供给层，并<b>遗忘它的结算结论</b>（真正有界）。
         *
         * <p>被摘除的列若将来又被触碰，会按新需求重新走一遍登记与就绪判定；FIRST_FAILED 已按对象固化，
         * 不受影响。</p>
         */
        private void releaseColumn(int blockX, int blockZ) {
            int chunkX = blockX >> 4;
            int chunkZ = blockZ >> 4;
            Long key = Long.valueOf(ChunkSupply.keyOf(chunkX, chunkZ));
            HeldDemand entry = held.remove(key);
            if (entry == null) {
                return;
            }
            supply.release(chunkX, chunkZ);
            supply.retire(chunkX, chunkZ);
        }

        private ChunkSupply.Demand firstFailure() {
            return firstFailed == null ? null : firstFailed.demand;
        }

        private void releaseAll() {
            // **按列序（Z 外层、X 内层）排序后再 release + retire**：{@code held} 的迭代序是"首次触碰
            // 序"，而 MOVE 的源 / 目标交替登记不是列序单调的。供给层的 {@code retire} 用单调水位记账
            // （{@code (frontier, order]} 整段计入 retired），若先退休列序靠后的列，水位会在**过程中**
            // 越过仍被持有的靠前列、把它们先记进 retired；终态虽仍自洽，但过程中五桶之和可以 > total
            // （最小反例：{@code demand(1,0); demand(0,0); release(1,0); retire(1,0)} ⇒ 和 3 ≠ total 2）。
            // 按列序退休后，水位越过时靠前的列都已归还，"过程中任意时刻"也保持自洽。
            java.util.List<HeldDemand> ordered = new java.util.ArrayList<HeldDemand>(held.values());
            java.util.Collections.sort(ordered, new java.util.Comparator<HeldDemand>() {

                @Override
                public int compare(HeldDemand left, HeldDemand right) {
                    int byZ = Integer.compare(left.demand.chunkZ(), right.demand.chunkZ());
                    return byZ != 0 ? byZ : Integer.compare(left.demand.chunkX(), right.demand.chunkX());
                }
            });
            for (HeldDemand entry : ordered) {
                supply.release(entry.demand.chunkX(), entry.demand.chunkZ());
                // 终态兜底同样遗忘结算结论：BUILD 的 settled 必须与已处理总列数无关（2B 有界性判据）
                supply.retire(entry.demand.chunkX(), entry.demand.chunkZ());
            }
            held.clear();
            firstFailed = null;
        }
    }

    private final ChunkSupplyPlatform platform;
    private final int minChunkX;
    private final int maxChunkX;
    private final int minChunkZ;
    private final int maxChunkZ;
    /** 足迹列数：作为供给层的驻留下限（见类注释），构造后不变。 */
    private final int columns;
    /**
     * 传给供给层的驻留下限：占位（whole-footprint）模式下等于 {@link #columns}（放置路径按足迹整体
     * 驻留）；BUILD 窗口模式下取活动窗口列数，构造后不变。
     *
     * <p><b>它是下限，不是上限</b>：{@link ChunkSupplyLimits#withResidentCeiling(int)} 只在它大于配置
     * 值时抬高上限，因此默认配置（256）下这个值不改变任何限额；BUILD 的有界性由逐段
     * {@code releaseColumn} 承担，而不是由这里的数字压出来。</p>
     */
    private final int residentCeiling;
    /** 前向需求侧：受理后一直在用，语义与旧实现一致。 */
    private final DemandSide forward;
    /** 恢复需求侧：<b>懒建</b>——只有真的进还原链才付第二份记账的成本。 */
    private DemandSide restore;
    private boolean released;

    private PlacementChunkGate(
        ChunkSupplyPlatform platform,
        int minChunkX,
        int maxChunkX,
        int minChunkZ,
        int maxChunkZ,
        int columns,
        int residentCeiling) {
        this.platform = platform;
        this.minChunkX = minChunkX;
        this.maxChunkX = maxChunkX;
        this.minChunkZ = minChunkZ;
        this.maxChunkZ = maxChunkZ;
        this.columns = columns;
        this.residentCeiling = residentCeiling;
        this.forward = new DemandSide();
    }

    /** @return 覆盖 {@code bounds} 足迹的闸门（建造与移除只碰一份范围）。 */
    static PlacementChunkGate open(WorldServer world, PlacementBounds bounds) {
        return open(world, bounds, bounds);
    }

    /**
     * @return 覆盖两份足迹<b>并集</b>的闸门（搬运要同时读源格、写目标格）
     *
     * <p>并集外框可能远大于两次操作各自真正触碰的列，但这不构成浪费：登记是按需的
     * （{@link #ready} 首次触碰才登记），外框只是「允许登记的范围」。外框本身也不占内存——供给层只用它
     * 算出读数里的总列数。</p>
     */
    static PlacementChunkGate open(WorldServer world, PlacementBounds first, PlacementBounds second) {
        int minChunkX = Math.min(first.minChunkX(), second.minChunkX());
        int maxChunkX = Math.max(first.maxChunkX(), second.maxChunkX());
        int minChunkZ = Math.min(first.minChunkZ(), second.minChunkZ());
        int maxChunkZ = Math.max(first.maxChunkZ(), second.maxChunkZ());
        ChunkSupplyPlatform platform = new MinecraftChunkSupplyPlatform(world);
        long width = (long) maxChunkX - (long) minChunkX + 1L;
        long depth = (long) maxChunkZ - (long) minChunkZ + 1L;
        long total = width * depth;
        int columns = total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
        int configured = ServerPlacementConfig.getMaxResidentChunks();
        if (columns > configured) {
            // 这一条必须留痕（第 92 路审查 I4）：放置路径按足迹整体驻留，配置的持有限额在本路径不生效
            // （见 withResidentCeiling）。不静默改掉运维设的值——巨构的驻留量等于足迹，运维要能在日志里
            // 看到自己那个旋钮被绕过了、绕过了多少。
            QzArchitect.LOG.warn(
                "Blueprint placement footprint is {} chunk column(s), above maxResidentChunks={};"
                    + " placement keeps its whole footprint resident, so that limit does not apply here",
                Integer.valueOf(columns), Integer.valueOf(configured));
        }
        return new PlacementChunkGate(platform, minChunkX, maxChunkX, minChunkZ, maxChunkZ, columns, columns);
    }

    /**
     * <b>BUILD 专用窗口入口</b>：把活动窗口列数作为供给层的驻留<b>下限</b>传入，而不是整个足迹列数。
     *
     * <p>BUILD 的段是「一个区块列 × 16 个 Y 层」，同一时刻只需当前段那一列（加上有限伙伴列，至多再一列），
     * 逐列释放后驻留量与已处理总段数无关。MOVE/REMOVE 继续走 {@link #open(WorldServer, PlacementBounds)}
     * 与 {@link #open(WorldServer, PlacementBounds, PlacementBounds)} 的 whole-footprint 语义。</p>
     *
     * <p><b>措辞订正</b>：这里的窗口列数只经 {@code withResidentCeiling} 抬高上限（默认配置 256 已高于
     * 它，实际不生效）；BUILD 的驻留有界来自逐段 {@code releaseColumn}，不是被这个数字压住的。不把上限
     * 真压到窗口列数是有意的：一段内可能有多个装配组、列并集超过窗口列数，压死会让第三列卡到
     * {@code CHUNK_LOAD_TIMEOUT}。</p>
     *
     * @param windowColumns 活动窗口列数（配置下界 maxResidentChunks &ge; 2 已由配置加载校验）
     */
    static PlacementChunkGate openWindow(WorldServer world, PlacementBounds bounds, int windowColumns) {
        int minChunkX = bounds.minChunkX();
        int maxChunkX = bounds.maxChunkX();
        int minChunkZ = bounds.minChunkZ();
        int maxChunkZ = bounds.maxChunkZ();
        ChunkSupplyPlatform platform = new MinecraftChunkSupplyPlatform(world);
        long width = (long) maxChunkX - (long) minChunkX + 1L;
        long depth = (long) maxChunkZ - (long) minChunkZ + 1L;
        long total = width * depth;
        int columns = total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
        // 措辞订正：窗口列数只是传给供给层的驻留下限（withResidentCeiling 只抬高上限），
        // 真正约束 BUILD 驻留的是逐段归还——不得写成"窗口把驻留上限压到 N 列"。
        QzArchitect.LOG.info(
            "Blueprint BUILD footprint is {} chunk column(s); columns are released as their segments"
                + " finish, so residency tracks the activity window ({} column(s)) instead of the footprint",
            Integer.valueOf(columns), Integer.valueOf(windowColumns));
        return new PlacementChunkGate(
            platform, minChunkX, maxChunkX, minChunkZ, maxChunkZ, columns, Math.max(1, windowColumns));
    }

    /**
     * 逐列释放（BUILD）：把这一列从持有表摘除、交回供给层并遗忘其结算结论。
     *
     * <p>只碰本作业自己登记过的列；未登记时是 no-op。{@link #releaseAll()} 继续作为每个终态出口的幂等兜底。</p>
     */
    void releaseColumn(int blockX, int blockZ) {
        if (released) {
            return;
        }
        forward.releaseColumn(blockX, blockZ);
    }

    /**
     * 推进供给层一次。
     *
     * <p><b>每 server tick 只能调一次</b>：{@code chunksPerTick} 是按 tick 计的限额，重复调用等于把限额
     * 放大（与捕获侧同口径，见 {@code ServerBlueprintCaptureManager} 的每 tick 一次注释）。</p>
     *
     * @param restoring 当前相位是否在还原链上。为 true 时只推进<b>恢复侧</b>（懒建、可能为空），
     *                  前向侧本 tick 不动——两侧各推一次会把这一个旋钮变成两倍
     */
    void advance(boolean restoring) {
        if (released) {
            return;
        }
        if (restoring) {
            if (restore != null) {
                restore.advance();
            }
            return;
        }
        forward.advance();
    }

    /** @return 前向侧：这一列现在能不能读（语义与改造前一致） */
    boolean ready(int blockX, int blockZ) {
        return !released && forward.ready(blockX, blockZ);
    }

    /**
     * @return 恢复侧：这一列现在能不能读
     *
     * <p>与前向侧共用同一套「登记 / 复检 / 让出」纪律，但需求生命周期独立（见类注释「两套需求侧」）。</p>
     */
    boolean readyForRestore(int blockX, int blockZ) {
        return !released && restoreSide().ready(blockX, blockZ);
    }

    /**
     * <b>接管 / 停机专用</b>：同步确保一列现在可读。
     *
     * <p>这两条路径没有「下一 tick」，也就没有可让出的余地：该还原的格子必须在这一刻还原掉。因此它不走
     * 供给层的 tick 状态机，也不登记持有 / 参与释放——把列读进来、把世界还原回去就结束了；多留在内存里的
     * 列由原版自动卸载收走（它们身上没有本作业留下的待卸载标记，正是"不污染"的方向）。</p>
     *
     * <p>它<b>不受 {@link #released} 约束</b>：{@code releaseAll} 的语义是「前向推进结束、把作业挣来的
     * 列还回去」，而停机 / 接管是作业终态之后仍可能需要的最后一道补救（例如作业已经结算、服务端才开始
     * 停服收尾）。</p>
     *
     * @return 这一列现在是否可读
     */
    boolean restoreReadyNow(int blockX, int blockZ) {
        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        if (platform.loaded(chunkX, chunkZ)) {
            return true;
        }
        int attempts = Math.max(1, ServerPlacementConfig.getChunkLoadRetries() + 1);
        for (int attempt = 0; attempt < attempts; attempt++) {
            try {
                platform.load(chunkX, chunkZ);
            } catch (IOException failure) {
                QzArchitect.LOG.warn("Could not prepare chunk ({}, {}) for blueprint restore", chunkX, chunkZ,
                    failure);
            }
            if (platform.loaded(chunkX, chunkZ)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 有界预取：从 {@code (blockX, blockZ)} 所在列起，按该足迹的列序（Z 外层、X 内层）登记接下来的
     * 至多 {@code columnsAhead} 列。
     *
     * <p><b>为什么按列预取而不是按格</b>：作业的线性序是 X 内层，一个区块列要跑 16 个格子；按格预取
     * 会把窗口全花在同一列上，等于没预取。按列预取与足迹的访问序一致，登记窗口就等于下一 tick 能真正
     * 并行发起的加载数（上限仍由 {@code chunksPerTick} 在 {@link #advance} 里把关）。</p>
     *
     * <p>只登记需求，不读世界、不推进游标，也不改变任何结论——它是纯吞吐优化。</p>
     *
     * @param bounds       这一步的足迹（前向相位用执行器的作用域；搬运的源 / 目标各传各的）
     * @param columnsAhead 最多预取多少列（调用方取当次 {@code chunksPerTick}）
     */
    void prefetch(PlacementBounds bounds, int blockX, int blockZ, int columnsAhead) {
        if (released || columnsAhead <= 0) {
            return;
        }
        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        int remaining = columnsAhead;
        for (int z = chunkZ; z <= bounds.maxChunkZ() && remaining > 0; z++) {
            int firstX = z == chunkZ ? chunkX : bounds.minChunkX();
            for (int x = firstX; x <= bounds.maxChunkX() && remaining > 0; x++) {
                forward.ready(x << 4, z << 4);
                remaining--;
            }
        }
    }

    /** @return 这一列的区块是否已在内存里（只用于通知相位的"能不能投递"，不登记需求） */
    boolean loaded(int blockX, int blockZ) {
        return platform.loaded(blockX >> 4, blockZ >> 4);
    }

    /** @return 已登记列里第一个失败的原因映射出的状态码；没有失败时 null。 */
    Status failureStatus(boolean restoring) {
        ChunkSupply.Demand failed = firstFailure(restoring);
        return failed == null ? null : statusOf(failed.failure());
    }

    /** @return 第一个失败列的世界 X（区块中心）；无失败时为 0。 */
    int failureX(boolean restoring) {
        ChunkSupply.Demand failed = firstFailure(restoring);
        return failed == null ? 0 : failed.chunkX() * 16 + 8;
    }

    /** @return 第一个失败列的世界 Z（区块中心）；无失败时为 0。 */
    int failureZ(boolean restoring) {
        ChunkSupply.Demand failed = firstFailure(restoring);
        return failed == null ? 0 : failed.chunkZ() * 16 + 8;
    }

    /**
     * 释放全部登记（两侧）。<b>幂等</b>，作业的每个终态出口都可以调。
     *
     * <p>释放即标记卸载，且只对本作业真正加载过、且已无其它共享持有者的列生效（世界原本加载的列一概
     * 不碰）——那是供给层与平台端口共同守的不污染纪律（见 {@code ChunkSupply#release} 与
     * {@code ChunkSupplyPlatform#releaseRetained}），本类只负责把「作业结束了」如实告诉它。</p>
     *
     * <p><b>退休按列序进行</b>（见 {@code DemandSide#releaseAll}）：{@code held} 的插入序不是列序，
     * 按插入序退休会让供给层的单调水位在过程中越过仍被持有的列、把五桶读数在**过程中**记成不自洽
     * （终态不受影响）。</p>
     */
    void releaseAll() {
        if (released) {
            return;
        }
        released = true;
        forward.releaseAll();
        if (restore != null) {
            restore.releaseAll();
        }
    }

    private DemandSide restoreSide() {
        if (restore == null) {
            restore = new DemandSide();
        }
        return restore;
    }

    private ChunkSupply.Demand firstFailure(boolean restoring) {
        if (restoring) {
            return restore == null ? null : restore.firstFailure();
        }
        return forward.firstFailure();
    }

    /**
     * 供给层的原因 → 协议状态码。
     *
     * <p><b>为什么这里另有一份而不与捕获侧共用</b>：两个协议各有自己的 {@code Status} 枚举，捕获侧的
     * 映射长在 {@code ServerBlueprintCaptureManager.CaptureJob} 上、返回的是捕获协议的枚举常量，类型上
     * 无法共用。共用的是<b>语义</b>（裁定 ②）：两边都对同一个原因给出同一档细分码。{@code default}
     * 抛异常是这条同步的守卫——供给层新增一个失败原因时，两侧都会当场炸成可解释的终态而不是静默降级。</p>
     */
    private static Status statusOf(ChunkSupply.Failure failure) {
        switch (failure) {
            case PROVIDER_UNAVAILABLE:
                // 契约防御分支：经仓内唯一实现不可达（见 ChunkSupplyPlatform 类注释）
                return Status.CHUNK_UNLOADED;
            case READ_FAILED:
                return Status.CHUNK_READ_FAILED;
            case TIMEOUT:
                return Status.CHUNK_LOAD_TIMEOUT;
            case BUDGET_EXCEEDED:
                return Status.CHUNK_BUDGET_EXCEEDED;
            default:
                throw new IllegalStateException("Unhandled chunk supply failure: " + failure);
        }
    }
}
