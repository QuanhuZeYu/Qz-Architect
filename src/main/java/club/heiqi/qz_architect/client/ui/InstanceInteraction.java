package club.heiqi.qz_architect.client.ui;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 页面持有交互状态；关闭释放页面，建造作业由服务器继续管理，停止通过显式命令执行。 */
final class InstanceInteraction implements AutoCloseable {

    final UUID id;
    final HorizontalFacing forward;
    final PositionDraft position;
    final Signal<InstanceFacts> facts;
    final Signal<ConstructionStatus> construction;
    final Signal<Boolean> ready, creative, operating, confirm, removeConfirm;
    final Signal<String> problem, notice;
    final Signal<Frame> transformFrame;
    private final Signal<String> availability;
    private final InstancePort port;
    private final PanelText text;
    private final SingleplayerSession session;
    private final int dimension;
    private List<InstanceFacts> instanceSnapshot;
    private Map<UUID, ConstructionStatus> constructionSnapshot;
    private boolean closed;

    InstanceInteraction(ScenePageContext page, InstancePort port, UUID id, PanelText text) {
        this.port = port;
        this.text = text;
        this.id = id;
        forward = port.forward();
        dimension = port.dimension();
        session = port.session();
        facts = page.domain()
            .signal(null);
        construction = page.domain()
            .signal(null);
        ready = page.domain()
            .signal(false);
        creative = page.domain()
            .signal(false);
        operating = page.domain()
            .signal(false);
        confirm = page.domain()
            .signal(false);
        removeConfirm = page.domain()
            .signal(false);
        problem = page.domain()
            .signal("");
        notice = page.domain()
            .signal("");
        availability = page.domain()
            .signal("");
        transformFrame = page.domain()
            .signal(Frame.WORLD);
        position = new PositionDraft(page, this, text);
        poll();
    }

    boolean current() {
        return !closed && port.current() && session != null && session.active();
    }

    void poll() {
        if (!current()) return;
        boolean nextCreative = port.creative();
        if (creative.get() != nextCreative) cancelConfirm();
        ready.set(session.ready());
        creative.set(nextCreative);
        availability.set(session.problem());
        List<InstanceFacts> instances = session.instances();
        if (instanceSnapshot != instances) {
            instanceSnapshot = instances;
            InstanceFacts next = null;
            for (InstanceFacts item : instances) if (item.id.equals(id) && item.dimension == dimension) {
                next = item;
                break;
            }
            InstanceFacts previous = facts.get();
            if (previous == null ? next != null : next == null || previous.revision != next.revision) {
                facts.set(next);
                position.synchronize();
                cancelConfirm();
            }
        }
        Map<UUID, ConstructionStatus> statuses = session.constructions();
        if (constructionSnapshot != statuses) {
            constructionSnapshot = statuses;
            ConstructionStatus next = statuses.get(id);
            if (!Objects.equals(construction.get(), next)) {
                construction.set(next);
                cancelConfirm();
            }
        }
        if (!canStart()) confirm.set(false);
        if (!canRemove()) removeConfirm.set(false);
    }

    boolean running() {
        ConstructionStatus status = construction.get();
        return status != null && status.canStop();
    }

    boolean constructionBusy() {
        ConstructionStatus status = construction.get();
        return status != null && status.busy();
    }

    boolean actionable() {
        return current() && ready.get() && facts.get() != null && !operating.get();
    }

    boolean originalOrientation() {
        InstanceFacts item = facts.get();
        return item != null && item.transform.isTranslation();
    }

    boolean canStart() {
        InstanceFacts item = facts.get();
        return actionable() && !constructionBusy() && item.contentAvailable();
    }

    boolean canStop() {
        ConstructionStatus status = construction.get();
        return actionable() && status != null && status.canStop();
    }

    boolean canConfigure() {
        return actionable() && !constructionBusy() && !confirming();
    }

    boolean canRemove() {
        return actionable() && !constructionBusy();
    }

    boolean confirming() {
        return confirm.get() || removeConfirm.get();
    }

    boolean direction(Axis axis, boolean reverse) {
        InstanceFacts item = facts.get();
        return item != null && item.construction.axis == axis && item.construction.reverse == reverse;
    }

    String feedback() {
        String unavailable = availability.get();
        if (!ready.get()) return !unavailable.isEmpty() ? unavailable
            : text.text(session == null || !session.active() ? "disabled" : "preparing");
        if (facts.get() == null) return text.text("interaction_removed");
        if (!problem.get()
            .isEmpty()) return problem.get();
        if (!facts.get()
            .contentAvailable()) return facts.get().contentProblem;
        return "";
    }

