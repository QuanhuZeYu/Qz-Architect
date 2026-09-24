package club.heiqi.qz_architect.blueprint.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

public class WorkUnitPlanTest {
    @Test
    public void sameSegmentAndActionsProduceStableUnitOrder() {
        WorldSegment segment = WorldSegment.clipped(0, 4, 0, RegionBounds.at(0, 64, 0, 2, 1, 2));
        PlacementActionPlan actions = PlacementActionPlan.builder(4L)
            .put(0L, PlacementActionPlan.ActionKind.PLACE)
            .putAtomic(1L, 3L, PlacementActionPlan.ActionKind.REMOVE_THEN_PLACE)
            .freeze();

        WorkUnitPlan first = WorkUnitPlan.of(segment, actions.actions(), 12L, false);
        WorkUnitPlan second = WorkUnitPlan.of(segment, actions.actions(), 12L, false);

        assertEquals(first.actions(), second.actions());
        assertEquals(segment, first.segment());
        assertEquals(Arrays.asList(actions.actions().get(0), actions.actions().get(1)), first.actions());
    }

    @Test
    public void unitCannotContainActionsOutsideItsSegment() {
        WorldSegment segment = WorldSegment.clipped(0, 4, 0, RegionBounds.at(0, 64, 0, 1, 1, 1));
        PlacementActionPlan actions = PlacementActionPlan.builder(2L)
            .put(1L, PlacementActionPlan.ActionKind.PLACE)
            .freeze();

        WorkUnitPlan unit = WorkUnitPlan.of(segment, actions.actions(), 1L, false);
        assertEquals(1, unit.actions().size());
        assertEquals(1L, unit.actions().get(0).anchorIndex());
    }

    @Test
    public void costModelStartsConservativeAndKeepsBoundedHistory() {
        WorkUnitCostModel model = new WorkUnitCostModel(10L, 2);
        WorkUnitPlan plan = WorkUnitPlan.of(
            WorldSegment.clipped(0, 4, 0, RegionBounds.at(0, 64, 0, 1, 1, 1)),
            java.util.Collections.<PlacementActionPlan.Action>emptyList(), 25L, false);

        assertEquals(10L, model.estimate(plan));
        model.observe(plan, 40L);
        assertEquals(40L, model.estimate(plan));
        model.observe(plan, 60L);
        model.observe(plan, 80L);
        assertEquals(70L, model.estimate(plan));
        assertTrue(model.historySize() <= 2);
        assertFalse(plan.indivisible());
    }
}
