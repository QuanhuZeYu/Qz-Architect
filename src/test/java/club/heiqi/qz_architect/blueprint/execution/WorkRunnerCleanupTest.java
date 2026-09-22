package club.heiqi.qz_architect.blueprint.execution;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

/** 释放失败不能重放已完成的世界操作，也不能提前把下一片交给操作。 */
public class WorkRunnerCleanupTest {
    @Test
    public void failedReleaseRetriesOnlyCleanupBeforeAdvancingThePlan() {
        List<String> calls = new ArrayList<String>();
        boolean[] unavailable = { true };
        WorkPlan plan = new WorkPlan() {
            public long sliceCount() { return 2; }
            public WorkSlice slice(long ordinal) { return new WorkSlice(ordinal, ordinal, 0, 0, ordinal, 0, 0); }
        };
        WorkOperation operation = new WorkOperation() {
            public void enter(WorkSlice slice) { calls.add("enter:" + slice.ordinal()); }
            public WorkAdvance prepare(WorkSlice slice) {
                calls.add("prepare:" + slice.ordinal());
                return WorkAdvance.advanced();
            }
            public WorkAdvance advance(WorkSlice slice, ExecutionBudget budget) {
                calls.add("effect:" + slice.ordinal());
                return WorkAdvance.sliceComplete();
            }
            public void release(WorkSlice slice) throws IOException {
                calls.add("release:" + slice.ordinal());
                if (unavailable[0]) throw new IOException("Resource close temporarily unavailable");
            }
        };
        BlueprintWorkRunner runner = new BlueprintWorkRunner(plan, operation);
        WorkAdvance failed = runner.advance(() -> true);
        Assert.assertEquals(WorkAdvance.Kind.FAILED, failed.kind());
        Assert.assertTrue(failed.failure() instanceof IOException);
        Assert.assertEquals(0L, runner.completedSlices());
        Assert.assertEquals(Arrays.asList("enter:0", "prepare:0", "effect:0", "release:0"), calls);
        Assert.assertEquals(WorkAdvance.Kind.WAITING, runner.advance(() -> false).kind());
        Assert.assertEquals(4, calls.size());
        unavailable[0] = false;
        Assert.assertEquals(WorkAdvance.Kind.SLICE_COMPLETE, runner.advance(() -> true).kind());
        Assert.assertEquals(1L, runner.completedSlices());
        Assert.assertEquals(Arrays.asList("enter:0", "prepare:0", "effect:0", "release:0", "release:0"), calls);
        Assert.assertEquals(WorkAdvance.Kind.PLAN_COMPLETE, runner.advance(() -> true).kind());
        Assert.assertEquals(2L, runner.completedSlices());
        Assert.assertEquals(Arrays.asList("enter:0", "prepare:0", "effect:0", "release:0", "release:0",
            "enter:1", "prepare:1", "effect:1", "release:1"), calls);
    }
}
