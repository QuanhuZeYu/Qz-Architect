package club.heiqi.qz_architect.blueprint.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class PlacementActionPlanTest {

    @Test
    public void ordinaryActionCanBeReadByIndex() {
        PlacementActionPlan plan = PlacementActionPlan.builder(3L)
            .put(1L, PlacementActionPlan.ActionKind.PLACE)
            .freeze();

        assertEquals(PlacementActionPlan.ActionKind.PLACE, plan.actionAt(1L).kind());
        assertEquals(1L, plan.actionAt(1L).anchorIndex());
        assertEquals(1, plan.actionAt(1L).memberIndices().size());
        assertThrows(IndexOutOfBoundsException.class, () -> plan.actionAt(3L));
    }

    @Test
    public void atomicPartnerSharesOneActionWithAnchor() {
        PlacementActionPlan plan = PlacementActionPlan.builder(4L)
            .putAtomic(1L, 2L, PlacementActionPlan.ActionKind.REMOVE_THEN_PLACE)
            .freeze();

        assertEquals(plan.actionAt(1L), plan.actionAt(2L));
        assertEquals(1L, plan.actionAt(2L).anchorIndex());
        assertEquals(2, plan.actionAt(1L).memberIndices().size());
    }

    @Test
    public void frozenPlanRejectsFurtherMutationAndExposesNoMutableCollection() {
        PlacementActionPlan.Builder builder = PlacementActionPlan.builder(2L);
        builder.put(0L, PlacementActionPlan.ActionKind.SKIP_AIR);
        PlacementActionPlan plan = builder.freeze();

        assertThrows(IllegalStateException.class, () -> builder.put(1L, PlacementActionPlan.ActionKind.PLACE));
        List<Long> members = plan.actionAt(0L).memberIndices();
        assertThrows(UnsupportedOperationException.class, () -> members.add(Long.valueOf(1L)));
        assertTrue(plan.actions().contains(plan.actionAt(0L)));
    }

    @Test
    public void duplicateOrInvalidRegistrationIsRejected() {
        PlacementActionPlan.Builder builder = PlacementActionPlan.builder(3L);
        builder.put(0L, PlacementActionPlan.ActionKind.SKIP_AIR);
        assertThrows(IllegalStateException.class, () -> builder.put(0L, PlacementActionPlan.ActionKind.PLACE));
        assertThrows(IndexOutOfBoundsException.class, () -> builder.put(3L, PlacementActionPlan.ActionKind.PLACE));
        assertThrows(IllegalArgumentException.class, () -> builder.putAtomic(1L, 1L, PlacementActionPlan.ActionKind.PLACE));
    }
}
