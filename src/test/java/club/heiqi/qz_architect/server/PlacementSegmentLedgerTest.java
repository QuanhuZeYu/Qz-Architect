package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;

import org.junit.Test;

public class PlacementSegmentLedgerTest {
    @Test
    public void preparedDoesNotAdvanceCommitWatermark() throws Exception {
        File file = Files.createTempFile("placement-ledger", ".properties").toFile();
        PlacementSegmentLedger ledger = new PlacementSegmentLedger(file, 8);

        ledger.prepare("run", 4L, "unit-4");

        assertEquals(PlacementSegmentLedger.Status.PREPARED, ledger.status("run", 4L));
        assertEquals(-1L, ledger.commitWatermark("run"));
    }

    @Test
    public void commitIsPersistedBeforeReloadAndDuplicateCommitIsIdempotent() throws Exception {
        File file = Files.createTempFile("placement-ledger", ".properties").toFile();
        PlacementSegmentLedger ledger = new PlacementSegmentLedger(file, 8);
        ledger.prepare("run", 2L, "unit-2");
        ledger.commit("run", 2L);
        ledger.commit("run", 2L);

        PlacementSegmentLedger reloaded = new PlacementSegmentLedger(file, 8);
        assertEquals(PlacementSegmentLedger.Status.COMMITTED, reloaded.status("run", 2L));
        assertEquals(2L, reloaded.commitWatermark("run"));
    }

    @Test
    public void cleanupFailureRemainsRegisteredForRecovery() throws Exception {
        File file = Files.createTempFile("placement-ledger", ".properties").toFile();
        PlacementSegmentLedger ledger = new PlacementSegmentLedger(file, 8);
        ledger.prepare("run", 1L, "unit-1");
        ledger.markCleanupPending("run", 1L, "inventory-release-failed");

        PlacementSegmentLedger reloaded = new PlacementSegmentLedger(file, 8);
        assertEquals(PlacementSegmentLedger.Status.CLEANUP_PENDING, reloaded.status("run", 1L));
        assertEquals("inventory-release-failed", reloaded.diagnostic("run", 1L));
        assertTrue(reloaded.recoverPending().size() == 1);
    }
}
