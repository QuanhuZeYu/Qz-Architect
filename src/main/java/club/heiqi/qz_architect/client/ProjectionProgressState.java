package club.heiqi.qz_architect.client;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 每个投影各自的运行观测状态：谁在跑、跑到哪、是不是已经结束。
 *
 * <p><b>为什么状态归投影、不归"当前目标"</b>：同一份投影会被连续填充、移除、移动多次，玩家还会在投影之间
 * 来回切换查看。状态若只留一份给当前目标，切走再切回就只能从缓存视图重建身份——那是拿一份可能过期的
 * 观测去复活一次已经结束的运行。状态归投影之后，切换目标就只是换看谁。</p>
 *
 * <p><b>为什么需要"水位"而不只是"身份相等"</b>：相等只能回答"这条读数是不是这一次运行"，回答不了
 * "它是不是比我已经知道的更旧"。可靠通道与可丢通道的到达顺序并不保证：旧运行的终态帧、旧查询带回来的
 * 视图、旧运行的受理帧，都可能在新运行开始之后才到。没有单调水位，它们会逐个把新运行打掉——
 * 玩家看到"进度消失""卡在上一轮读数"。因此这里为每个投影保留 {@code epoch} 与已见最大 {@code attempt}，
 * 并规定<b>低 attempt 永不覆盖高 attempt、同一次运行一旦终态不得复活</b>。</p>
 *
 * <p><b>epoch 只由可靠通道建立</b>：进程世代一变，跨世代的序号水位就没有可比性。所以 realtime 帧
 * 必须匹配一个已经由视图或回执建立起来的 epoch，自己不能凭空建立世代；建立之后旧世代的帧一律拒收，
 * 且换代会在该投影上重置序号水位——否则新世代从 0 重新编号的帧会被旧世代的高水位挡住。</p>
 *
 * <p><b>这里只做判定，不产生读数</b>：服务端是唯一真源（可靠视图 + 可靠回执 + 可丢进度帧），
 * 客户端不自行推断相位或计数。</p>
 */
public final class ProjectionProgressState {

    public static final long STALE_NANOS = 5_000_000_000L;

    /** epoch 尚未建立：realtime 帧不能自己建立一个世代。 */
    private static final int NO_EPOCH = 0;

    /** 观察目标；0 表示没有目标。 */
    private long target;
    /** 最近一次可靠视图；只用来查投影档位，运行事实存在 {@link Track} 里。 */
    private View view;
    private final Map<Long, Track> tracks = new HashMap<Long, Track>();

    /**
     * 选择观察目标。
     *
     * <p><b>只换看谁，不重建事实</b>：每个投影的运行状态本来就各自保存，因此切走再切回看到的是它自己的
     * 状态，而不是从一份缓存视图里重新推断出来的身份——后者正是"切走再切回复活已终态运行"的来源。</p>
     */
    public void select(long id) {
        target = id;
    }

