package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.client.ClientInstanceWorkspace;
import club.heiqi.qz_architect.client.InstanceView;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 可视草稿归页面，已接受条件归客户端工作台；数值确认后一次发布。 */
final class InstanceDisplayModel {

    final SceneEditState opacity, minimum, maximum;
    private final InstanceInteraction instance;
    private final InstancePort port;
    private final PanelText text;

    InstanceDisplayModel(ScenePageContext page, InstanceInteraction instance, InstancePort port, PanelText text) {
        this.instance = instance;
        this.port = port;
        this.text = text;
        InstanceView view = view();
        opacity = new SceneEditState(page.domain(), view == null ? "" : Float.toString(view.opacity));
        minimum = new SceneEditState(page.domain(), view == null ? "" : Long.toString(view.minY));
        maximum = new SceneEditState(page.domain(), view == null ? "" : Long.toString(view.maxY));
    }

    ClientInstanceWorkspace workspace() { return port.workspace(); }
    InstanceView view() { return workspace().view(instance.id); }
    boolean available() { return instance.current() && instance.facts.get() != null && view() != null; }
    boolean canAssist() {
        return available() && port.canAssist() && instance.id.equals(workspace().selected().get())
            && instance.facts.get().contentAvailable();
    }

    void synchronize() {
        InstanceView view = view();
        if (view == null) return;
        opacity.synchronizeExternal(Float.toString(view.opacity));
        minimum.synchronizeExternal(Long.toString(view.minY));
        maximum.synchronizeExternal(Long.toString(view.maxY));
    }

    void configure(InstanceView next) {
        if (available()) workspace().configure(instance.id, next);
    }

    void opacity(SceneEditState.Submission submission) {
        if (!available()) return;
        try {
            float value = Float.parseFloat(opacity.text().get().trim());
            if (!Float.isFinite(value) || value < 0 || value > 1) throw new NumberFormatException();
            configure(view().opacity(value));
            opacity.accept(submission, Float.toString(value));
        } catch (NumberFormatException error) {
            opacity.reject(submission, text.text("view_opacity_invalid"));
        }
    }

    void layers(SceneEditState submitted, SceneEditState.Submission submission, boolean single) {
        if (!available()) return;
        try {
            if (minimum.snapshot().get().composing || maximum.snapshot().get().composing)
                throw new IllegalArgumentException(text.text("composing"));
            long min = Long.parseLong(minimum.text().get().trim());
            long max = single ? min : Long.parseLong(maximum.text().get().trim());
            if (min > max) throw new IllegalArgumentException(text.text("view_layers_invalid"));
            configure(view().layers(true, min, max));
            if (submission != null) submitted.accept(submission, Long.toString(submitted == minimum ? min : max));
            minimum.reset(Long.toString(min));
            maximum.reset(Long.toString(max));
        } catch (IllegalArgumentException error) {
            String message = error instanceof NumberFormatException ? text.text("view_layers_invalid") : error.getMessage();
            if (submission != null) submitted.reject(submission, message);
            else workspace().feedback(message);
        }
    }
}
