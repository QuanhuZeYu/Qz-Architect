package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.network.ConnectionEpoch;
import club.heiqi.qz_architect.network.ObservationDelta;
import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.network.ProjectionSubscription;

/**
 * 服务端持久投影观察：只负责"当前世界与完整目标的匹配事实"，不接管 BUILD、付款或终结。
 *
 * <p><b>职责边界</b>：本服务不写世界、不扣材料、不决定 run 终态。它复用既有
 * {@link ProjectionSubscription}（一次授权与连接代）、{@link ConnectionEpoch}（拒绝旧连接回包）与
 * 放置侧匹配端口（{@link PlacementObservationPort} 语义由真实世界桥提供），只把"作用域内每个目标位置
 * 此刻属于五桶中的哪一个"汇总成 {@link ObservedTargetState}，供读数与协议使用。任何"完成"结论都只描述
 * 当前已确认目标，不消除材料责任。</p>
 *
 * <p><b>完整分母</b>：分母来自投影完整目标面（{@link TargetPlane#volume()} 上被判定为参与目标的格），
 * 不是已扫描到的可见子集；尚未扫到的格计入 {@link ObservedTargetState.Status#UNOBSERVED}。明确忽略、
 * 模式外与非源流体由 {@link TargetPlane} 判为 {@link Kind#EXCLUDED}，完全不进入分母。</p>
 *
 * <p><b>局部失效</b>：区块/方块事件与 BUILD 写后只把受影响格标脏，不重扫无关区域；区块失效同时清理
 * 相邻区块（关系闭包与相邻边界的近似上界），重复事件按格去重。没有事件来源的变化（第三方 Mod、自然流动）
 * 用有预算的周期复查补漏，绝不每 tick 全量扫描。</p>
 *
 * <p><b>不强制加载</b>：观察前必查 {@link ObservationWorld#chunkLoaded(int, int)}；未加载的格只记
 * {@code UNOBSERVED} 并进入复查集合，不读世界、不触发远端区块加载。</p>
 */
public final class ProjectionObservationService {

    /**
     * 只读观察世界端口：由真实放置世界桥适配。
     *
     * <p>调用方必须先确认区块已加载；实现方不得在未加载区块上读世界（1.7.10 服务端读越界格会惰性加载）。</p>
     */
    public interface ObservationWorld {

        /** 该水平坐标所属区块当前是否驻留内存；不得触发加载。 */
        boolean chunkLoaded(int x, int z);

        /**
         * 该格当前是否存在可信的观察事实（状态或必要组件至少有一项）。
         *
         * <p><b>未知不能当缺失</b>：返回 false 表示"世界尚未对这一格给出事实"，不是"与目标不符"。
         * 服务必须把它归入 {@code UNOBSERVED} 并等待复查，绝不能据此推断 {@code MISSING}——
         * 把未知当缺失会让进度无证据地下降并谎报全局完成。</p>
         */
        boolean observationAvailable(ObservedWorldCell cell, EffectivePlacementTarget target);

        /** 只比状态（含液体源语义），不看必要组件。 */
        boolean stateMatches(ObservedWorldCell cell, EffectivePlacementTarget target);

        /** 状态与必要组件同时匹配。 */
        boolean contentMatches(ObservedWorldCell cell, EffectivePlacementTarget target);
    }

    /** 规划结果种类；{@link #EXCLUDED} 不进入分母，{@link #PENDING} 计入待确认桶。 */
    public enum Kind { TARGET, PENDING, UNSUPPORTED, EXCLUDED }

    /** 一格的规划输入；只描述目标，不读世界。 */
    public static final class PlannedCell {

        private final Kind kind;
        private final EffectivePlacementTarget target;
        private final String source;
        private final String cause;

        private PlannedCell(Kind kind, EffectivePlacementTarget target, String source, String cause) {
            this.kind = Objects.requireNonNull(kind, "kind");
            this.target = target;
            this.source = source;
            this.cause = cause;
        }

        public static PlannedCell target(EffectivePlacementTarget target, String source) {
            return new PlannedCell(Kind.TARGET, Objects.requireNonNull(target, "target"), source, null);
        }

        /** 捕获缺失/组件未确认等"待确认"目标：参与分母但不声称满足，也不声称缺失。 */
        public static PlannedCell pending(String source, String cause) {
            return new PlannedCell(Kind.PENDING, null, source, cause);
        }

        public static PlannedCell unsupported(String source, String cause) {
            return new PlannedCell(Kind.UNSUPPORTED, null, source, cause);
        }

        /** 明确忽略 / 模式外 / 非源流体：不参与目标进度。 */
        public static PlannedCell excluded(String source, String cause) {
            return new PlannedCell(Kind.EXCLUDED, null, source, cause);
        }

        public Kind kind() { return kind; }
        public Kind getKind() { return kind; }
        public EffectivePlacementTarget target() { return target; }
        public EffectivePlacementTarget getTarget() { return target; }
        public String source() { return source; }
        public String getSource() { return source; }
        public String cause() { return cause; }
        public String getCause() { return cause; }
    }

    /**
     * 投影完整目标面：由注册表从真实投影定义 + 变换 + 模式装配；本服务只经此读取目标，不接触 World。
     *
     * <p>{@code volume} 是变换后完整目标格的线性总数（分母上界），{@code plan} 只在需要时逐格调用，
     * 因此不会因为一次读数就遍历整份蓝图。</p>
     */
    public interface TargetPlane {

        long volume();

        int worldX(long index);

        int worldY(long index);

        int worldZ(long index);

        /** @return 世界坐标对应的线性 index；不在目标面内为 -1。 */
        long indexOf(int x, int y, int z);

        /** 逐格规划；不读世界。异常由服务收敛为不支持/待确认，不得外抛终止整轮观察。 */
        PlannedCell plan(long index) throws IOException;
    }

    /** 单次推进的格预算；规划与观察共用同一计数。 */
    public static final class ObservationBudget {

