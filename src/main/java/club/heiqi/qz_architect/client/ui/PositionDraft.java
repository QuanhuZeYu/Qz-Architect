package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 实例工作面持有草稿与步长；切页释放视图，当前页面的服务端回执按提交代结算。 */
final class PositionDraft {

    private final InstanceInteraction model;
    private final PanelText text;
    final SceneEditState[] coordinates = new SceneEditState[3];
    final Signal<Long> step;

    PositionDraft(ScenePageContext page, InstanceInteraction model, PanelText text) {
        this.model = model;
        this.text = text;
        step = page.domain()
            .signal(1L);
        for (Axis axis : Axis.values())
            coordinates[axis.ordinal()] = new SceneEditState(page.domain(), coordinate(axis));
    }

    void synchronize() {
        if (model.facts.get() != null)
            for (Axis axis : Axis.values()) coordinates[axis.ordinal()].synchronizeExternal(coordinate(axis));
    }

    boolean canEdit() {
        return model.canMove();
    }

    boolean canAdjust() {
        return canEdit() && !composing() && problem().isEmpty();
    }

    private boolean composing() {
        for (SceneEditState state : coordinates) if (state.snapshot()
            .get().composing) return true;
        return false;
    }

    private String coordinate(Axis axis) {
        InstanceFacts facts = model.facts.get();
        return facts == null ? "" : Long.toString(facts.transform.anchor(axis));
    }

    boolean dirty() {
        for (Axis axis : Axis.values()) if (!coordinates[axis.ordinal()].text()
            .get()
            .equals(coordinate(axis))) return true;
        return false;
    }

    String problem() {
        for (Axis axis : Axis.values()) {
            String problem = validation(axis);
            if (!problem.isEmpty()) return problem;
        }
        return "";
    }

    private String validation(Axis axis) {
        SceneEditState.Snapshot value = coordinates[axis.ordinal()].snapshot()
            .get();
        if (value.composing) return text.text("composing");
        try {
            Long.parseLong(value.text.trim());
            return "";
        } catch (NumberFormatException error) {
            return text.text("position_invalid", axis.name());
        }
    }

    String error(Axis axis) {
        SceneEditState state = coordinates[axis.ordinal()];
        if (state.snapshot()
            .get().composing) return "";
        String problem = validation(axis);
        return problem.isEmpty() ? PanelStyle.error(state) : problem;
    }

    void reset() {
        if (!canEdit()) return;
        for (Axis axis : Axis.values()) coordinates[axis.ordinal()].reset(coordinate(axis));
    }

    void commit(Axis changed, long amount, Axis submittedAxis, SceneEditState.Submission submitted) {
        if (!canEdit()) return;
        if (composing() || !problem().isEmpty()) {
            if (submitted != null) coordinates[submittedAxis.ordinal()].reject(submitted, problem());
            return;
        }
        long[] target = new long[3];
        SceneEditState.Submission[] submissions = new SceneEditState.Submission[3];
        for (Axis axis : Axis.values()) {
            SceneEditState state = coordinates[axis.ordinal()];
            target[axis.ordinal()] = Long.parseLong(
                state.text()
                    .get()
                    .trim());
            // 干净且非活动的坐标随事实同步；活动编辑即使回到原值也经提交回执结算，随后恢复外部同步。
            submissions[axis.ordinal()] = axis == submittedAxis ? submitted
                : !state.snapshot()
                    .get().active && state.text()
                        .get()
                        .equals(coordinate(axis)) ? null : state.request(true);
        }
        try {
            if (changed != null) target[changed.ordinal()] = Math.addExact(target[changed.ordinal()], amount);
        } catch (ArithmeticException error) {
            SceneEditState.Submission pending = submissions[changed.ordinal()];
            if (pending != null) coordinates[changed.ordinal()].reject(pending, text.text("overflow"));
            model.problem.set(text.text("overflow"));
            return;
        }
        model.move(target, result -> {
            if (!model.current()) return;
            for (Axis axis : Axis.values()) {
                SceneEditState state = coordinates[axis.ordinal()];
                SceneEditState.Submission pending = submissions[axis.ordinal()];
                if (pending == null) {
                    if (result.success()) state.synchronizeExternal(coordinate(axis));
                } else if (result.success()) state.accept(pending, coordinate(axis));
                else state.reject(pending, result.error);
            }
        });
    }
}
