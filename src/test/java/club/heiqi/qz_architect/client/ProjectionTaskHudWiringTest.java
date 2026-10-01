package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.client.placement.ProjectionObservationClient;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.uilib.ui.reactive.Signal;
import sun.misc.Unsafe;

/** 绕开 Minecraft 构造器，只驱动真实控制器的只读 HUD 入口。 */
public class ProjectionTaskHudWiringTest {

    @Test
    public void selectedIdleProjectionStillHasTargetContent() throws Exception {
        HudContentModel content = controller(null).buildHudContentSnapshot();
        assertTrue(content.isVisible());
        assertEquals(3L, content.getDone());
        assertEquals(10L, content.getTotal());
    }

    @Test
    public void traversalCompletionIsNotCurrentTargetSatisfaction() throws Exception {
        HudContentModel content = controller(reading(RunPhase.INSTALLING, RunWait.NONE)).buildHudContentSnapshot();
        assertEquals(3L, content.getDone());
        assertEquals(10L, content.getTotal());
    }

    @Test
    public void chunkWaitIsABlockerNotMaterialSettlement() throws Exception {
        HudContentModel content = controller(reading(RunPhase.PAUSED, RunWait.CHUNKS)).buildHudContentSnapshot();
        assertEquals(HudContentModel.State.RUNNING, content.getState());
        assertFalse(content.getBlocker().isEmpty());
    }

    @Test
    public void finalizingRetainsSettlementEvenWithoutChunkWait() throws Exception {
        HudContentModel content = controller(reading(RunPhase.FINALIZING, RunWait.NONE)).buildHudContentSnapshot();
        assertEquals(HudContentModel.State.SETTLING, content.getState());
        assertTrue(content.isRetained());
    }

