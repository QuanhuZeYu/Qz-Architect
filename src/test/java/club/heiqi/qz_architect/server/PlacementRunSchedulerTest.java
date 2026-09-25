package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.WorkUnit;
import club.heiqi.qz_architect.blueprint.placement.WorkUnitPlan;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.WorldSegment;

public class PlacementRunSchedulerTest {
    @Test
    public void insufficientBudgetDoesNotInvokeRun() {
        FakeRun run = new FakeRun("a", unit(20L, false));
        PlacementRunScheduler scheduler = new PlacementRunScheduler(Arrays.asList(run));

        scheduler.tick(100L, 10L);

        assertEquals(0, run.calls);
    }

    @Test
    public void indivisibleUnitRunsEvenWhenEstimateExceedsBudget() {
        FakeRun run = new FakeRun("a", unit(20L, true));
        run.elapsedNanos = 35L;
        PlacementRunScheduler scheduler = new PlacementRunScheduler(Arrays.asList(run));

        scheduler.tick(100L, 10L);

        assertEquals(1, run.calls);
        assertTrue(scheduler.lastTickOverBudget());
    }

    @Test
    public void activeRunsAlternateAcrossTicks() {
        FakeRun first = new FakeRun("a", unit(1L, false));
        FakeRun second = new FakeRun("b", unit(1L, false));
        PlacementRunScheduler scheduler = new PlacementRunScheduler(Arrays.asList(first, second));

        scheduler.tick(100L, 100L);
        scheduler.tick(200L, 100L);

        assertEquals(Arrays.asList("a", "b"), scheduler.invocations());
    }

    private static WorkUnit unit(long cost, boolean indivisible) {
        return new WorkUnit(WorkUnitPlan.of(
            WorldSegment.clipped(0, 4, 0, RegionBounds.at(0, 64, 0, 1, 1, 1)),
            java.util.Collections.emptyList(), cost, indivisible));
    }

    private static final class FakeRun implements PlacementRunScheduler.Run {
        final String id;
        final WorkUnit unit;
        long elapsedNanos = 1L;
        int calls;
        FakeRun(String id, WorkUnit unit) { this.id = id; this.unit = unit; }
        @Override public WorkUnit peekNextWorkUnit() { return unit; }
        @Override public boolean paused() { return false; }
        @Override public boolean waitingForResource() { return false; }
        @Override public boolean terminal() { return false; }
        @Override public PlacementRunScheduler.StepResult step(long nowNanos, long remainingNanos) {
            calls++;
            return PlacementRunScheduler.StepResult.completed(elapsedNanos);
        }
        @Override public String id() { return id; }
    }
}
