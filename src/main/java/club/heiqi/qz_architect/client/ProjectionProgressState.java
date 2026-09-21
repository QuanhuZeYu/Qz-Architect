package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 当前目标的观测生命周期；投影视图是运行状态真源，操作回执只回答该次请求。
 *
 * <p><b>新鲜度由运行身份判定，不由时间先后猜</b>：同一份投影可以被连续填充多次。没有身份时，
 * 上一轮迟到的进度帧会被画到这一轮上——玩家看到"已经建到 80%"的假象。身份把"这条读数属于哪一次运行"
 * 变成可判定的事实，而不是靠"它到得晚所以更新"。</p>
 *
 * <p><b>这里只做判定，不产生读数</b>：服务端是唯一真源（视图 + 可靠回执 + 可丢进度帧），
 * 客户端不自行推断相位或计数。</p>
 */
public final class ProjectionProgressState {

    public static final long STALE_NANOS = 5_000_000_000L;
    private long target;
    private View view;
    private RunSnapshot reading;
    /** 当前认定的在途运行；null ＝ 现在没有可归属的运行（终态、或还没建立身份）。 */
    private RunIdentity currentRun;
    /** 最近一次运行终态；没有过终态时为 null。 */
    private RunOutcome lastOutcome;
    private long receivedAt;
    private int latestSequence = -1;
    private boolean requestPending;

    public void select(long id) {
        if (target != id) {
            target = id;
            reading = null;
            lastOutcome = null;
            requestPending = false;
            // 运行身份从视图恢复：同一次运行内切换目标再切回来，不该把这次运行弄丢。
            // 取不到就置空而不沿用上一个目标的身份——认错身份比暂时认不出更危险，随后的视图会补上
            currentRun = runOf(id);
            // **序号水位刻意不清**：它是跨运行的水位，迟到帧无论属于哪一次运行都必须被挡住。
            // 清掉它等于给"上一轮迟到很久的帧"重新开门。
        }
    }

    public void updateView(View next) {
        RunIdentity previousRun = currentRun;
        ProjectionState previous = stateOf(target);
        view = next;
        ProjectionState current = stateOf(target);
        RunIdentity nextRun = runOf(target);
        // **档位没变、运行换了也要作废读数**：连着两次填充都停在 BUILDING，只比档位就会把上一轮的
        // 读数留在面板上——这正是本批要消灭的"旧尝试污染新运行"。所以判据是运行身份而不只是档位。
        // 视图没给出身份时不当作"运行换了"：那是观测缺口，不是新运行。
        boolean runChanged = nextRun != null && !sameRun(previousRun, nextRun);
        if (previous != current || !isInFlight(current) || runChanged) {
            reading = null;
        }
        if (isInFlight(current)) {
            // 视图是运行身份的真源：作业刚建立身份、realtime 帧还没到时，客户端也要能认出这次运行。
            // **视图没给出身份时保留原身份**：服务端读不出快照会返回"没有在途运行"，若照此清掉身份，
            // 这次运行的 realtime 帧会被全部拒收，而运行期间并没有周期性的视图广播，直到该运行结束
            // 都不会恢复——一次读数失败会被放大成"整轮 HUD 空白"。
            if (nextRun != null) {
                currentRun = nextRun;
            }
            requestPending = false;
        } else {
            currentRun = null;
            if (current == null) {
                requestPending = false;
            }
        }
    }

    private static boolean sameRun(RunIdentity left, RunIdentity right) {
        return left == null ? right == null : left.sameRun(right);
    }

    /** 发送成功只说明请求在路上，不能显示成服务端已经开始建造。 */
    public void requested(long id) {
        if (target == id && !isInFlight(stateOf(id))) {
            requestPending = true;
        }
    }

    /**
     * 回执到达。
     *
     * <p><b>三种回执的处置刻意不同</b>：</p>
     * <ul>
     *   <li><b>受理帧</b>（有身份、非终态）：把目标绑到这次运行上；</li>
     *   <li><b>运行终态帧</b>（带 outcome）：这次运行结束了，读数与身份一起作废，终态载荷留给界面；</li>
     *   <li><b>拒绝帧</b>（没有身份）：<b>什么都不动</b>。它回答的是"你这次请求没被接下"，
     *       而不是"正在跑的那次运行结束了"——旧实现据此终结当前作业，于是一次被拒的重复填充
     *       会让 HUD 上的进度凭空消失。</li>
     * </ul>
     *
     * <p>回执答复的不是当前目标时同样不动：运行只由可靠视图与自己那次运行的回执终结。</p>
     */
    public void receipt(Receipt receipt) {
        if (receipt == null || receipt.getProjectionId() != target) {
            return;
        }
        requestPending = false;
        RunOutcome outcome = receipt.getOutcome();
        if (outcome != null) {
            currentRun = null;
            reading = null;
            lastOutcome = outcome;
            return;
        }
        RunIdentity accepted = receipt.getRun();
        if (accepted != null && !receipt.isSettled()) {
            currentRun = accepted;
        }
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
        // 复用 realtime 信封的序号；保留跨目标/跨请求的水位，不能用相位 ordinal 排序：
        // 新一轮建造允许再次从预检开始
        if (latestSequence >= 0) {
            long distance = ((long) sequence - latestSequence) & Integer.MAX_VALUE;
            if (distance == 0L || distance >= (1L << 30)) {
                return false;
            }
        }
        latestSequence = sequence;
        RunIdentity identity = snapshot.getIdentity();
        if (identity.getProjectionId() != target) {
            return false;
        }
        // **身份不匹配即拒**：别次运行的帧、上一代服务端的帧都在这里被挡住。运行终态后 currentRun
        // 为 null，因此“已终态的 run 收到新序号”天然被拒——不需要额外的复活判据。
        if (currentRun == null || !currentRun.sameRun(identity)) {
            return false;
        }
        if (!operationMatchesState(identity.getOperation(), stateOf(target))) {
            return false;
        }
        reading = snapshot;
        receivedAt = now;
        return true;
    }

    /** @return 最近一次运行终态；没有过终态时为 null */
    public RunOutcome outcome() {
        return lastOutcome;
    }

    public RunSnapshot reading() {
        return reading;
    }

    public boolean isStale(long now) {
        return reading != null && now - receivedAt >= STALE_NANOS;
    }

    public boolean isAwaiting() {
        return reading == null && isInFlight(stateOf(target));
    }

    public boolean isRequestPending() {
        return requestPending;
    }

    public void clear() {
        target = 0;
        view = null;
        reading = null;
        currentRun = null;
        lastOutcome = null;
        requestPending = false;
        latestSequence = -1;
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

    private RunIdentity runOf(long id) {
        if (view != null) {
            for (ProjectionReadout row : view.getProjections()) {
                if (row.getId() == id) {
                    RunSnapshot run = row.getRun();
                    return run == null ? null : run.getIdentity();
                }
            }
        }
        return null;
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
}
