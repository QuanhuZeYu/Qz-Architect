package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.uilib.ui.reactive.ReactiveScheduler;

public class HudFocusControllerTest {

    @Test
    public void newOperationSelectsItsProjectionAndUnrelatedProgressCannotStealFocus() {
        HudFocusController controller = new HudFocusController();
        controller.beginOperation(OperationFocus.build(41L));
        ReactiveScheduler.get().flush();

        assertEquals(HudFocus.projection(41L), controller.focus().get());
        controller.onProjectionProgress(99L);
        assertEquals(HudFocus.projection(41L), controller.focus().get());

        controller.finishOperation(OperationFocus.build(41L));
        ReactiveScheduler.get().flush();
        assertTrue(controller.focus().get().isSelected());
    }

    @Test
    public void invalidFocusHidesWhenNoOperationRemains() {
        HudFocusController controller = new HudFocusController();
        controller.beginOperation(OperationFocus.move(12L));
        ReactiveScheduler.get().flush();
        controller.finishOperation(OperationFocus.move(12L));
        controller.invalidateProjection(12L);
        ReactiveScheduler.get().flush();

        assertFalse(controller.focus().get().isSelected());
        assertFalse(controller.hasActiveOperation());
    }

    @Test
    public void temporaryOperationReturnsToThePreviouslySelectedProjection() {
        HudFocusController controller = new HudFocusController();
        controller.selectProjection(41L);
        controller.beginOperation(OperationFocus.capture(0L));
        ReactiveScheduler.get().flush();

        controller.finishOperation(OperationFocus.capture(0L));
        ReactiveScheduler.get().flush();

        assertEquals(HudFocus.projection(41L), controller.focus().get());
        assertFalse(controller.hasActiveOperation());
    }

    @Test
    public void invalidatingAnActiveOperationClearsItsFocusAndOperation() {
        HudFocusController controller = new HudFocusController();
        controller.beginOperation(OperationFocus.move(21L));
        ReactiveScheduler.get().flush();

        controller.invalidateProjection(21L);
        ReactiveScheduler.get().flush();

        assertFalse(controller.focus().get().isSelected());
        assertFalse(controller.hasActiveOperation());
    }

    @Test
    public void invalidatedPreviousSelectionCannotReturnAfterTemporaryOperation() {
        HudFocusController controller = new HudFocusController();
        controller.selectProjection(41L);
        controller.beginOperation(OperationFocus.capture(0L));
        controller.invalidateProjection(41L);
        controller.finishOperation(OperationFocus.capture(0L));
        ReactiveScheduler.get().flush();
        assertFalse(controller.focus().get().isSelected());
    }

    @Test
    public void explicitSelectionDuringOperationSurvivesItsCompletion() {
        HudFocusController controller = new HudFocusController();
        controller.selectProjection(41L);
        controller.beginOperation(OperationFocus.move(42L));
        controller.selectProjection(43L);
        controller.finishOperation(OperationFocus.move(42L));
        ReactiveScheduler.get().flush();
        assertEquals(HudFocus.projection(43L), controller.focus().get());
    }

    @Test
    public void invalidatedActiveOperationReturnsToStillValidPreviousSelection() {
        HudFocusController controller = new HudFocusController();
        controller.selectProjection(41L);
        controller.beginOperation(OperationFocus.move(42L));
        controller.invalidateProjection(42L);
        ReactiveScheduler.get().flush();
        assertEquals(HudFocus.projection(41L), controller.focus().get());
        assertNull(controller.activeOperation());
    }

    @Test
    public void aLaterOperationMayMoveFocusWithoutAnIntermediateProgressPacket() {
        HudFocusController controller = new HudFocusController();
        controller.beginOperation(OperationFocus.build(4L));
        controller.beginOperation(OperationFocus.capture(8L));
        ReactiveScheduler.get().flush();

        assertEquals(HudFocus.projection(8L), controller.focus().get());
        assertEquals(OperationFocus.capture(8L), controller.activeOperation());
    }
}