    void askRestore() {
        poll();
        if (canStart()) {
            cancelConfirm();
            problem.set("");
            notice.set("");
            confirm.set(true);
        }
    }

    void askRemove() {
        poll();
        if (canRemove()) {
            cancelConfirm();
            problem.set("");
            notice.set("");
            removeConfirm.set(true);
        }
    }

    void cancelConfirm() {
        confirm.set(false);
        removeConfirm.set(false);
    }

    void start() {
        poll();
        if (!confirm.get() || !canStart()) return;
        if (creative.get()) submit("restore_submitting", "", reply -> session.restore(id, reply));
        else submit("survival_submitting", "", reply -> session.build(id, reply));
    }

    void stop() {
        poll();
        if (canStop()) submit("restore_stopping", "", reply -> session.stopRestore(id, reply));
    }

    void remove() {
        poll();
        if (removeConfirm.get() && canRemove())
            submit("interaction_removing", "interaction_remove_done", reply -> session.remove(id, reply));
    }

    boolean canMove() {
        return canConfigure();
    }

    boolean canGrab() {
        return canMove() && port.canGrab()
            && facts.get()
                .contentAvailable();
    }

    void move(long[] anchor, Consumer<SingleplayerSession.Outcome<UUID>> completed) {
        InstanceFacts expected = facts.get();
        poll();
        if (!canMove() || expected == null) {
            completed.accept(SingleplayerSession.Outcome.failed(text.text("position_locked")));
            return;
        }
        submit(
            "position_saving",
            "position_saved",
            reply -> session
                .transform(id, expected.revision, expected.transform.move(anchor[0], anchor[1], anchor[2]), reply),
            completed);
    }

    void rotate(Axis axis, int turns) {
        orient(transform -> transform.rotate(axis, turns, transformFrame.get()));
    }

    void mirror(Axis axis) {
        orient(transform -> transform.mirror(axis, transformFrame.get()));
    }

    void resetOrientation() {
        orient(SpatialTransform::resetOrientation);
    }

    private void orient(java.util.function.UnaryOperator<SpatialTransform> change) {
        poll();
        if (!canMove()) return;
        InstanceFacts expected = facts.get();
        submit(
            "transform_saving",
            "transform_saved",
            reply -> session.transform(id, expected.revision, change.apply(expected.transform), reply));
    }

    void grab() {
        poll();
        if (!canGrab()) return;
        try {
            port.grab(id, this::current, message -> { if (current()) problem.set(message); });
        } catch (IllegalArgumentException | IllegalStateException error) {
            problem.set(error.getMessage());
        }
    }

    void configure(Axis axis, boolean reverse) {
        poll();
        if (!canConfigure() || direction(axis, reverse)) return;
        // 方向使用世界轴，其余配置沿用最新服务器事实。
        ConstructionConfig previous = facts.get().construction;
        ConstructionConfig next = new ConstructionConfig(
            axis,
            reverse,
            previous.chunkSlices,
            previous.force,
            previous.retainConnections,
            previous.tracking);
        submit("order_saving", "order_saved", reply -> session.configureConstruction(id, next, reply));
    }

    void tracking(ConstructionConfig.Tracking tracking) {
        poll();
        if (!canConfigure() || facts.get().construction.tracking == tracking) return;
        ConstructionConfig config = facts.get().construction.withTracking(tracking);
        submit("order_saving", "order_saved", reply -> session.configureConstruction(id, config, reply));
    }

    private void submit(String pending, String success, Consumer<Consumer<SingleplayerSession.Outcome<UUID>>> action) {
        submit(pending, success, action, result -> {});
    }

    private void submit(String pending, String success, Consumer<Consumer<SingleplayerSession.Outcome<UUID>>> action,
        Consumer<SingleplayerSession.Outcome<UUID>> completed) {
        cancelConfirm();
        operating.set(true);
        problem.set("");
        notice.set(pending);
        Consumer<SingleplayerSession.Outcome<UUID>> reply = result -> port.post(() -> {
            if (!current()) return;
            // 事实以服务端快照为准，失败时展示原因；页面或世界失效后丢弃回执。
            operating.set(false);
            poll();
            notice.set(result.success() ? success : "");
            if (!result.success()) problem.set(result.error);
            completed.accept(result);
        });
        try {
            action.accept(reply);
        } catch (IllegalArgumentException | IllegalStateException error) {
            operating.set(false);
            notice.set("");
            problem.set(error.getMessage());
            completed.accept(SingleplayerSession.Outcome.failed(error.getMessage()));
        }
    }

    @Override
    public void close() {
        closed = true;
    }
}
