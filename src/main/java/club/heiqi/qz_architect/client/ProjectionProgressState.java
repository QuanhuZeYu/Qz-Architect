package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/** 当前目标的观测生命周期；投影视图是运行状态真源，操作回执只回答该次请求。 */
public final class ProjectionProgressState {

    public static final long STALE_NANOS = 5_000_000_000L;
    private long target;
    private View view;
    private Progress reading;
    private long receivedAt;
    private int latestSequence = -1;
    private boolean requestPending;

    public void select(long id) {
        if (target != id) {
            target = id;
            reading = null;
            requestPending = false;
        }
    }

    public void updateView(View next) {
        ProjectionState previous = stateOf(target);
        view = next;
        ProjectionState current = stateOf(target);
        if (previous != current || !isInFlight(current)) {
            reading = null;
        }
        if (isInFlight(current) || current == null) {
            requestPending = false;
        }
    }

    /** 发送成功只说明请求在路上，不能显示成服务端已经开始建造。 */
    public void requested(long id) {
        if (target == id && !isInFlight(stateOf(id))) {
            requestPending = true;
        }
    }

    /**
     * settled 也可能是 STATE_NOT_ALLOWED 等请求拒绝，不能据此终结原先仍在运行的作业。
     * 作业结束/取消/接管统一由服务端的可靠投影视图表达。
     */
    public void receipt(long id) {
        if (target == id) {
            requestPending = false;
        }
    }

    public boolean receive(Progress progress, int sequence, long now) {
        if (sequence < 0) {
            return false;
        }
        // 复用 realtime 信封的序号；服务端全局递增并在 MAX_VALUE 后回到 0。
        // 保留跨目标/跨请求的水位，不能用相位 ordinal 排序：新一轮建造允许再次从预检开始。
        if (latestSequence >= 0) {
            long distance = ((long) sequence - latestSequence) & Integer.MAX_VALUE;
            if (distance == 0L || distance >= (1L << 30)) {
                return false;
            }
        }
        latestSequence = sequence;
        if (progress.getProjectionId() != target) {
            return false;
        }
        ProjectionState state = stateOf(target);
        ProgressStage phase = progress.getStage();
        boolean rollback = phase == ProgressStage.ROLLBACK || phase == ProgressStage.ROLLBACK_FINALIZE
            || phase == ProgressStage.ROLLBACK_VERIFY || phase == ProgressStage.ROLLBACK_NOTIFY;
        boolean allowed = state == ProjectionState.BUILDING
            ? phase != ProgressStage.REMOVE && phase != ProgressStage.MOVE
            : state == ProjectionState.REMOVING ? phase == ProgressStage.REMOVE || rollback
            : state == ProjectionState.MOVING ? phase == ProgressStage.MOVE || phase == ProgressStage.PREFLIGHT || rollback
            : false;
        if (!allowed) {
            return false;
        }
        reading = progress;
        receivedAt = now;
        return true;
    }

    public Progress reading() {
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
        requestPending = false;
        latestSequence = -1;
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
        return state == ProjectionState.BUILDING || state == ProjectionState.REMOVING || state == ProjectionState.MOVING;
    }
}
