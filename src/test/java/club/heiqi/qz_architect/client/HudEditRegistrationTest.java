package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.uilib.ui.hud.api.HudEditService;
import club.heiqi.uilib.ui.hud.api.HudEditTarget;
import club.heiqi.uilib.ui.hud.api.HudRegistration;

public class HudEditRegistrationTest {

    @Test
    public void editTargetsReuseStableRuntimeIdsAndActualPreviewFactories() {
        HudEditTarget task = HudLayoutRegistration.taskCardTarget();
        HudEditTarget hint = HudLayoutRegistration.operationHintTarget();

        assertEquals(TaskCardHud.HUD_ID, task.getHudId());
        assertEquals(OperationHintHud.HUD_ID, hint.getHudId());
        assertNotNull(task.getPreviewFactory());
        assertNotNull(hint.getPreviewFactory());
    }

    @Test
    public void requestEditWithoutAHostDoesNotPretendToEnterEditMode() {
        HudEditService service = HudEditService.getInstance();
        HudEditTarget target = HudLayoutRegistration.taskCardTarget();
        HudRegistration registration = service.register(target);
        try {
            assertTrue(service.hasTarget(target.getHudId()));
            service.requestEdit(target.getHudId());
            assertFalse(service.isEditing());
        } finally {
            registration.close();
        }
    }
}
