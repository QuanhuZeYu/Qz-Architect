package club.heiqi.qz_architect.blueprint.job;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class JobSnapshotTest {
    private enum Phase { ACCEPTED, APPLYING }

    @Test
    public void snapshotCarriesCleanupResponsibilityAndMonotonicRevision() {
        JobLifecycle<Phase> lifecycle = new JobLifecycle<Phase>(Phase.ACCEPTED);
        JobSnapshot first = JobSnapshot.of(lifecycle.state());
        lifecycle.start();
        lifecycle.phase(Phase.APPLYING);
        lifecycle.retainResponsibility("segment:1");
        JobSnapshot second = JobSnapshot.of(lifecycle.state());

        assertTrue(second.revision() > first.revision());
        assertEquals("APPLYING", second.phase());
        assertEquals(1, second.pendingResponsibilities());
        assertTrue(!second.isTerminal());
    }
}
