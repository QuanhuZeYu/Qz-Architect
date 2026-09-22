package club.heiqi.qz_architect.blueprint.job;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertSame;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** 取消、失败竞争和清理重试的真实控制面回归；不固化业务阶段枚举矩阵。 */
public class JobLifecycleTest {
    private enum Phase { READING, APPLYING, PUBLISHING }

    @Test
    public void cancellationWaitsForOwnedWorkAndCannotEraseAnEarlierFailure() {
        JobLifecycle<Phase> lifecycle = new JobLifecycle<Phase>(Phase.READING);
        lifecycle.start();
        lifecycle.retainResponsibility("worker:1");
        JobState<Phase> prior = lifecycle.state();
        lifecycle.beginDrain(JobState.TerminalIntent.FAILED, "write failed after entry");
        assertEquals(ControlReceipt.QUEUED, lifecycle.requestControl(JobControl.CANCEL));
        lifecycle.acceptControls(true);
        assertEquals(JobState.TerminalIntent.FAILED, lifecycle.state().terminalIntent());
        assertTrue(lifecycle.state().cancelRequested());
        assertThrows(IllegalStateException.class, lifecycle::completeDrain);
        lifecycle.cleanupFailed("temporary file is still busy");
        assertEquals(JobState.Lifecycle.DRAINING, lifecycle.state().lifecycle());
        assertTrue(lifecycle.state().responsibilities().contains("worker:1"));
        lifecycle.releaseResponsibility("worker:1");
        lifecycle.releaseResponsibility("worker:1");
        lifecycle.completeDrain();
        assertEquals(JobState.Lifecycle.FAILED, lifecycle.state().lifecycle());
        assertEquals("write failed after entry", lifecycle.state().firstFailure());
        assertEquals(JobState.Lifecycle.RUNNING, prior.lifecycle());
        assertTrue(lifecycle.state().generation() > prior.generation());
        assertThrows(IllegalStateException.class, () -> lifecycle.phase(Phase.APPLYING));
        assertEquals(ControlReceipt.TERMINAL, lifecycle.requestControl(JobControl.CANCEL));
    }

    @Test
    public void pauseWaitsForSafeBoundaryAndResumePreservesTheOperationCursor() {
        JobLifecycle<Phase> lifecycle = new JobLifecycle<Phase>(Phase.APPLYING);
        lifecycle.start();
        assertEquals(ControlReceipt.QUEUED, lifecycle.requestControl(JobControl.PAUSE));
        lifecycle.acceptControls(false);
        assertEquals(JobState.Lifecycle.RUNNING, lifecycle.state().lifecycle());
        lifecycle.acceptControls(true);
        assertTrue(lifecycle.isPaused());
        assertThrows(IllegalStateException.class, () -> lifecycle.phase(Phase.PUBLISHING));
        assertEquals(ControlReceipt.ALREADY_SATISFIED, lifecycle.requestControl(JobControl.PAUSE));
        assertEquals(ControlReceipt.QUEUED, lifecycle.requestControl(JobControl.RESUME));
        lifecycle.acceptControls(true);
        assertEquals(Phase.APPLYING, lifecycle.state().phase());
        assertEquals(JobState.Lifecycle.RUNNING, lifecycle.state().lifecycle());
    }

    @Test
    public void publicationRejectsLateCancellationButPendingPublicationCanStillBeCancelled() {
        JobLifecycle<Phase> pending = new JobLifecycle<Phase>(Phase.PUBLISHING);
        pending.beginDrain(JobState.TerminalIntent.SUCCEEDED, null);
        pending.requestControl(JobControl.CANCEL);
        pending.acceptControls(true);
        pending.completeDrain();
        assertEquals(JobState.Lifecycle.CANCELLED, pending.state().lifecycle());

        JobLifecycle<Phase> publishing = new JobLifecycle<Phase>(Phase.PUBLISHING);
        publishing.beginDrain(JobState.TerminalIntent.SUCCEEDED, null);
        publishing.lockTermination();
        assertEquals(ControlReceipt.NOT_ALLOWED, publishing.requestControl(JobControl.CANCEL));
        publishing.completeDrain();
        assertEquals(JobState.Lifecycle.SUCCEEDED, publishing.state().lifecycle());
    }

    @Test
    public void otherThreadsCanReadPublishedStateButCannotMutateIt() throws Exception {
        JobLifecycle<Phase> lifecycle = new JobLifecycle<Phase>(Phase.READING);
        JobState<Phase> observed = CompletableFuture.supplyAsync(() -> {
            assertThrows(IllegalStateException.class, lifecycle::start);
            return lifecycle.state();
        }).get(5L, TimeUnit.SECONDS);
        assertSame(lifecycle.state(), observed);
        lifecycle.start();
        assertEquals(JobState.Lifecycle.CREATED, observed.lifecycle());
    }
}
