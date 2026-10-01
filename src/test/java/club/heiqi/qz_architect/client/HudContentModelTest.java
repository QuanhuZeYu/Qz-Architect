package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import club.heiqi.uilib.ui.reactive.ReactiveScheduler;
import club.heiqi.uilib.ui.reactive.Signal;

public class HudContentModelTest {

    @Test
    public void realCombinationPreservesTerminalBuildStateAndLetsMoveWinDuringMove() {
        Signal<HudContentModel> capture = Signal.create(HudContentModel.builder()
            .kind(HudContentModel.Kind.CAPTURE).state(HudContentModel.State.FAILED)
            .title("Capture").detail("Save failed").blocker("Save failed").build());
        Signal<HudContentModel> build = Signal.create(HudContentModel.builder()
            .kind(HudContentModel.Kind.BUILD).projection(9L).state(HudContentModel.State.FAILED)
            .title("Build").detail("failed").build());
        Signal<String> worldMode = Signal.create("(1, 2, 3)  4x4x4");
        Signal<HudFocus> focus = Signal.create(HudFocus.projection(9L));
        Signal<OperationFocus> operation = Signal.create(OperationFocus.move(9L));

        club.heiqi.uilib.ui.reactive.ReadableSignal<HudContentModel> combinedSignal =
            HudContentModel.combine(capture, build, worldMode, focus, operation);
        try {
        ReactiveScheduler.get().flush();
        HudContentModel combined = combinedSignal.get();
        assertEquals(HudContentModel.Kind.MOVE, combined.getKind());

        operation.set(null);
        ReactiveScheduler.get().flush();
        ReactiveScheduler.get().flush();
        combined = combinedSignal.get();
        assertEquals(HudContentModel.State.FAILED, combined.getState());
        assertEquals(9L, combined.getProjectionId());
        operation.set(OperationFocus.capture(0L));
        ReactiveScheduler.get().flush();
        assertEquals(HudContentModel.Kind.CAPTURE, combinedSignal.get().getKind());
        assertEquals(HudContentModel.State.FAILED, combinedSignal.get().getState());
        } finally { ((club.heiqi.uilib.ui.reactive.Computed<?>) combinedSignal).dispose(); }
    }
}
