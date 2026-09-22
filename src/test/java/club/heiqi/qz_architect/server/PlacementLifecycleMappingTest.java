package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.job.JobState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob.Stage;

/** 未决清理不能在跨端读数中提前变成 DONE，避免客户端在真实收敛前丢弃运行责任。 */
public class PlacementLifecycleMappingTest {
    @Test
    public void pendingCleanupIsProjectedAsFinalizingUntilTheOwnedWindowIsReleased() {
        JobLifecycle<Stage> lifecycle = new JobLifecycle<Stage>(Stage.SETTLING);
        lifecycle.retainResponsibility("world-window");
        lifecycle.beginDrain(JobState.TerminalIntent.SUCCEEDED, null);
        assertThrows(IllegalStateException.class, lifecycle::completeDrain);
        assertEquals(RunPhase.FINALIZING, ServerProjectionRegistry.runPhaseOf(lifecycle.state()));
        lifecycle.releaseResponsibility("world-window");
        lifecycle.completeDrain();
        assertEquals(RunPhase.DONE, ServerProjectionRegistry.runPhaseOf(lifecycle.state()));
    }
}
