package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/** 防止重复操作隐藏在途作业、旧帧冻结新作业以及断线残留。 */
public class ProjectionProgressStateTest {

    @Test
    public void rejectedRequestDoesNotHideActiveJobAndViewEndsIt() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.updateView(new View(Arrays.asList(row(1, ProjectionState.BUILDING), row(2, ProjectionState.BUILDING))));
        state.select(1);
        Progress first = reading(1, ProgressStage.SNAPSHOT, 2);
        assertTrue(state.receive(first, 10, 100));
        state.requested(1);
        state.receipt(1); // STATE_NOT_ALLOWED/OWNER_ONLY 的请求回执不等于当前作业结束。
        assertSame(first, state.reading());
        assertTrue(state.receive(first, 11, 200));
        state.select(2);
        assertNull(state.reading());
        assertFalse(state.receive(first, 12, 300));
        state.select(1);
        assertFalse(state.receive(first, 11, 400));
        assertTrue(state.receive(first, 13, 500));
        state.updateView(view(ProjectionState.COMPLETE));
        assertNull(state.reading());
        assertFalse(state.receive(first, 14, 600));
        state.updateView(view(ProjectionState.BUILDING));
        assertFalse(state.receive(first, 13, 700));
        Progress next = reading(1, ProgressStage.PREFLIGHT, 0);
        assertTrue(state.receive(next, 15, 800));
        state.clear();
        assertNull(state.reading());
        assertFalse(state.receive(first, 16, 900));
    }

    @Test
    public void duplicateFramesCannotRefreshStaleReadingButNewHeartbeatCan() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING));
        assertTrue(state.isAwaiting());
        Progress reading = reading(1, ProgressStage.APPLY, 2);
        assertTrue(state.receive(reading, 100, 100));
        long expired = 100 + ProjectionProgressState.STALE_NANOS;
        assertFalse(state.isStale(expired - 1));
        assertTrue(state.isStale(expired));
        assertFalse(state.receive(reading, 100, expired));
        assertTrue(state.isStale(expired));
        assertSame(reading, state.reading());
        assertFalse(state.receive(reading(1, ProgressStage.SNAPSHOT, 9), 99, expired));
        assertTrue(state.receive(reading, 101, expired));
        assertFalse(state.isStale(expired));
        // 新序号才是真正的新事实；上一轮的高阶段不能永久阻塞重新开始的低阶段。
        assertTrue(state.receive(reading(1, ProgressStage.PREFLIGHT, 0), 102, expired + 1));
    }

    @Test
    public void requestAndTakeoverKeepDistinctLifecycles() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.MARKED));
        state.requested(1);
        assertTrue(state.isRequestPending());
        assertFalse(state.isAwaiting());
        state.receipt(1);
        assertFalse(state.isRequestPending());
        state.updateView(view(ProjectionState.BUILDING));
        assertTrue(state.receive(reading(1, ProgressStage.APPLY, 2), 1, 0));
        state.receipt(1); // 接管请求回执不能封住新作业。
        state.updateView(view(ProjectionState.MOVING));
        assertNull(state.reading());
        assertTrue(state.receive(reading(1, ProgressStage.PREFLIGHT, 0), 2, 1));
        assertTrue(state.receive(reading(1, ProgressStage.MOVE, 2), 3, 2));
        assertTrue(state.receive(reading(1, ProgressStage.ROLLBACK, 1), 4, 3));
        state.updateView(view(ProjectionState.REMOVING));
        assertTrue(state.receive(reading(1, ProgressStage.REMOVE, 2), 5, 4));
        assertTrue(state.receive(reading(1, ProgressStage.ROLLBACK_FINALIZE, 1), 6, 5));
        state.updateView(new View(Collections.<ProjectionReadout>emptyList()));
        assertNull(state.reading());
    }

    @Test
    public void realtimeSequenceWrapAndReconnectRemainUsable() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING));
        Progress reading = reading(1, ProgressStage.SNAPSHOT, 0);
        assertTrue(state.receive(reading, Integer.MAX_VALUE, 0));
        assertTrue(state.receive(reading, 0, 1));
        assertFalse(state.receive(reading, Integer.MAX_VALUE, 2));
        state.clear();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING));
        assertTrue(state.receive(reading, 0, 3));
    }

    private static Progress reading(long id, ProgressStage phase, long done) {
        return new Progress(id, phase, done, 10, phase.isPreparing() ? 0 : -1, false);
    }

    private static View view(ProjectionState state) {
        return new View(Collections.singletonList(row(1, state)));
    }

    private static ProjectionReadout row(long id, ProjectionState state) {
        return new ProjectionReadout(id, "owner", state, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), null, 0, 0, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList());
    }
}