        private int remaining;

        public ObservationBudget(int cells) {
            if (cells < 0) throw new IllegalArgumentException("观察预算不得为负");
            this.remaining = cells;
        }

        public int remaining() { return remaining; }

        private boolean consume() {
            if (remaining <= 0) return false;
            remaining--;
            return true;
        }
    }

    /** 授权读数：未授权时 {@code state} 为空、{@code authorized=false}，不泄露任何位置或明细。 */
    public static final class Readout {

        private final ObservedTargetState state;
        private final boolean authorized;
        private final String refusal;

        private Readout(ObservedTargetState state, boolean authorized, String refusal) {
            this.state = state;
            this.authorized = authorized;
            this.refusal = refusal;
        }

        public ObservedTargetState state() { return state; }
        public ObservedTargetState getState() { return state; }
        public boolean isAuthorized() { return authorized; }
        public boolean authorized() { return authorized; }
        public String refusal() { return refusal; }
        public String getRefusal() { return refusal; }
    }

    /** 复查周期（tick）：只把"事件缺失"的未加载格重新排队，不是每 tick 全量扫描。 */
    private static final long RECHECK_PERIOD_TICKS = 40L;

    private final Map<Long, Session> sessions = new LinkedHashMap<Long, Session>();
    private long invalidationSequence;
    private long tickCounter;
    private long roundRobinCursor;

    /** 安装/替换一个投影的观察面；重复安装先释放旧面，不叠加第二份生命周期。 */
    public synchronized void install(long projectionId, int dimension, RegionBounds region,
        TargetPlane plane, ObservationWorld world, ObservationGeneration generation) {
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(plane, "plane");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(generation, "generation");
        Session session = new Session(projectionId, dimension, region, plane, world, generation);
        session.initializeCounts();
        sessions.put(Long.valueOf(projectionId), session);
    }

    /** 释放投影观察；不影响该投影的 BUILD、材料或终结责任。 */
    public synchronized void uninstall(long projectionId) {
        sessions.remove(Long.valueOf(projectionId));
    }

    public synchronized void uninstallAll() {
        sessions.clear();
    }

    public synchronized boolean isInstalled(long projectionId) {
        return sessions.containsKey(Long.valueOf(projectionId));
    }