    @Test
    public void restoredHudFocusReadsItsOwnProjectionNotTheExecutionTarget() throws Exception {
        ClientBlueprintPlacementController controller = controller(null);
        ProjectionProgressState progress = (ProjectionProgressState) get(controller, "progressState");
        ProjectionObservationClient observation = (ProjectionObservationClient) get(controller, "observationClient");
        ProjectionReadout next = new ProjectionReadout(12L, "owner", ProjectionState.MARKED, 0, 0, 64, 0,
            null, OrthogonalTransform.identity(), 10L, 10L, false, Collections.emptyList())
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 2L,
                1L, 9L, 0L, 0L, 0L, 0L, false, ""));
        View view = new View(java.util.Arrays.asList(progress.readout(), next), 2L, true);
        progress.updateView(view);
        observation.updateView(view, view);
        controller.getHudFocusController().selectProjection(12L);
        HudContentModel content = controller.buildHudContentSnapshot();
        assertEquals(12L, content.getProjectionId());
        assertEquals(1L, content.getDone());
        assertEquals(11L, controller.getCurrentProjectionId());
    }

    @Test
    public void invalidationHidesOldGlobalSatisfactionUntilANewFactWatermark() throws Exception {
        ClientBlueprintPlacementController controller = controller(null);
        club.heiqi.qz_architect.server.ObservationInvalidation event =
            club.heiqi.qz_architect.server.ObservationInvalidation.projection(11L, 0,
                club.heiqi.qz_architect.server.ObservationInvalidation.InvalidationReason.RULE_GENERATION, 2L)
                .forConnection(1L);
        assertTrue(controller.onObservationInvalidation(event));
        assertTrue(controller.buildHudContentSnapshot().getDone() < 0L);
    }

    @Test
    public void captureProgressCannotStealTheFocusOfALaterOperation() throws Exception {
        ClientBlueprintCaptureController capture =
            (ClientBlueprintCaptureController) unsafe().allocateInstance(ClientBlueprintCaptureController.class);
        set(capture, "statusLine", Signal.create(""));
        HudFocusController focus = new HudFocusController();
        capture.attachHudFocusController(focus);
        Method status = ClientBlueprintCaptureController.class.getDeclaredMethod("setStatus", String.class);
        status.setAccessible(true);
        status.invoke(capture, "recovery checking");
        focus.beginOperation(OperationFocus.move(12L));
        status.invoke(capture, "recovery progressed");
        assertEquals(OperationFocus.move(12L), focus.activeOperation());
    }

    @Test
    public void rejectedBuildWithoutRunIdentityRemainsAFailedTask() throws Exception {
        ClientBlueprintPlacementController controller = controller(null);
        ProjectionProgressState progress = (ProjectionProgressState) get(controller, "progressState");
        progress.requested(11L, Operation.BUILD, null, 42L);
        progress.receipt(new club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt(
            Operation.BUILD, club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status.OWNER_ONLY,
            11L, 42L, ResultDetail.none()));
        HudContentModel content = controller.buildHudContentSnapshot();
        assertEquals(HudContentModel.State.FAILED, content.getState());
        assertFalse(content.getBlocker().isEmpty());
        assertTrue(content.isRetained());
    }

    @Test
    public void zeroTargetRequiresACompleteAcceptedSummary() throws Exception {
        ClientBlueprintPlacementController c = controller(null);
        ProjectionProgressState p = (ProjectionProgressState) get(c, "progressState");
        ProjectionObservationClient o = (ProjectionObservationClient) get(c, "observationClient");
        for (boolean complete : new boolean[] { false, true }) {
            ProjectionReadout row = p.readout().withObservation(new ProjectionReadout.ObservationSummary(
                1L, 1L, 1L, 1L, 1L, complete ? 3L : 2L, 0L, 0L, 0L, 0L, 0L, 10L, complete, ""));
            View v = new View(Collections.singletonList(row), complete ? 3L : 2L, true);
            p.updateView(v); o.updateView(v, v);
            String key = complete ? "qz_architect.hud.progress.no_target" : "qz_architect.hud.condition.unobserved";
            assertEquals(ClientFeedback.describe(key), c.buildHudContentSnapshot().getProgressLabel());
        }
    }

    @Test
    public void cancelRejectionIsNotFilteredByUnrelatedBuildRequest() throws Exception {
        ClientBlueprintPlacementController c = controller(null);
        club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt rejection =
            new club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt(Operation.CANCEL,
                club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status.PROJECTION_NOT_FOUND,
                11L, 42L, ResultDetail.none(), null, null, false, 2L);
        try { c.onProjectionReceipt(rejection); } catch (NullPointerException feedbackWithoutMinecraft) {
            // JVM 截断最后的聊天投递；只断言此前必须完成的权威失效处理。
        }
        assertEquals(0L, c.getCurrentProjectionId());
        assertFalse(c.getHudFocusController().current().isSelected());
    }

    @Test
    public void pendingRetryDoesNotPublishThePreviousRunsCompletion() throws Exception {
        ClientBlueprintPlacementController controller = controller(null);
        ProjectionProgressState progress = (ProjectionProgressState) get(controller, "progressState");
        club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome done =
            new club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome(
                new RunIdentity(1, 11L, Operation.BUILD.getCode(), 1L), RunPhase.DONE,
                club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status.SUCCESS, ResultDetail.none(),
                RunCounters.unknown());
        ProjectionReadout row = new ProjectionReadout(11L, "owner", ProjectionState.COMPLETE, 0, 0, 64, 0,
            null, OrthogonalTransform.identity(), 10L, 10L, false, Collections.emptyList(), null, done);
        progress.updateView(new View(Collections.singletonList(row), 2L, true));
        assertEquals(HudContentModel.State.COMPLETE, controller.buildHudContentSnapshot().getState());
        progress.requested(11L, Operation.BUILD, null, 42L);
        assertEquals(HudContentModel.State.RUNNING, controller.buildHudContentSnapshot().getState());
    }

    @Test
    public void panelMovePublishesCoordinatesAndClearsThemOnFinish() throws Exception {
        ClientBlueprintPlacementController controller = controller(null);
        set(controller, "movingProjectionId", Long.valueOf(11L));
        set(controller, "moveBaseY", Integer.valueOf(64));
        controller.getHudFocusController().beginOperation(OperationFocus.move(11L));
        Method refresh = ClientBlueprintPlacementController.class.getDeclaredMethod("refreshWorldModeLine");
        refresh.setAccessible(true);
        refresh.invoke(controller);
        club.heiqi.uilib.ui.reactive.ReactiveScheduler.get().flush();
        assertFalse(controller.getWorldModeLine().get().isEmpty());
        Method clear = ClientBlueprintPlacementController.class.getDeclaredMethod("clearMoveSession");
        clear.setAccessible(true);
        clear.invoke(controller);
        club.heiqi.uilib.ui.reactive.ReactiveScheduler.get().flush();
        assertEquals("", controller.getWorldModeLine().get());
    }

    @Test
    public void failedCaptureResponseRetainsItsOperationAndError() throws Exception {
        ClientBlueprintCaptureController capture =
            (ClientBlueprintCaptureController) unsafe().allocateInstance(ClientBlueprintCaptureController.class);
        set(capture, "statusLine", Signal.create("Downloading"));
        set(capture, "captureHudState", Signal.create(HudContentModel.State.RUNNING));
        set(capture, "supplyLine", Signal.create(""));
        set(capture, "pendingRequestId", Long.valueOf(42L));
        set(capture, "captureHudActive", Boolean.TRUE);
        HudFocusController focus = new HudFocusController();
        focus.selectProjection(11L);
        focus.beginOperation(OperationFocus.capture(0L));
        capture.attachHudFocusController(focus);
        Method result = ClientBlueprintCaptureController.class.getDeclaredMethod("onServerCaptureResult",
            long.class, club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status.class,
            club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail.class, byte[].class, Throwable.class);
        result.setAccessible(true);
        // 纯 JVM 不创建 Minecraft；只截断最后的聊天反馈，之前的任务迁移必须真实执行。
        try {
            result.invoke(capture, 42L, club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status.CHUNK_UNLOADED,
                club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail.none(), null, null);
        } catch (java.lang.reflect.InvocationTargetException feedbackWithoutClient) {
            assertTrue(feedbackWithoutClient.getCause() instanceof NullPointerException);
        }
        club.heiqi.uilib.ui.reactive.ReactiveScheduler.get().flush();
        assertEquals(OperationFocus.capture(0L), focus.activeOperation());
        assertFalse(capture.getStatusLine().get().isEmpty());
        assertEquals(HudContentModel.State.FAILED, capture.buildHudContentSnapshot().getState());
        assertFalse(capture.buildHudContentSnapshot().getBlocker().isEmpty());
    }

    @Test
    public void mouseBoundCaptureKeyHasAUsableDisplayName() throws Exception {
        ClientBlueprintCaptureController capture =
            (ClientBlueprintCaptureController) unsafe().allocateInstance(ClientBlueprintCaptureController.class);
        set(capture, "advanceKey", new net.minecraft.client.settings.KeyBinding("capture", -100, "architect"));
        assertFalse(capture.getAdvanceKeyName().isEmpty());
    }

    @Test
    public void recoveryStatusOwnsCaptureFocusUntilCleared() throws Exception {
        Unsafe unsafe = unsafe();
        ClientBlueprintCaptureController capture =
            (ClientBlueprintCaptureController) unsafe.allocateInstance(ClientBlueprintCaptureController.class);
        set(capture, "statusLine", Signal.create(""));
        HudFocusController focus = new HudFocusController();
        focus.selectProjection(11L);
        capture.attachHudFocusController(focus);
        Method status = ClientBlueprintCaptureController.class.getDeclaredMethod("setStatus", String.class);
        status.setAccessible(true);
        status.invoke(capture, "recovery checking");
        assertEquals(OperationFocus.capture(0L), focus.activeOperation());
        status.invoke(capture, "");
        assertFalse(focus.hasActiveOperation());
    }

    private static RunSnapshot reading(RunPhase phase, RunWait wait) {
        return new RunSnapshot(new RunIdentity(1, 11L, Operation.BUILD.getCode(), 1L),
            phase, ProgressStage.APPLY, -1, 10L, 10L, wait, 0L,
            RunCounters.unknown(), ResultDetail.none(), 1L);
    }

    private static ClientBlueprintPlacementController controller(RunSnapshot reading) throws Exception {
        ProjectionReadout row = new ProjectionReadout(11L, "owner", reading == null ? ProjectionState.MARKED : ProjectionState.BUILDING, 0, 0, 64, 0,
            null, OrthogonalTransform.identity(), 10L, 10L, false, Collections.emptyList(), reading, null)
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 1L,
                3L, 7L, 0L, 0L, 0L, 0L, false, ""));
        View view = new View(Collections.singletonList(row), 1L, true);
        ProjectionProgressState progress = new ProjectionProgressState();
        progress.updateView(view);
        progress.select(11L);
        ProjectionObservationClient observation = new ProjectionObservationClient();
        observation.updateView(view, view);
        ClientBlueprintPlacementController controller =
            (ClientBlueprintPlacementController) unsafe().allocateInstance(ClientBlueprintPlacementController.class);
        HudFocusController focus = new HudFocusController();
        focus.selectProjection(11L);
        set(controller, "hudFocusController", focus);
        set(controller, "hudContentRevision", Signal.create(Long.valueOf(0L)));
        set(controller, "worldMode", new club.heiqi.qz_architect.client.placement.WorldModeController(1));
        set(controller, "worldModeLine", Signal.create(""));
        set(controller, "progressState", progress);
        set(controller, "observationClient", observation);
        set(controller, "currentProjectionId", Long.valueOf(11L));
        set(controller, "buildProgressStage", Signal.create("Build"));
        set(controller, "buildProgressLine", Signal.create("Traversal 10/10"));
        return controller;
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Unsafe unsafe() throws Exception {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (Unsafe) field.get(null);
    }
}
