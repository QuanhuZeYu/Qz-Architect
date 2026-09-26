package club.heiqi.qz_architect.server;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.CaptureTestSources;
import club.heiqi.qz_architect.blueprint.job.JobState;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.CaptureJob;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Environment;

/** 停机入口必须保留真实释放失败的作业，重试不能覆盖已经受理的取消。 */
public class CaptureShutdownTest {
    private static void awaitStopped(ServerBlueprintCaptureManager manager) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        do {
            manager.onServerStopping();
            if (manager.scheduledJob() == null) return;
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
        } while (System.nanoTime() < deadline);
        Assert.assertNull(manager.scheduledJob());
    }
    @Test
    public void shutdownRetainsUnsettledOwnerAndRetriesWithoutChangingCancellation() throws Exception {
        Path directory = Files.createTempDirectory("capture-shutdown");
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicBoolean rejectRelease = new AtomicBoolean(true);
        int[] held = { 0 };
        java.util.concurrent.atomic.AtomicReference<CellWorkBudget> currentWork = new java.util.concurrent.atomic.AtomicReference<CellWorkBudget>();
        Field deadline = CellWorkBudget.class.getDeclaredField("deadline");
        deadline.setAccessible(true);
        ChunkSupplyPlatform platform = new ChunkSupplyPlatform() {
            public boolean providerAvailable() { return true; }
            public boolean loaded(int x, int z) { return true; }
            public boolean generated(int x, int z) { return true; }
            public void load(int x, int z) {}
            public void retain(int x, int z, boolean loaded) { held[0]++; }
            public boolean releaseRetained(int x, int z) {
                if (rejectRelease.get()) throw new IllegalStateException("Release unavailable");
                held[0]--;
                return false;
            }
            public void markUnload(int x, int z) {}
            public int residentChunks() { return held[0]; }
        };
        Environment environment = new Environment() {
            public club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules recoveryRules() {
                return club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules();
            }
            public Status scopeFailure() { return null; }
            public ChunkSupplyPlatform chunkSupplyPlatform() { return platform; }
            public club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource source(BlueprintHeader header) {
                return CaptureTestSources.cells(header, (x, y, z) -> {
                    try { deadline.setLong(currentWork.get(), System.nanoTime()); }
                    catch (IllegalAccessException failure) { throw new AssertionError(failure); }
                    return BlueprintState.empty();
                });
            }
            public Path shardDirectory() { return directory; }
            public void publish(ShardStore shards) { Assert.fail("Cancelled capture cannot publish"); }
        };
        Request request = new Request(1L, 0, 0, 0, 0, 31, 31, 31,
            "qz_architect:shutdown_test", "shutdown", 0L, 0L, 0L);
        CaptureJob job = new CaptureJob(request, 64, cancelled::get,
            result -> Assert.fail("Cancellation does not notify in the current protocol"), environment);
        Constructor<ServerBlueprintCaptureManager> constructor = ServerBlueprintCaptureManager.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        ServerBlueprintCaptureManager manager = constructor.newInstance();
        Field active = ServerBlueprintCaptureManager.class.getDeclaredField("activeJob");
        active.setAccessible(true);
        active.set(manager, job);
        try {
            for (int i = 0; i < 8 && held[0] == 0; i++) {
                CellWorkBudget work = PlacementJobTest.tickBudget();
                currentWork.set(work);
                job.step(work);
            }
            Assert.assertTrue("必须先持有真实供给需求", held[0] > 0);
            cancelled.set(true);
            job.step(PlacementJobTest.tickBudget());
            Assert.assertEquals(JobState.Lifecycle.DRAINING, job.stage());
            manager.onServerStopping();
            Assert.assertSame("清理失败不得清空所有者", job, active.get(manager));
            Assert.assertEquals(JobState.Lifecycle.DRAINING, job.stage());
            rejectRelease.set(false);
            awaitStopped(manager);
            Assert.assertNull(active.get(manager));
            Assert.assertEquals(JobState.Lifecycle.CANCELLED, job.stage());
            Assert.assertEquals(0, held[0]);
        } finally {
            rejectRelease.set(false);
            awaitStopped(manager);
            Path root = directory.resolve(".qz-architect-temporary");
            if (Files.exists(root)) Files.delete(root);
            Files.delete(directory);
        }
    }
}