    /** 授权一次观察订阅；订阅未失效前该连接可按视距读取。同一连接代覆盖自身，不影响其他连接。 */
    public synchronized void subscribe(long projectionId, ProjectionSubscription subscription, RegionBounds view) {
        Objects.requireNonNull(subscription, "subscription");
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null || subscription.dimension() != session.dimension) return;
        session.authorizations.put(subscription.epoch(), new Authorization(subscription, view));
    }

    /**
     * 安装 / 重装后补授权：观察面是懒装配的，玩家登录那一刻可能还没有 session，订阅会被 {@link #subscribe}
     * 静默丢弃。装配成功后必须用本维度在线玩家的当前连接代补一次，否则读数会永久停在"没有有效订阅"。
     *
     * <p><b>按连接代补缺，不覆盖他代</b>：同一 tick 内本方法会对每个在线玩家各调用一次，判据因此只落在
     * "这一连接代自己"——只有 {@code authorizations} 中该连接代已经存在且仍 active 才返回 false；
     * 其他连接代一律新增授权，绝不覆盖任何已有授权，先登录者不因后来者失去授权。该代已有记录但已失效时，
     * 用新的 active 订阅替换它。多玩家各自授权走 {@link #subscribe}（同代覆盖自身），
     * 显式换代走 {@link #onConnectionEpoch}。</p>
     *
     * @return 本次是否建立了新的有效订阅
     */
    public synchronized boolean ensureSubscribed(long projectionId, int dimension, ConnectionEpoch epoch,
        RegionBounds view) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null || epoch == null || session.dimension != dimension) return false;
        // 只认"这一代自己"的有效授权：若判据落在"该会话已有任一有效授权"，同 tick 补多个在线玩家时
        // 只有第一个能拿到授权，其余连接代的读数会永久停在"没有有效订阅"。
        Authorization existing = session.authorization(epoch);
        if (existing != null && existing.subscription.isActive()) return false;
        session.authorizations.put(epoch, new Authorization(
            ProjectionSubscription.active(projectionId, dimension, epoch), view));
        return true;
    }

    private static ObservationInvalidation.InvalidationReason stopReason(
        ProjectionSubscription.InvalidationReason reason) {
        switch (reason) {
            case PERMISSION: return ObservationInvalidation.InvalidationReason.PERMISSION;
            case RECONNECT: return ObservationInvalidation.InvalidationReason.RECONNECT;
            case DIMENSION: return ObservationInvalidation.InvalidationReason.MOVE;
            case RULE_GENERATION: return ObservationInvalidation.InvalidationReason.RULE_GENERATION;
            default: return ObservationInvalidation.InvalidationReason.SUBSCRIPTION_STOPPED;
        }
    }

    /** 订阅停止（旧入口）：停止该投影的全部授权，当前满足读数立即失效并重新收敛；不改变材料账。 */
    public synchronized void subscriptionStopped(long projectionId, ProjectionSubscription.InvalidationReason reason) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return;
        boolean changed = false;
        for (Authorization authorization : session.authorizations.values()) {
            if (authorization.subscription.isActive()) {
                authorization.subscription.invalidate(reason);
                changed = true;
            }
        }
        if (!changed) return;
        resetFacts(session, session.generation.nextConnection(session.generation.connectionEpoch()),
            ObservationInvalidation.InvalidationReason.SUBSCRIPTION_STOPPED);
        for (Authorization authorization : session.authorizations.values()) {
            if (!authorization.subscription.isActive()) {
                authorization.invalidationCutoffSequence = session.lastInvalidationSequence;
            }
        }
    }

    /**
     * 按连接代精确停止（注册表登出 / 顶号使用）：先标记该连接代失效并保留一次终止事件，投递后移除。
     *
     * <p>仍有其他在线连接持有效授权时不得清全局事实——那些事实对其余连接仍然成立；只有最后一个
     * 授权也停止时才让当前读数重新收敛。</p>
     */
    public synchronized void subscriptionStopped(long projectionId, ConnectionEpoch epoch,
        ProjectionSubscription.InvalidationReason reason) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null || epoch == null) return;
        Authorization removed = session.authorizations.get(epoch);
        if (removed == null || !removed.subscription.isActive()) return;
        removed.subscription.invalidate(reason);
        if (session.hasActiveAuthorization()) {
            long sequence = ++invalidationSequence;
            removed.terminalInvalidation = ObservationInvalidation.projection(session.projectionId, session.dimension,
                stopReason(reason), sequence);
            removed.invalidationCutoffSequence = sequence;
            return;
        }
        resetFacts(session, session.generation.nextConnection(session.generation.connectionEpoch()),
            ObservationInvalidation.InvalidationReason.SUBSCRIPTION_STOPPED);
        for (Authorization authorization : session.authorizations.values()) {
            if (!authorization.subscription.isActive()) {
                authorization.invalidationCutoffSequence = session.lastInvalidationSequence;
            }
        }
    }

    /** 区块生命周期失效：只清理本区块与相邻区块的格，不重扫无关区域。 */
    public synchronized void invalidateChunk(long projectionId, int dimension, int chunkX, int chunkZ,
        ObservationInvalidation.InvalidationReason reason) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null || session.dimension != dimension) return;
        // 只从区块索引取目标区块与相邻 8 个区块的事实：相邻区块一并清理（关系闭包与相邻边界
        // 跨区块，只清本区块会留下旧满足读数），无关区块既不在索引里也不参与扫描。
        Set<Long> affected = session.indexedFactsAround(chunkX, chunkZ);
        for (Long index : affected) {
            session.removeFact(index.longValue());
            session.dirty.add(index);
        }
        if (!affected.isEmpty()) {
            session.generation = session.generation.nextChunk();
            session.markStateChanged();
            recordInvalidation(session, ObservationInvalidation.chunk(projectionId,
                new ObservationInvalidation.ChunkPos(dimension, chunkX, chunkZ), reason,
                ++invalidationSequence));
        }
    }

    /** 单格失效：BUILD 写后、方块事件等；重复事件按格去重。 */
    public synchronized void invalidateCell(long projectionId, int dimension, int x, int y, int z,
        ObservationInvalidation.InvalidationReason reason) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null || session.dimension != dimension) return;
        long index = session.plane.indexOf(x, y, z);
        if (index < 0L) return;
        if (index >= session.nextIndex && session.enumerated) return;
        session.removeFact(index);
        session.dirty.add(Long.valueOf(index));
        session.generation = session.generation.nextObservation();
        session.markStateChanged();
        recordInvalidation(session, ObservationInvalidation.cell(projectionId,
            new ObservationInvalidation.CellKey(dimension, x, y, z), reason, ++invalidationSequence));
    }

    /** 世界事件的全投影入口：同维度所有会话的受影响区块标脏，重复事件按格去重。 */
    public synchronized void invalidateChunkAll(int dimension, int chunkX, int chunkZ,
        ObservationInvalidation.InvalidationReason reason) {
        for (Session session : new ArrayList<Session>(sessions.values())) {
            invalidateChunk(session.projectionId, dimension, chunkX, chunkZ, reason);
        }
    }

    /** 方块事件的全投影入口：同维度所有会话的该格标脏。 */
    public synchronized void invalidateCellAt(int dimension, int x, int y, int z,
        ObservationInvalidation.InvalidationReason reason) {
        for (Session session : new ArrayList<Session>(sessions.values())) {
            invalidateCell(session.projectionId, dimension, x, y, z, reason);
        }
    }

    /** @return 该投影任一有效授权的连接代；没有有效订阅时为 null（兼容旧调用方）。 */
    public synchronized ConnectionEpoch subscribedEpoch(long projectionId) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return null;
        for (Authorization authorization : session.authorizations.values()) {
            if (authorization.subscription.isActive()) return authorization.subscription.epoch();
        }
        return null;
    }

    /** 目标代变化（MOVE / 删除 / 重新定义）：全部旧事实立即失效。 */
    public synchronized void invalidateAll(long projectionId, ObservationInvalidation.InvalidationReason reason) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return;
        resetFacts(session, session.generation.nextTarget(), reason);
    }

    /** 规则代变化：目标解释可能整体改变，旧事实不再可信。 */
    public synchronized void onRuleGeneration(long projectionId) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return;
        resetFacts(session, session.generation.nextRules(),
            ObservationInvalidation.InvalidationReason.RULE_GENERATION);
    }

    /**
     * 规则代变化：把规则代对齐到内容快照的实际修订号，而不是简单 +1。
     *
     * <p>{@code ruleGeneration} 必须与 {@code MinecraftContributions.snapshot().revision()} 相等，
     * 客户端才能用"规则代是否一致"判断事实解释是否同源；同时代次水位不回退。</p>
     */
    public synchronized void onRuleGeneration(long projectionId, long ruleRevision) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return;
        resetFacts(session, session.generation.nextRules(ruleRevision),
            ObservationInvalidation.InvalidationReason.RULE_GENERATION);
    }

    /** 连接换代（重连/顶号）：旧连接的一切事实与读数作废。 */
    public synchronized void onConnectionEpoch(long projectionId, ConnectionEpoch epoch) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return;
        resetFacts(session, session.generation.nextConnection(epoch),
            ObservationInvalidation.InvalidationReason.RECONNECT);
    }

    public synchronized ObservationGeneration generation(long projectionId) {
        Session session = sessions.get(Long.valueOf(projectionId));
        return session == null ? null : session.generation;
    }

    /**
     * 预算推进单个投影，返回本投影是否产生了新的观察事实。
     *
     * <p>先按线性序遍历完整目标面（规划 + 观察），再消费失效队列；两者共用同一格预算。</p>
     */
    public synchronized boolean advance(long projectionId, ObservationBudget budget) {
        Objects.requireNonNull(budget, "budget");
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return false;
        return advanceSession(session, budget);
    }

    /** 服务端 tick：公平轮转全部已安装投影，总预算有界。 */
    public synchronized int tick(ObservationBudget budget) {
        Objects.requireNonNull(budget, "budget");
        int sessionsConsidered = 0;
        if (sessions.isEmpty()) return 0;
        List<Session> ordered = new ArrayList<Session>(sessions.values());
        int count = ordered.size();
        int start = (int) (roundRobinCursor % count);
        roundRobinCursor++;
        for (int offset = 0; offset < count && budget.remaining() > 0; offset++) {
            Session session = ordered.get((start + offset) % count);
            if (!session.hasActiveAuthorization()) {
                continue;
            }
            sessionsConsidered++;
            if (advanceSession(session, budget)) {
                // 有进展者本 tick 交回队尾，其余公平让出由预算决定
            }
        }
        return sessionsConsidered;
    }

    private boolean advanceSession(Session session, ObservationBudget budget) {
        // 体积溢出：完整分母不可用，明确不推进、不逐格扫描，读数由 volumeOverflow 给出诊断。
        if (session.volumeOverflow != null) {
            return false;
        }
        boolean changed = false;
        // 进入推进不等于快照变化：只在真正改变事实 / 代次 / 待办 / 计数的路径置脏。
        // 零预算或空转的 tick 必须继续命中缓存快照，不得每 tick 全量物化。
        // 未加载格的周期复查：把复查集合重新排队，由同一预算消费；recheck 清空参与完成判定与诊断。
        if (++session.ticksSinceRecheck >= RECHECK_PERIOD_TICKS) {
            session.ticksSinceRecheck = 0L;
            if (session.enumerated && session.remainingRechecks == 0L) {
                session.remainingRechecks = session.plane.volume();
            }
            if (!session.recheck.isEmpty()) {
                session.dirty.addAll(session.recheck);
                session.recheck.clear();
                session.markStateChanged();
            }
        }
        flushPendingCells(session);
        while (session.nextIndex < session.plane.volume() && budget.consume()) {
            long index = session.nextIndex++;
            changed |= planAndObserve(session, index);
        }
        if (session.nextIndex >= session.plane.volume()) {
            // enumerated 参与完成判定与诊断；空目标面没有逐格路径可置脏，这里补上翻转点。
            if (!session.enumerated) session.markStateChanged();
            session.enumerated = true;
        }
        while (!session.dirty.isEmpty() && budget.consume()) {
            // 事实回调可能同步增删 dirty，迭代器只用于出队，不跨越回调。
            Iterator<Long> dirty = session.dirty.iterator();
            long index = dirty.next().longValue();
            dirty.remove();
            // dirty 清空立即改变完成判定 / 诊断。planAndObserve 对未变事实可能不置脏
            // （如出队的是没有事实的 EXCLUDED 格，removeFact 是空操作），所以按 dirty
            // 集合的可见变化单独置脏。
            if (session.dirty.isEmpty()) session.markStateChanged();
            changed |= planAndObserve(session, index);
        }
        // 宿主不一定为metadata或TE变化发事件；低频轮转只消费剩余格预算，不复制全域队列。
        while (session.remainingRechecks > 0L && budget.consume()) {
            long index = session.recheckIndex++;
            session.remainingRechecks--;
            if (session.recheckIndex >= session.plane.volume()) session.recheckIndex = 0L;
            PlannedCell plan = session.plans.get(Long.valueOf(index));
            if (plan != null && plan.kind() == Kind.TARGET) changed |= planAndObserve(session, index);
        }
        return changed;
    }

    private boolean planAndObserve(Session session, long index) {
        PlannedCell plan = session.plans.get(Long.valueOf(index));
        if (plan == null) {
            try {
                plan = session.plane.plan(index);
            } catch (IOException | RuntimeException | LinkageError failure) {
                plan = PlannedCell.unsupported("target", "无法解释该目标位置: " + failure);
            }
            if (plan == null) plan = PlannedCell.unsupported("target", "目标位置没有规划结果");
            session.plans.put(Long.valueOf(index), plan);
            if (plan.kind() == Kind.EXCLUDED) {
                // 分母上界在安装时已按完整目标面初始化；明确忽略的位置从分母剔除，
                // 不能改为"按已规划格累加"——部分预算的快照会因此漏掉尚未规划的目标。
                session.candidateCount--;
                session.excludedCount++;
            }
            // 分母分类计数属于快照内容；首次规划出的 EXCLUDED 格没有事实可增删
            // （removeFact 为空操作），必须单独置脏，否则部分推进后读数会停在旧计数。
            session.markStateChanged();
        }
        int x = session.plane.worldX(index);
        int y = session.plane.worldY(index);
        int z = session.plane.worldZ(index);
        ObservationInvalidation.CellKey cell = new ObservationInvalidation.CellKey(session.dimension, x, y, z);
        if (plan.kind() == Kind.EXCLUDED) {
            session.removeFact(index);
            return false;
        }
        if (plan.kind() == Kind.PENDING) {
            recordFact(session, index, new ObservedTargetState.CellState(cell,
                ObservedTargetState.Status.UNOBSERVED, session.generation, plan.source(), plan.cause()));
            return true;
        }
        if (plan.kind() == Kind.UNSUPPORTED) {
            recordFact(session, index, new ObservedTargetState.CellState(cell,
                ObservedTargetState.Status.UNSUPPORTED, session.generation, plan.source(), plan.cause()));
            return true;
        }
        if (!session.world.chunkLoaded(x, z)) {
            recordFact(session, index, new ObservedTargetState.CellState(cell,
                ObservedTargetState.Status.UNOBSERVED, session.generation, "chunk",
                "区块未加载，不强制加载，等待区块事件或周期复查"));
            session.recheck.add(Long.valueOf(index));
            return true;
        }
        ObservedWorldCell worldCell = new ObservedWorldCell(x, y, z);
        if (!session.world.observationAvailable(worldCell, plan.target())) {
            // 世界尚未给出任何事实（例如同区块目标面已加载但该格尚未被捕获）：这属于"未知"，
            // 必须记 UNOBSERVED 并进入复查，绝不能当作 MISSING——否则未知会被当成缺失。
            recordFact(session, index, new ObservedTargetState.CellState(cell,
                ObservedTargetState.Status.UNOBSERVED, session.generation, "world",
                "观察事实不可用，未知不能当缺失"));
            session.recheck.add(Long.valueOf(index));
            return true;
        }
        ObservedTargetState.Status status;
        String source;
        String cause = null;
        try {
            if (session.world.contentMatches(worldCell, plan.target())) {
                status = ObservedTargetState.Status.SATISFIED;
                source = "content";
            } else if (session.world.stateMatches(worldCell, plan.target())) {
                status = ObservedTargetState.Status.CONTENT_PENDING;
                source = "component";
                cause = "方块状态正确但必要组件未确认";
            } else {
                status = ObservedTargetState.Status.MISSING;
                source = "state";
                cause = "方块状态或必要组件与目标不符";
            }
        } catch (RuntimeException | LinkageError failure) {
            status = ObservedTargetState.Status.UNOBSERVED;
            source = "world";
            cause = "观察读取失败: " + failure;
        }
        recordFact(session, index, new ObservedTargetState.CellState(cell, status,
            session.generation, source, cause));
        return true;
    }

    private void flushPendingCells(Session session) {
        if (session.pendingCells.isEmpty()) return;
        for (ObservationInvalidation.CellKey cell : session.pendingCells) {
            long index = session.plane.indexOf(cell.x(), cell.y(), cell.z());
            if (index >= 0L) session.dirty.add(Long.valueOf(index));
        }
        session.pendingCells.clear();
        // pendingCells 从非空清空必然改变完成判定 / 诊断（"存在尚未归位的失效格"），必须置脏。
        session.markStateChanged();
    }

    private void resetFacts(Session session, ObservationGeneration next,
        ObservationInvalidation.InvalidationReason reason) {
        session.generation = next;
        session.clearFacts();
        session.dirty.clear();
        session.recheck.clear();
        session.pendingCells.clear();
        session.plans.clear();
        session.nextIndex = 0L;
        session.recheckIndex = 0L;
        session.remainingRechecks = 0L;
        session.enumerated = false;
        // 分母按完整目标面重置（含体积溢出诊断），不是按已扫描子集清零。
        session.initializeCounts();
        session.markStateChanged();
        recordInvalidation(session, ObservationInvalidation.projection(session.projectionId,
            session.dimension, reason, ++invalidationSequence));
    }

    private void recordFact(Session session, long index, ObservedTargetState.CellState fact) {
        ObservedTargetState.CellState previous = session.facts.get(Long.valueOf(index));
        if (previous != null) {
            boolean sameContent = previous.status() == fact.status()
                && Objects.equals(previous.source(), fact.source()) && Objects.equals(previous.cause(), fact.cause());
            if (sameContent && previous.generation().equals(fact.generation())) return;
            if (!sameContent) {
                ObservationInvalidation.CellKey cell = fact.cell();
                invalidateCell(session.projectionId, session.dimension, cell.x(), cell.y(), cell.z(),
                    ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
                session.dirty.remove(Long.valueOf(index));
                fact = new ObservedTargetState.CellState(cell, fact.status(), session.generation, fact.source(), fact.cause());
            }
        }
        session.putFact(index, fact);
    }

    private void recordInvalidation(Session session, ObservationInvalidation invalidation) {
        session.lastInvalidationSequence = invalidation.getSequence();
        // 同一投影下按格/区块合并；快照水位必须包含所有已产生的事件。
        for (int index = 0; index < session.invalidations.size(); index++) {
            if (session.invalidations.get(index).equals(invalidation)) {
                session.invalidations.set(index, invalidation);
                return;
            }
        }
        session.invalidations.add(invalidation);
        if (session.invalidations.size() > 256) {
            session.invalidations.remove(0);
        }
    }

    public synchronized List<ObservationInvalidation> drainInvalidations(long projectionId) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return Collections.emptyList();
        List<ObservationInvalidation> drained = new ArrayList<ObservationInvalidation>(session.invalidations);
        session.invalidations.clear();
        return drained;
    }

    /**
     * 按收件连接代轮询失效；不同授权各自推进游标，不能像旧的全局 drain 那样互相消费。
     * 失效历史仍受有界 coalescing 保护，若历史已被压缩，后续 View 水位会触发保守重同步。
     */
    public synchronized List<ObservationInvalidation> pollInvalidations(long projectionId,
        ConnectionEpoch epoch, int limit) {
        if (limit <= 0 || epoch == null) return Collections.emptyList();
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return Collections.emptyList();
        Authorization authorization = session.authorization(epoch);
        if (authorization == null) return Collections.emptyList();
        List<ObservationInvalidation> result = new ArrayList<ObservationInvalidation>();
        if (authorization.terminalInvalidation != null
            && authorization.terminalInvalidation.getSequence() > authorization.lastDeliveredInvalidationSequence) {
            result.add(authorization.terminalInvalidation.forConnection(epoch.value()));
            authorization.lastDeliveredInvalidationSequence = authorization.terminalInvalidation.getSequence();
            authorization.terminalInvalidation = null;
        }
        if (result.size() < limit) {
            for (ObservationInvalidation invalidation : session.invalidations) {
                if (invalidation.getSequence() <= authorization.lastDeliveredInvalidationSequence
                    || invalidation.getSequence() > authorization.invalidationCutoffSequence) continue;
                result.add(invalidation.forConnection(epoch.value()));
                authorization.lastDeliveredInvalidationSequence = invalidation.getSequence();
                if (result.size() >= limit) break;
            }
        }
        if (!authorization.subscription.isActive() && authorization.terminalInvalidation == null
            && !hasPendingInvalidation(session, authorization)) {
            session.authorizations.remove(epoch);
        }
        return result;
    }

    private static boolean hasPendingInvalidation(Session session, Authorization authorization) {
        for (ObservationInvalidation invalidation : session.invalidations) {
            if (invalidation.getSequence() > authorization.lastDeliveredInvalidationSequence
                && invalidation.getSequence() <= authorization.invalidationCutoffSequence) return true;
        }
        return false;
    }

    /** 当前连接代获准的服务端范围；返回 null 表示没有 active 授权。 */
    public synchronized RegionBounds authorizedView(long projectionId, ConnectionEpoch epoch) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null || epoch == null) return null;
        Authorization authorization = session.authorization(epoch);
        if (authorization == null || !authorization.subscription.isActive()) return null;
        return authorization.view == null ? session.region : authorization.view;
    }

    /** 玩家移动或服务端视距变化时只替换范围，不重置连接代、分页游标或事实代。 */
    public synchronized boolean updateSubscriptionView(long projectionId, ConnectionEpoch epoch,
        RegionBounds view) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null || epoch == null || view == null) return false;
        Authorization authorization = session.authorization(epoch);
        if (authorization == null || !authorization.subscription.isActive()) return false;
        authorization.view = view;
        return true;
    }

    /** @return 当前是否仍有任一连接代获得观察授权。 */
    public synchronized boolean hasActiveAuthorization(long projectionId) {
        Session session = sessions.get(Long.valueOf(projectionId));
        return session != null && session.hasActiveAuthorization();
    }

    /** 权威读数：完整分母 + 五桶；不因局部扫描宣称全局完成。 */
    public synchronized ObservedTargetState snapshot(long projectionId) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) {
            return new ObservedTargetState(projectionId, ObservationGeneration.initial(), 0L, null,
                Collections.<ObservedTargetState.CellState>emptyList(), 0, 0, false, "未安装观察面");
        }
        return snapshot(session);
    }

    private ObservedTargetState snapshot(Session session) {
        // 无变化的重复读数（登录 / 广播）直接复用同一份不可变快照，不再复制 facts、重算五桶。
        if (!session.stateDirty && session.cachedSnapshot != null) {
            return session.cachedSnapshot;
        }
        ObservedTargetState state = materializeSnapshot(session);
        session.cachedSnapshot = state;
        session.stateDirty = false;
        return state;
    }

    /** 只为授权范围物化聚合计数；范围外 cell 不得影响客户端摘要。 */
    private ObservedTargetState snapshot(Session session, RegionBounds view) {
        if (view == null || (contains(session.region, view) && contains(view, session.region))) {
            return snapshot(session);
        }
        long volume = session.plane.volume();
        if (volume < 0L || volume > Integer.MAX_VALUE) {
            return new ObservedTargetState(session.projectionId, session.generation,
                session.lastInvalidationSequence, view, Collections.<ObservedTargetState.CellState>emptyList(),
                0, 0, false, session.volumeOverflow);
        }
        List<ObservedTargetState.CellState> cells = new ArrayList<ObservedTargetState.CellState>();
        int candidateCount = 0;
        int excludedCount = 0;
        for (int index = 0; index < (int) volume; index++) {
            int x = session.plane.worldX(index);
            int y = session.plane.worldY(index);
            int z = session.plane.worldZ(index);
            if (x < view.minX() || x > view.maxX() || y < view.minY() || y > view.maxY()
                || z < view.minZ() || z > view.maxZ()) continue;
            PlannedCell plan = session.plans.get(Long.valueOf(index));
            if (plan != null && plan.kind() == Kind.EXCLUDED) {
                excludedCount++;
                continue;
            }
            candidateCount++;
            ObservedTargetState.CellState fact = session.facts.get(Long.valueOf(index));
            if (fact != null) cells.add(fact);
        }
        boolean complete = session.volumeOverflow == null && session.enumerated && session.dirty.isEmpty()
            && session.recheck.isEmpty() && session.pendingCells.isEmpty();
        String diagnostic = complete ? null : session.volumeOverflow != null
            ? session.volumeOverflow : incompleteDiagnostic(session);
        return new ObservedTargetState(session.projectionId, session.generation,
            session.lastInvalidationSequence, view, cells, candidateCount, excludedCount, complete, diagnostic);
    }

    private ObservedTargetState materializeSnapshot(Session session) {
        List<ObservedTargetState.CellState> cells =
            new ArrayList<ObservedTargetState.CellState>(session.facts.values());
        // 完成 = 目标面已完整规划过，且三类待办都为空。只看 dirty 会漏掉"等待周期复查"
        // 的未加载/未知格（recheck）与尚未归位的失效格（pendingCells）——那会把"还没看全"
        // 谎报成"已收敛完成"。
        boolean complete = session.volumeOverflow == null && session.enumerated && session.dirty.isEmpty()
            && session.recheck.isEmpty() && session.pendingCells.isEmpty();
        String diagnostic = complete ? null
            : session.volumeOverflow != null ? session.volumeOverflow : incompleteDiagnostic(session);
        return new ObservedTargetState(session.projectionId, session.generation, session.lastInvalidationSequence, session.region,
            cells, session.candidateCount, session.excludedCount, complete, diagnostic);
    }

    /** 未完成时的明确诊断：说清卡在哪一类待办，不用一句笼统的"检查中"掩盖。 */
    private static String incompleteDiagnostic(Session session) {
        if (!session.enumerated) return "目标面尚未完整规划";
        if (!session.pendingCells.isEmpty()) return "存在尚未归位的失效格";
        if (!session.dirty.isEmpty()) return "存在待复查位置";
        return "存在等待周期复查的未加载或未知位置";
    }

    /**
     * 授权读数入口：只有持有有效订阅且请求范围落在授权视距内才返回事实；否则返回空读数。
     *
     * <p>读数只含桶计数与位置分类，不含库存明细；未授权请求拿不到任何目标或库存信息。</p>
     */
    public synchronized Readout readout(long projectionId, RegionBounds view, ConnectionEpoch epoch) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) {
            return new Readout(snapshot(projectionId), false, "投影观察不存在");
        }
        Authorization authorization = session.authorization(epoch);
        if (authorization == null || !authorization.subscription.isActive()) {
            return new Readout(empty(session), false, "没有有效订阅");
        }
        ProjectionSubscription subscription = authorization.subscription;
        if (!subscription.accepts(epoch)) {
            return new Readout(empty(session), false, "连接代不匹配或订阅已失效");
        }
        if (subscription.dimension() != session.dimension) {
            return new Readout(empty(session), false, "维度不匹配");
        }
        // 授权范围按该连接代自己的授权域裁剪；未记录授权域时退回投影范围。
        RegionBounds granted = authorization.view == null ? session.region : authorization.view;
        if (view != null && !contains(granted, view)) {
            return new Readout(empty(session), false, "请求范围超出授权视距");
        }
        return new Readout(snapshot(session, view == null ? granted : view), true, null);
    }

    /**
     * 带请求代的观察：旧代请求不覆盖新事实，只返回当前权威读数并标记为过期。
     *
     * @return 当前读数；请求代为旧代时 {@code diagnostic} 会说明已丢弃旧请求
     */
    public synchronized ObservedTargetState observe(long projectionId, ObservationGeneration request,
        ObservationBudget budget) {
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null) return snapshot(projectionId);
        advanceSession(session, budget == null ? new ObservationBudget(0) : budget);
        ObservedTargetState state = snapshot(session);
        if (request != null && !session.generation.accepts(request)) {
            return new ObservedTargetState(state.projectionId(), state.generation(), state.getInvalidationSequence(), state.region(),
                state.cells(), state.candidateCount(), state.excludedCount(), state.isComplete(),
                "已丢弃旧代观察请求");
        }
        return state;
    }

    /** 按收件订阅轮转有界事实页；未规划位置明确 UNOBSERVED，忽略位置来自实际计划。 */
    public synchronized ObservationDelta delta(long projectionId, RegionBounds view, ConnectionEpoch epoch, int maxCells) {
        if (maxCells <= 0 || maxCells > ObservationDelta.MAX_STATES) {
            throw new IllegalArgumentException("逐格观察页预算超出协议限额");
        }
        Readout authorized = readout(projectionId, view, epoch);
        if (!authorized.isAuthorized()) { return null; }
        Session session = sessions.get(Long.valueOf(projectionId));
        if (session == null || session.volumeOverflow != null) { return null; }
        Authorization authorization = session.authorization(epoch);
        long volume = session.plane.volume();
        if (volume <= 0L || volume > Integer.MAX_VALUE) { return null; }
        ObservationGeneration generation = session.generation;
        ObservationDelta.Builder result = ObservationDelta.builder(projectionId)
            .generation(generation.targetGeneration(), generation.ruleGeneration(), generation.observationGeneration(),
                epoch.value(), generation.chunkEpoch(), generation.batch())
            .invalidationSequence(session.lastInvalidationSequence);
        int count = (int) Math.min(volume, maxCells);
        for (int slot = 0; slot < count; slot++) {
            int index = (int) ((authorization.nextPageIndex + (long) slot) % volume);
            int x = session.plane.worldX(index), y = session.plane.worldY(index), z = session.plane.worldZ(index);
            if (view != null && (x < view.minX() || x > view.maxX() || y < view.minY() || y > view.maxY()
                || z < view.minZ() || z > view.maxZ())) { continue; }
            PlannedCell plan = session.plans.get(Long.valueOf(index));
            ObservedTargetState.CellState fact = session.facts.get(Long.valueOf(index));
            TargetRenderState state = plan != null && plan.kind() == Kind.EXCLUDED ? TargetRenderState.IGNORED
                : fact == null ? TargetRenderState.UNOBSERVED : TargetRenderState.valueOf(fact.status().name());
            result.state(index, state);
        }
        authorization.nextPageIndex = (int) ((authorization.nextPageIndex + (long) count) % volume);
        result.complete(count >= volume);
        return result.build();
    }

    private ObservedTargetState empty(Session session) {
        return new ObservedTargetState(session.projectionId, session.generation, session.lastInvalidationSequence, session.region,
            Collections.<ObservedTargetState.CellState>emptyList(), 0, 0, false, "未授权");
    }

    /** 内层范围必须完全落在外层授权范围内。 */
    private static boolean contains(RegionBounds outer, RegionBounds inner) {
        return inner.minX() >= outer.minX() && inner.maxX() <= outer.maxX()
            && inner.minY() >= outer.minY() && inner.maxY() <= outer.maxY()
            && inner.minZ() >= outer.minZ() && inner.maxZ() <= outer.maxZ();
    }

    /** 一个投影的观察会话；值只在服务端主线程读写（调用方持锁）。 */
    private static final class Session {

        private final long projectionId;
        private final int dimension;
        private final RegionBounds region;
        private final TargetPlane plane;
        private final ObservationWorld world;
        private ObservationGeneration generation;
        private final Map<Long, ObservedTargetState.CellState> facts =
            new LinkedHashMap<Long, ObservedTargetState.CellState>();
        /**
         * 事实的区块索引：区块坐标 -> 该区块内事实的线性 index 集合。facts 的 put / remove / clear
         * 同步维护，使 {@link #indexedFactsAround(int, int)} 能只查目标区块与相邻 8 个区块，不扫描全表。
         * 桶随最后一个事实移除而释放，索引容量跟随 facts，不强制加载任何区块。
         */
        private final Map<ObservationInvalidation.ChunkPos, Set<Long>> factsByChunk =
            new LinkedHashMap<ObservationInvalidation.ChunkPos, Set<Long>>();
        private final Map<Long, PlannedCell> plans = new LinkedHashMap<Long, PlannedCell>();
        private final Set<Long> dirty = new LinkedHashSet<Long>();
        private final Set<Long> recheck = new LinkedHashSet<Long>();
        private final List<ObservationInvalidation.CellKey> pendingCells =
            new ArrayList<ObservationInvalidation.CellKey>();
        private long lastInvalidationSequence;
        private final List<ObservationInvalidation> invalidations = new ArrayList<ObservationInvalidation>();
        private long nextIndex;
        private boolean enumerated;
        private int candidateCount;
        private int excludedCount;
        private long ticksSinceRecheck;
        private long recheckIndex;
        private long remainingRechecks;
        /** 按连接代保存的有效授权：多玩家同时在线时互不覆盖。 */
        private final Map<ConnectionEpoch, Authorization> authorizations =
            new LinkedHashMap<ConnectionEpoch, Authorization>();
        /** 目标面体积超出 int 计数上限时的明确诊断；非 null 表示无法给出完整分母。 */
        private String volumeOverflow;
        /** 快照缓存脏位：任何影响快照内容的变化（事实 / 代次 / 待办 / 计数）都必须置脏。 */
        private boolean stateDirty = true;
        private ObservedTargetState cachedSnapshot;

        private Session(long projectionId, int dimension, RegionBounds region, TargetPlane plane,
            ObservationWorld world, ObservationGeneration generation) {
            this.projectionId = projectionId;
            this.dimension = dimension;
            this.region = region;
            this.plane = plane;
            this.world = world;
            this.generation = generation;
        }

        /** 标记快照缓存失效；调用方持服务锁，无需额外同步。 */
        private void markStateChanged() {
            stateDirty = true;
        }

        /**
         * 按完整目标面初始化分母上界：candidateCount = 完整体积，明确忽略的格在首次规划时再从中剔除。
         *
         * <p>不能等扫描到才累加分母——部分预算的快照会漏掉尚未规划的目标，把"还没看"说成"不存在"。
         * 体积超出 int 计数上限时不得静默截断，置 {@link #volumeOverflow} 由读数给出明确诊断。</p>
         */
        private void initializeCounts() {
            candidateCount = 0;
            excludedCount = 0;
            long volume = plane.volume();
            if (volume < 0L || volume > Integer.MAX_VALUE) {
                volumeOverflow = "目标面体积 " + volume + " 超出观察计数上限，完整分母不可用";
                return;
            }
            volumeOverflow = null;
            candidateCount = (int) volume;
        }

        private boolean hasActiveAuthorization() {
            for (Authorization authorization : authorizations.values()) {
                if (authorization.subscription.isActive()) return true;
            }
            return false;
        }

        private Authorization authorization(ConnectionEpoch epoch) {
            return epoch == null ? null : authorizations.get(epoch);
        }

        private ObservationInvalidation.ChunkPos chunkOf(ObservationInvalidation.CellKey cell) {
            return new ObservationInvalidation.ChunkPos(dimension, cell.x() >> 4, cell.z() >> 4);
        }

        private void indexFact(long index, ObservationInvalidation.CellKey cell) {
            ObservationInvalidation.ChunkPos key = chunkOf(cell);
            Set<Long> bucket = factsByChunk.get(key);
            if (bucket == null) {
                bucket = new LinkedHashSet<Long>();
                factsByChunk.put(key, bucket);
            }
            bucket.add(Long.valueOf(index));
        }

        private void unindexFact(long index, ObservationInvalidation.CellKey cell) {
            ObservationInvalidation.ChunkPos key = chunkOf(cell);
            Set<Long> bucket = factsByChunk.get(key);
            if (bucket == null) return;
            bucket.remove(Long.valueOf(index));
            if (bucket.isEmpty()) factsByChunk.remove(key);
        }

        /** 记录 / 替换一格事实，同步区块索引并让快照缓存失效。 */
        private void putFact(long index, ObservedTargetState.CellState fact) {
            ObservedTargetState.CellState previous = facts.put(Long.valueOf(index), fact);
            if (previous != null) unindexFact(index, previous.cell());
            indexFact(index, fact.cell());
            markStateChanged();
        }

        /** 移除一格事实，同步区块索引；不存在时为无操作。 */
        private void removeFact(long index) {
            ObservedTargetState.CellState removed = facts.remove(Long.valueOf(index));
            if (removed == null) return;
            unindexFact(index, removed.cell());
            markStateChanged();
        }

        private void clearFacts() {
            if (facts.isEmpty() && factsByChunk.isEmpty()) return;
            facts.clear();
            factsByChunk.clear();
            markStateChanged();
        }

        /** 目标区块及相邻 8 个区块内的事实 index 集合；无关区块不参与扫描。 */
        private Set<Long> indexedFactsAround(int chunkX, int chunkZ) {
            Set<Long> indices = new LinkedHashSet<Long>();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Set<Long> bucket = factsByChunk.get(
                        new ObservationInvalidation.ChunkPos(dimension, chunkX + dx, chunkZ + dz));
                    if (bucket != null) indices.addAll(bucket);
                }
            }
            return indices;
        }
    }

    /** 一次连接代的授权：订阅生命周期与授予该连接的请求范围。 */
    private static final class Authorization {
        private final ProjectionSubscription subscription;
        private RegionBounds view;
        private int nextPageIndex;
        private long lastDeliveredInvalidationSequence;
        private long invalidationCutoffSequence = Long.MAX_VALUE;
        private ObservationInvalidation terminalInvalidation;

        private Authorization(ProjectionSubscription subscription, RegionBounds view) {
            this.subscription = subscription;
            this.view = view;
        }
    }
}
