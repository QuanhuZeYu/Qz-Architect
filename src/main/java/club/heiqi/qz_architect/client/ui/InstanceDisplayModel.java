package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.client.ClientInstanceWorkspace;
import club.heiqi.qz_architect.client.InstanceView;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.scene.control.SceneSlider;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 可视草稿归页面，已接受条件归客户端工作台；数值确认后一次发布。 */
final class InstanceDisplayModel implements AutoCloseable {

    final SceneEditState opacity, minimum, maximum;
    private final InstanceInteraction instance;
    private final InstancePort port;
    private final PanelText text;
    private final Computed<InstanceView> heightBounds;
    private final Owner scope;

    InstanceDisplayModel(ScenePageContext page, InstanceInteraction instance, InstancePort port, PanelText text) {
        this.instance = instance;
        this.port = port;
        this.text = text;
        scope = page.scope().child();
        heightBounds = page.domain().computed(scope, () -> {
            InstanceFacts facts = instance.facts.get();
            return facts == null ? null : InstanceView.defaults(facts);
        });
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

    String assistProblem() {
        if (!available()) return text.text("assist_unavailable");
        if (!port.canAssist()) return text.text("assist_host_unavailable");
        if (!instance.id.equals(workspace().selected().get())) return text.text("assist_select_instance");
        if (!instance.facts.get().contentAvailable()) {
            String problem = instance.facts.get().contentProblem;
            return problem.isEmpty() ? text.text("assist_content_unavailable") : problem;
        }
        return "";
    }

    SceneSlider.Model opacitySlider() {
        InstanceView view = view();
        float value = view == null ? 1 : view.opacity;
        return new SceneSlider.Model(0, 1, .01, value, available()).token(Float.floatToIntBits(value));
    }

    void commitOpacity(double value) {
        if (!available()) return;
        configure(view().opacity((float) value));
        // 滑杆确认是新的显式输入；reset 同时淘汰旧草稿与组字路由，避免旧值再次覆盖。
        opacity.reset(Float.toString(view().opacity));
    }

    String layerState() {
        InstanceView view = view();
        if (view == null) return "";
        if (!view.layered) return text.text("view_layers_current_all");
        return view.minY == view.maxY ? text.text("view_layers_current_single", view.minY)
            : text.text("view_layers_current_range", view.minY, view.maxY);
    }

    String layerExtent() {
        InstanceView bounds = heightBounds.get();
        return bounds == null ? "" : text.text("view_layers_available", bounds.minY, bounds.maxY);
    }

    boolean canShiftLayer(boolean next) {
        InstanceView view = view(), bounds = heightBounds.get();
        if (!available() || bounds == null || !view.layered || view.minY < bounds.minY || view.maxY > bounds.maxY)
            return false;
        return next ? view.maxY < bounds.maxY : view.minY > bounds.minY;
    }

    void shiftLayer(boolean next) {
        if (!canShiftLayer(next)) return;
        InstanceView view = view();
        // 先比较有效边界，再同向移动两端；不计算可能跨越 long 全域的区间宽度。
        long min = next ? Math.incrementExact(view.minY) : Math.decrementExact(view.minY);
        long max = next ? Math.incrementExact(view.maxY) : Math.decrementExact(view.maxY);
        configure(view.layers(true, min, max));
        minimum.reset(Long.toString(view().minY));
        maximum.reset(Long.toString(view().maxY));
    }

    @Override
    public void close() { scope.close(); }

    void allLayers() {
        if (available()) configure(view().layers(false, view().minY, view().maxY));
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
