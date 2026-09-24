package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;

/**
 * 把服务端投影读数投影成面板所需的阶段和阻塞语义。
 *
 * <p>这里只做纯判断，不保存客户端状态，也不发送操作请求；面板因此不会因为按钮点击
 * 自己制造一个“已完成”或“正在建造”的事实。</p>
 */
public final class PlacementPanelState {

    private PlacementPanelState() {}

    public enum Stage {
        UNKNOWN,
        READY,
        RUNNING,
        WAITING_MATERIAL,
        WAITING_CHUNKS,
        FAILED,
        COMPLETE,
        MOVING,
        CLOSING
    }

    public enum Blocker {
        NONE,
        MATERIALS,
        CHUNKS,
        PLACEMENT_FAILURE,
        UNKNOWN
    }

    public static Stage stageOf(ProjectionReadout readout, boolean moving) {
        if (readout == null) {
            return Stage.UNKNOWN;
        }
        if (moving) {
            return Stage.MOVING;
        }
        if (readout.getState() == ProjectionState.CLOSING) {
            return Stage.CLOSING;
        }
        RunSnapshot run = readout.getRun();
        if (run != null) {
            if (run.getWait() == RunWait.MATERIALS) {
                return Stage.WAITING_MATERIAL;
            }
            if (run.getWait() == RunWait.CHUNKS) {
                return Stage.WAITING_CHUNKS;
            }
            if (run.getPhase() == RunPhase.FAILED || run.getPhase() == RunPhase.PARTIAL_ERROR
                || run.getPhase() == RunPhase.INTERRUPTED || run.getPhase() == RunPhase.CANCELLED) {
                return Stage.FAILED;
            }
            return Stage.RUNNING;
        }
        if (readout.getOutcome() != null) {
            RunPhase phase = readout.getOutcome().getPhase();
            if (phase == RunPhase.DONE || phase == RunPhase.COMPLETE_WITH_SKIPS) {
                return Stage.COMPLETE;
            }
            if (phase.isTerminal()) {
                return Stage.FAILED;
            }
        }
        if (readout.getState() == ProjectionState.COMPLETE) {
            return Stage.COMPLETE;
        }
        if (readout.getState() == ProjectionState.MARKED) {
            return Stage.READY;
        }
        if (readout.getState() == ProjectionState.BUILDING
            || readout.getState() == ProjectionState.SUPPLYING) {
            return Stage.RUNNING;
        }
        return Stage.UNKNOWN;
    }

    public static Blocker blockerOf(RunSnapshot run, ResultDetail failure) {
        if (run != null) {
            if (run.getWait() == RunWait.MATERIALS) {
                return Blocker.MATERIALS;
            }
            if (run.getWait() == RunWait.CHUNKS) {
                return Blocker.CHUNKS;
            }
        }
        if (failure != null && failure.getKind() != ResultDetail.Kind.NONE) {
            return Blocker.PLACEMENT_FAILURE;
        }
        return run == null ? Blocker.UNKNOWN : Blocker.NONE;
    }

    public static boolean canStartBuild(ProjectionReadout readout) {
        return readout != null && readout.getState() == ProjectionState.MARKED
            && readout.getRun() == null && readout.getState() != ProjectionState.CLOSING;
    }

    public static boolean canRetryBuild(RunSnapshot run) {
        return run != null && run.getPhase().isTerminal()
            && run.getPhase() != RunPhase.DONE
            && run.getPhase() != RunPhase.COMPLETE_WITH_SKIPS;
    }

    public static boolean canMoveProjection(ProjectionReadout readout, boolean moving) {
        if (readout == null || moving || readout.getState() == ProjectionState.CLOSING) {
            return false;
        }
        return readout.getRun() == null;
    }
}