    /**
     * 可靠视图到达（S2C 观测域，权威）。
     *
     * <p>视图是"换代"和"新运行"这两个事实的可靠来源，因此它是这里仅有的两个能建立 epoch 的入口之一
     * （另一个是受理与终态回执）。每一项都走<b>同一个采纳入口</b>：</p>
     * <ul>
     *   <li>带活动运行快照 ⇒ 采纳身份，并把这份快照<b>直接当作一次有效读数</b>：可靠查询因此能恢复面板，
     *       而不是只能干等 realtime 帧（realtime 是可丢的，查询才是可靠通道）；</li>
     *   <li>带终态载荷 ⇒ 采纳身份并标记终态，终态原因与首失败从此可查；</li>
     *   <li>两者都没有 ⇒ 这条投影当前没有运行信息，<b>不改变</b>已知事实，更不能用旧身份顶上。</li>
     * </ul>
     */
    public void updateView(View next) {
        if (next == null) {
            return;
        }
        view = next;
        long now = System.nanoTime();
        for (ProjectionReadout row : next.getProjections()) {
            Track track = trackOf(row.getId());
            RunSnapshot run = row.getRun();
            RunOutcome outcome = row.getOutcome();
            if (outcome != null) {
                if (adoptRun(track, outcome.getIdentity())) {
                    finish(track, outcome);
                }
                continue;
            }
            if (isInFlight(row.getState())) {
                if (run != null) {
                    if (adoptRun(track, run.getIdentity())) {
                        track.reading = run;
                        track.receivedAt = now;
                    }
                } else if (row.getIdentity() != null) {
                    // 读数读不出来但身份在：仍然采纳身份，保留已有读数。
                    // 这正是"身份不依赖快照读取成功"——一次读数失败不该让这次运行从客户端消失
                    adoptRun(track, row.getIdentity());
                }
                // 连身份都没有：这是观测缺口，不是"运行换了"，保留已知事实而不是清空
                continue;
            }
            // 档位已经离开在途：这份投影确实没有执行器在动了，活动读数与身份一并作废
            clearActivity(track);
        }
        // 视图是投影的权威清单：已经不在清单里的投影，其运行状态一并丢弃（否则会随会话无界增长）
        Iterator<Map.Entry<Long, Track>> entries = tracks.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<Long, Track> entry = entries.next();
            if (!containsProjection(next, entry.getKey().longValue())) {
                entries.remove();
            }
        }
    }

    /** 发送成功只说明请求在路上，不能显示成服务端已经开始建造。 */
    public void requested(long id) {
        if (target == id && !isInFlight(stateOf(id))) {
            Track track = trackOf(id);
            track.requestPending = true;
        }
    }

    /**
     * 回执到达。
     *
     * <p><b>三种回执的处置刻意不同</b>：</p>
     * <ul>
     *   <li><b>受理帧</b>（有身份、非终态）：采纳这次运行——采纳入口会同时作废旧读数与旧终态；</li>
     *   <li><b>终态帧</b>（带 outcome）：这次运行结束了；但<b>只有当它确实是当前或更新的运行时</b>
     *       才允许终结——旧运行的终态帧不能杀死新运行；</li>
     *   <li><b>拒绝帧</b>（既无身份也无终态）：<b>什么都不动</b>。它回答的是"你这次请求没被接下"，
     *       不是"正在跑的那次运行结束了"；照旧实现那样据此终结当前作业，一次被拒的重复请求
     *       就会让面板上的进度凭空消失。</li>
     * </ul>
     *
     * @return 这条回执是否被采纳为<b>当前运行的运行事实</b>。false 有两种含义，调用方要分开看：
     *         "这是一条请求级结论（拒绝）"，或"它属于一次更旧/已结束的运行"。后者<b>不该</b>拿去更新
     *         当前运行的反馈与失败原因——那正是把旧结论贴到新运行上。
     */
    public boolean receipt(Receipt receipt) {
        if (receipt == null) {
            return false;
        }
        Track track = trackOf(receipt.getProjectionId());
        track.requestPending = false;
        RunOutcome outcome = receipt.getOutcome();
        if (outcome != null) {
            if (adoptRun(track, outcome.getIdentity())) {
                finish(track, outcome);
                return true;
            }
            return false;
        }
        RunIdentity accepted = receipt.getRun();
        if (accepted != null && !receipt.isSettled()) {
            return adoptRun(track, accepted);
        }
        return false;
    }

    /**
     * 接收一帧 realtime 读数。
     *
     * @param snapshot 运行快照
     * @param sequence realtime 信封序号（服务端全局递增，MAX_VALUE 后回到 0）
     * @param now      当前纳秒时刻
     * @return 是否被采纳
     */
    public boolean receive(RunSnapshot snapshot, int sequence, long now) {
        if (snapshot == null || sequence < 0) {
            return false;
        }
        RunIdentity identity = snapshot.getIdentity();
        Track track = trackOf(identity.getProjectionId());
        if (track.epoch == NO_EPOCH || identity.getEpoch() != track.epoch) {
            // 世代还没建立，或这条读数属于已经过去的世代：可丢通道不得自己建立事实
            return false;
        }
        if (track.terminal || identity.getAttempt() != track.attempt) {
            // 已终态的运行不可复活；不是当前运行（更旧、或尚未被可靠通道采纳的更新）的帧一律拒。
            // **水位只在采纳之后推进**：被拒的帧不该替当前运行抬高水位。
            return false;
        }
        if (track.sequence >= 0) {
            long distance = ((long) sequence - track.sequence) & Integer.MAX_VALUE;
            if (distance == 0L || distance >= (1L << 30)) {
                return false;
            }
        }
        if (!operationMatchesState(identity.getOperation(), stateOf(identity.getProjectionId()))) {
            return false;
        }
        track.sequence = sequence;
        track.reading = snapshot;
        track.receivedAt = now;
        return true;
    }

    /** @return 当前目标最近一次运行终态；没有过终态时为 null */
    public RunOutcome outcome() {
        Track track = tracks.get(Long.valueOf(target));
        return track == null ? null : track.outcome;
    }

    /** @return 当前目标的最近一次读数；无则 null */
    public RunSnapshot reading() {
        Track track = tracks.get(Long.valueOf(target));
        return track == null ? null : track.reading;
    }

    public boolean isStale(long now) {
        Track track = tracks.get(Long.valueOf(target));
        return track != null && track.reading != null && now - track.receivedAt >= STALE_NANOS;
    }

    public boolean isAwaiting() {
        Track track = tracks.get(Long.valueOf(target));
        return track != null && track.reading == null && !track.terminal && isInFlight(stateOf(target));
    }

    public boolean isRequestPending() {
        Track track = tracks.get(Long.valueOf(target));
        return track != null && track.requestPending;
    }

    public void clear() {
        target = 0L;
        view = null;
        tracks.clear();
    }

    /**
     * 采纳一次可靠来源给出的运行身份。
     *
     * @return 是否应当把随身份一起到达的观测计入这次运行
     *         （false ＝ 它属于一次更旧的运行，或属于一次已经终态的运行，必须丢弃）
     */
    private static boolean adoptRun(Track track, RunIdentity incoming) {
        if (incoming == null) {
            return false;
        }
        if (track.epoch == NO_EPOCH || incoming.getEpoch() != track.epoch) {
            // 可靠通道有序：epoch 不同就是换届（进程重启、换服）。跨世代的身份与序号水位没有可比性，
            // 整条状态从头开始，旧世代此后一律拒收。
            reset(track, incoming.getEpoch());
            track.attempt = incoming.getAttempt();
            return true;
        }
        if (incoming.getAttempt() < track.attempt) {
            return false;
        }
        if (incoming.getAttempt() == track.attempt) {
            return !track.terminal;
        }
        // 更新的运行：上一次运行的读数与终态都不再属于当前事实
        track.attempt = incoming.getAttempt();
        track.terminal = false;
        track.outcome = null;
        track.reading = null;
        track.receivedAt = 0L;
        track.sequence = -1;
        return true;
    }

    private static void reset(Track track, int epoch) {
        track.epoch = epoch;
        track.attempt = 0L;
        track.terminal = false;
        track.outcome = null;
        track.reading = null;
        track.receivedAt = 0L;
        track.sequence = -1;
        track.requestPending = false;
    }

    /** 该投影已经不在途：把"有运行"的一切痕迹清掉（终态载荷与身份由后续的终态帧或视图给出）。 */
    private static void clearActivity(Track track) {
        track.attempt = 0L;
        track.terminal = false;
        track.outcome = null;
        track.reading = null;
        track.receivedAt = 0L;
        track.sequence = -1;
        track.requestPending = false;
    }

    private static void finish(Track track, RunOutcome outcome) {
        track.terminal = true;
        track.outcome = outcome;
        track.reading = null;
        track.receivedAt = 0L;
        track.requestPending = false;
    }

    private Track trackOf(long id) {
        Long key = Long.valueOf(id);
        Track track = tracks.get(key);
        if (track == null) {
            track = new Track();
            tracks.put(key, track);
        }
        return track;
    }

    private static boolean containsProjection(View view, long id) {
        for (ProjectionReadout row : view.getProjections()) {
            if (row.getId() == id) {
                return true;
            }
        }
        return false;
    }

    /**
     * 运行由哪类操作发起，必须与投影当前档位一致。
     *
     * <p>它取代了旧的"按子相位白名单"判据：子相位名在三种作业里重叠（{@code ROLLBACK} 谁都有），
     * 而 {@code operation} 是身份自带的、不会歧义的事实。{@code MARKED / COMPLETE} 没有在途运行，
     * 因此不接受任何帧。</p>
     */
    private static boolean operationMatchesState(int operation, ProjectionState state) {
        if (state == ProjectionState.BUILDING) {
            return operation == Operation.FILL.getCode();
        }
        if (state == ProjectionState.REMOVING) {
            return operation == Operation.REMOVE.getCode();
        }
        if (state == ProjectionState.MOVING) {
            return operation == Operation.MOVE.getCode();
        }
        return false;
    }

    private ProjectionState stateOf(long id) {
        if (view != null) {
            for (ProjectionReadout row : view.getProjections()) {
                if (row.getId() == id) {
                    return row.getState();
                }
            }
        }
        return null;
    }

    private static boolean isInFlight(ProjectionState state) {
        return state == ProjectionState.BUILDING
            || state == ProjectionState.REMOVING || state == ProjectionState.MOVING;
    }

    /** 一份投影的运行观测状态；{@code epoch} 未建立时 {@code attempt} 不参与比较。 */
    private static final class Track {

        private int epoch = NO_EPOCH;
        private long attempt;
        /** 当前 attempt 是否已收到终态；终态之后不得再被任何通道复活。 */
        private boolean terminal;
        private RunOutcome outcome;
        private RunSnapshot reading;
        private long receivedAt;
        /** realtime 序号水位；-1 ＝ 该运行还没有可比较的读数。 */
        private int sequence = -1;
        private boolean requestPending;
    }
}
