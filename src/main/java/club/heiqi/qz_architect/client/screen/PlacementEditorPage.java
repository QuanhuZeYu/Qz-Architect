package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.client.ClientBlueprintLimitSync;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfigSchema;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.client.placement.PlacementFailureText;
import club.heiqi.qz_architect.client.placement.PlacementGhostStats;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAnimatedContent;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneMasterDetail;
import club.heiqi.uilib.ui.scene.control.SceneNotice;
import club.heiqi.uilib.ui.scene.control.SceneNotifications;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.control.SceneSwitch;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.motion.EntranceOptions;
import club.heiqi.uilib.ui.scene.motion.MotionPolicy;
import club.heiqi.uilib.ui.scene.motion.PresenceOptions;
import club.heiqi.uilib.ui.scene.motion.SceneMotion;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 世界优先的放置编辑；唯一草稿归 session，页面只持临时选档、披露和动效偏好。 */
final class PlacementEditorPage implements ScenePage {
    private static final String PREFIX = "qz_architect.placement.";
    private static final String[][] DIRECTIONS = {{"east", "west"}, {"up", "down"}, {"south", "north"}};
    private final ClientBlueprintPlacementController controller;
    private ScenePageContext page;
    private SceneAppearance style;
    private ReadableSignal<SceneTheme> theme;
    private SceneNotifications notifications;
    private Signal<Long> revision;
    private Signal<String> status;
    private Signal<Boolean> inspector, diagnostics, cancelOpen, savingCamera;
    private ReadableSignal<Boolean> editable;
    private ReadableSignal<SceneTheme> danger;
    private ReadableSignal<EntranceOptions> entrance;
    private Runnable close;
    private String statusKey = PREFIX + "status.ready";
    private long serial;
    private ClientPlacementSession seenSession;
    private RegionBounds seenBounds;
    private Blueprint seenBlueprint;
    private OrthogonalTransform seenTransform;
    private PlacementGhostStats seenGhost;
    private ResultDetail seenFailure;
    private int seenFlags, seenLimit;
    private float seenYaw, seenPitch;
    private LayerOrder seenLayerOrder;
    private Owner sectionOwner;
    private List<SceneSelect.Option<Integer>> angleOptions;

    PlacementEditorPage(ClientBlueprintPlacementController controller) {
        this.controller = controller;
        if (controller.getSession() == null) throw new IllegalStateException("放置页面需要活动草稿");
    }

    void closeWith(Runnable close) { this.close = close; }

    @Override
    public void build(ScenePageContext context) {
        page = context;
        style = BlueprintUi.appearance(page);
        theme = () -> style.colors.get().source;
        revision = page.domain().signal(0L);
        status = page.domain().signal(statusKey);
        inspector = page.domain().signal(true);
        diagnostics = page.domain().signal(false);
        cancelOpen = page.domain().signal(false);
        savingCamera = page.domain().signal(false);
        int angleDefault = QzArchitectClientConfig.angleStepDefault();
        angleStep = page.domain().signal(angleDefault);
        angleOptions = PlacementStepControls.options(QzArchitectClientConfigSchema.ladderWith(
            QzArchitectClientConfigSchema.ANGLE_STEP_LADDER, angleDefault));
        Signal<Boolean> motion = page.domain().signal(true);
        page.motionPolicy(() -> motion.get() ? MotionPolicy.NORMAL : MotionPolicy.OFF);
        editable = page.domain().computed(page.scope(), () -> {
            revision.get();
            ClientPlacementSession session = controller.getSession();
            return session != null && session.isEditable();
        });
        danger = page.domain().computed(page.scope(), () -> {
            SceneTheme t = theme.get();
            int error = style.colors.get().error;
            return t.withColors(t.panel, error, error, error, t.focus, t.disabled, t.disabledText,
                t.tooltip, t.tooltipText).withTextStyle(t.textStyle.withColor(0xFFFFFFFF));
        });
        entrance = page.domain().computed(page.scope(), () -> new EntranceOptions(
            theme.get().spatialMotion, theme.get().feedbackMotion, 12, 0));
        notifications = SceneNotifications.createToast(page, theme, 3,
            () -> new SceneNotifications.Options(SceneNotifications.Position.TOP_CENTER));
        observe();
        PlacementStepControls movement = new PlacementStepControls(page, style, controller, editable, this::perform);
        Signal<String> active = page.domain().signal("position");
        List<SceneTabs.Tab<String>> sections = Arrays.asList(
            new SceneTabs.Tab<>("position", label("editor.position"), editable, () -> animated("position", () -> position(movement))),
            new SceneTabs.Tab<>("pose", label("editor.pose"), editable, () -> animated("pose", this::pose)),
            new SceneTabs.Tab<>("policy", label("editor.policy"), editable, () -> animated("policy", this::policy)));
        SceneNode headerContent = BlueprintUi.column(6)
            .add(style.label(() -> BlueprintUi.tr("itemGroup.qz_architect"), .78f, true))
            .add(style.label(label("editor.title"), 1.35f, false))
            .add(style.label(text(() -> session() == null ? "" : session().getFileName()), 1, false))
            .add(style.label(text(this::sizeText), .85f, true));
        SceneNode navigation = SceneLayouts.wrap(6)
            .add(ArchitectPageLayout.themeToggle(style))
            .add(style.action(label("editor.world"), null, command(() -> inspector.set(false)), SceneAppearance.Role.GHOST)
                .bind(NodeBinding.value(() -> !wide(), SceneNode::visible)))
            .add(style.action(label("editor.close"), null, command(close), SceneAppearance.Role.GHOST));
        headerContent.add(navigation);
        headerContent.add(SceneSwitch.create(page, motion, () -> BlueprintUi.tr("qz_architect.ui.motion"), theme, motion::set));
        SceneNode header = SceneScrollArea.create(page, headerContent, () -> new SceneScrollArea.Options(), theme).node()
            .bind(NodeBinding.value(() -> Math.round(page.viewportHeight().get() * .28f),
                (node, height) -> node.size(Size.fill(1), Size.natural().bounds(0, Math.max(0, height)))));
        SceneNode tabs = SceneTabs.create(page, () -> sections, active,
            value -> { if (editable.get()) active.set(value); }, theme).node();
        SceneNode feedback = SceneScrollArea.create(page, BlueprintUi.column(4)
            .add(style.label(text(this::statusText), .88f, false))
            .add(style.error(text(this::statusHint)))
            .add(style.error(text(() -> force() ? BlueprintUi.tr(PREFIX + "force_submit_tooltip") : "")))
            .add(style.label(label("editor.submit_hint"), .78f, true)), () -> new SceneScrollArea.Options(), theme).node()
            .bind(NodeBinding.value(() -> Math.round(page.viewportHeight().get() * .24f),
                (node, height) -> node.size(Size.fill(1), Size.natural().bounds(0, Math.max(0, height)))));
        SceneNode footer = BlueprintUi.column(6).add(feedback)
            .add(SceneLayouts.wrap(6)
                .add(style.action(label("editor.cancel"), null, command(() -> cancelOpen.set(true)), SceneAppearance.Role.OUTLINE))
                .add(SceneAppearance.button(page, label("submit"), theme,
                    command(controller::submitPlacement), SceneAppearance.Role.PRIMARY)
                    .bind(NodeBinding.value(() -> !force(), SceneNode::visible)))
                // 现代中性色板不表达危险色；强制提交保留正式危险主题按钮，资格仍来自同一命令。
                .add(SceneButton.create(page, label("submit"), danger, command(controller::submitPlacement))
                    .bind(NodeBinding.value(this::force, SceneNode::visible))));
        SceneNode panel = style.card(SceneLayouts.frame(
            BlueprintUi.column(8).add(header).add(style.line()), tabs,
            BlueprintUi.column(8).add(style.line()).add(footer)))
            .size(Size.fill(1), Size.fill(1))
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::padding))
            .bind(SceneMotion.enter(entrance))
            .bind(SceneMotion.presence(() -> wide() || inspector.get(),
                () -> new PresenceOptions(theme.get().feedbackMotion).budget(1)));
        SceneNode worldActions = SceneLayouts.wrap(6)
            .add(style.action(label("editor.inspect"), null, command(() -> inspector.set(true)), SceneAppearance.Role.OUTLINE)
                .bind(NodeBinding.value(() -> !wide(), SceneNode::visible)))
            .add(style.action(label("editor.close"), null, command(close), SceneAppearance.Role.GHOST));
        SceneNode world = SceneLayouts.frame(new SceneNode(), new SceneNode(), style.card(worldActions));
        SceneNode workspace = SceneMasterDetail.create(page, world, panel,
            () -> new SceneMasterDetail.Policy(wide(), wide() || inspector.get(), 7, 3, 0, 0));
        SceneNode root = SceneLayouts.overlay().add(workspace).add(cancelDialog()).add(notifications.node())
            .bind(movement.shortcuts())
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::padding))
            .onEscape(() -> {
                // 所有本页出口均重新读取同一提交门禁；Esc 普通关闭保留草稿。
                if (mayLeave()) close.run();
                return true;
            });
        page.own(() -> { if (page == context) page = null; });
        page.mountOwned(root);
    }

    private SceneNode position(PlacementStepControls movement) {
        SceneNode follow = SceneSwitch.create(page, () -> {
            QzArchitectClientConfig.preferenceRevision().get();
            return QzArchitectClientConfig.followPlacementCamera();
        }, () -> BlueprintUi.tr("config.qz_architect.followPlacementCamera.label"), theme, this::saveCamera)
            .bind(NodeBinding.value(() -> editable.get() && !savingCamera.get(), SceneNode::enabled));
        return BlueprintUi.column(0)
            .add(ArchitectPageLayout.section(style, label("editor.anchor"), text(this::originText), movement.node()))
            .add(ArchitectPageLayout.section(style, label("editor.camera_follow"),
                () -> BlueprintUi.tr("config.qz_architect.followPlacementCamera.tooltip"), follow))
            .add(preflight())
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::gap));
    }

    private SceneNode pose() {
        String[] axes = {"x", "y", "z"};
        OrthogonalTransform[] rotations = {OrthogonalTransform.quarterTurnX(), OrthogonalTransform.quarterTurnY(),
            OrthogonalTransform.quarterTurnZ()};
        OrthogonalTransform[] mirrors = {OrthogonalTransform.mirrorX(), OrthogonalTransform.mirrorY(), OrthogonalTransform.mirrorZ()};
        SceneNode rotation = SceneLayouts.wrap(() -> theme.get().gap);
        SceneNode mirror = SceneLayouts.wrap(() -> theme.get().gap);
        for (int i = 0; i < axes.length; i++) {
            OrthogonalTransform turn = rotations[i], reflection = mirrors[i];
            rotation.add(style.action(label("transform.rotate_" + axes[i]), null,
                command(() -> controller.applyTransform(turn)), SceneAppearance.Role.OUTLINE));
            mirror.add(style.action(label("transform.mirror_" + axes[i]), null,
                command(() -> controller.applyTransform(reflection)), SceneAppearance.Role.OUTLINE));
        }
        SceneNode history = SceneLayouts.wrap(() -> theme.get().gap)
            .add(style.action(label("transform.reset"), null, command(controller::resetTransform), SceneAppearance.Role.OUTLINE))
            .add(style.action(label("transform.undo"), null, SceneCommand.of(() -> editable.get()
                && session() != null && session().canUndoTransform(), () -> perform(controller::undoTransform)), SceneAppearance.Role.OUTLINE));
        // 临时选档归整页，不随标签卸载丢失；默认值只在本页首次打开时采样。
        SceneNode camera = BlueprintUi.column(6)
            .add(style.label(label("step.angle"), .85f, true))
            .add(SceneSelect.create(page, () -> angleOptions, angleStep,
                value -> { if (editable.get()) angleStep.set(value); }, theme)
                .bind(NodeBinding.value(editable, SceneNode::enabled)))
            .add(SceneLayouts.wrap(6)
                .add(style.action(label("camera.yaw_negative"), null, command(() -> controller.adjustYaw(-angleStep.get())), SceneAppearance.Role.OUTLINE))
                .add(style.action(label("camera.yaw_positive"), null, command(() -> controller.adjustYaw(angleStep.get())), SceneAppearance.Role.OUTLINE)))
            .add(SceneLayouts.wrap(6)
                .add(style.action(label("camera.pitch_negative"), null, command(() -> controller.adjustPitch(-angleStep.get())), SceneAppearance.Role.OUTLINE))
                .add(style.action(label("camera.pitch_positive"), null, command(() -> controller.adjustPitch(angleStep.get())), SceneAppearance.Role.OUTLINE)));
        return BlueprintUi.column(0)
            .add(ArchitectPageLayout.section(style, label("editor.rotation"), text(this::poseText), rotation))
            .add(ArchitectPageLayout.section(style, label("editor.mirror"), () -> "", mirror))
            .add(ArchitectPageLayout.section(style, label("editor.history"), () -> "", history))
            .add(ArchitectPageLayout.section(style, label("section.camera"), text(this::cameraText), camera))
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::gap));
    }

    private Signal<Integer> angleStep;

    private SceneNode policy() {
        List<SceneSelect.Option<LayerOrder>> orders = new ArrayList<>();
        for (int axis : new int[] {PlacementScope.AXIS_Y, PlacementScope.AXIS_X, PlacementScope.AXIS_Z}) {
            for (LayerOrder.Direction direction : LayerOrder.Direction.values()) {
                LayerOrder order = new LayerOrder(axis, direction);
                orders.add(new SceneSelect.Option<>(order, () -> BlueprintUi.tr(PREFIX + "layer_order.value",
                    axis == PlacementScope.AXIS_X ? "X" : axis == PlacementScope.AXIS_Y ? "Y" : "Z",
                    BlueprintUi.tr(PREFIX + (direction == LayerOrder.Direction.DESCENDING
                        ? "layer_order.descending" : "layer_order.ascending")))));
            }
        }
        SceneNode layerOrder = SceneSelect.create(page, () -> orders, () -> session() == null ? LayerOrder.DEFAULT : session().getLayerOrder(),
            order -> { if (editable.get()) perform(() -> controller.setLayerOrder(order.getAxis(),
                order.getDirection() == LayerOrder.Direction.DESCENDING)); }, theme)
            .bind(NodeBinding.value(editable, SceneNode::enabled));
        SceneNode overwrite = BlueprintUi.column(6)
            .add(SceneSwitch.create(page, this::force, label("force"), theme,
                enabled -> { if (editable.get()) perform(() -> controller.setForce(enabled)); })
                .bind(NodeBinding.value(editable, SceneNode::enabled)))
            .add(style.error(text(() -> force() ? BlueprintUi.tr(PREFIX + "force_warning") : "")));
        SceneNode unsupported = SceneSwitch.create(page, () -> session() != null && session().isSkipUnplaceable(), label("skip_unplaceable"), theme,
            enabled -> { if (editable.get()) perform(() -> controller.setSkipUnplaceable(enabled)); })
            .bind(NodeBinding.value(editable, SceneNode::enabled));
        return BlueprintUi.column(0)
            .add(ArchitectPageLayout.section(style, label("layer_order.title"), label("layer_order.hint"), layerOrder))
            .add(ArchitectPageLayout.section(style, label("editor.overwrite"),
                text(() -> BlueprintUi.tr(PREFIX + (force() ? "force_tooltip" : "policy.normal"))), overwrite))
            .add(ArchitectPageLayout.section(style, label("editor.unsupported"), label("policy.skip_unplaceable_hint"), unsupported))
            .add(style.line()).add(style.label(text(this::limitText), .8f, true))
            .add(style.label(label("detail.authority"), .8f, true))
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::gap));
    }

    private SceneNode preflight() {
        SceneNode content = BlueprintUi.column(6)
            .add(SceneSwitch.create(page, diagnostics, label("diagnostics"), theme, diagnostics::set));
        content.add(SceneAnimatedContent.create(page, () -> diagnostics.get() ? Boolean.TRUE : null,
            value -> value, ignored -> section(() -> BlueprintUi.column(6)
                .add(style.label(label("ghost.legend"), .8f, true))
                .add(style.error(text(() -> {
                    revision.get();
                    String title = BlueprintUi.tr(PREFIX + "diagnostics");
                    String detail = PlacementFailureText.describe(controller.getLastFailureDetail());
                    return detail.isEmpty() ? "" : title + "\n" + detail;
                })))), entrance)
            .size(Size.fill(1), Size.natural()));
        return ArchitectPageLayout.section(style, label("section.preflight"), text(() -> {
            revision.get();
            return seenGhost == null || seenGhost.getTotalCells() <= 0
                ? BlueprintUi.tr(PREFIX + "editor.preflight_unknown")
                : BlueprintUi.tr(PREFIX + "ghost.summary", seenGhost.getTotalCells(), seenGhost.getOccupiedCells(),
                    seenGhost.getUnsupportedCells(), seenGhost.getUnknownCells());
        }), content);
    }

    private SceneNode cancelDialog() {
        SceneNode keep = style.action(label("editor.keep"), null,
            command(() -> cancelOpen.set(false)), SceneAppearance.Role.OUTLINE);
        SceneNode discard = SceneButton.create(page, label("editor.cancel"), danger,
            command(() -> { cancelOpen.set(false); controller.cancelPlacement(); }));
        return SceneDialog.create(page, theme, cancelOpen,
            () -> new SceneDialog.Options(BlueprintUi.tr(PREFIX + "editor.cancel_title"),
                Math.round(theme.get().textStyle.logicalEm * 32), Math.round(theme.get().textStyle.logicalEm * 20)),
            new SceneDialog.Content(style.label(label("editor.cancel_title"), 1.2f, false),
                SceneScrollArea.create(page, style.label(label("editor.cancel_hint"), 1, true),
                    () -> new SceneScrollArea.Options(), theme).node(), SceneLayouts.wrap(6).add(keep).add(discard), keep,
                () -> { if (mayLeave()) cancelOpen.set(false); }));
    }

    private SceneNode animated(String key, Supplier<SceneNode> content) {
        return SceneAnimatedContent.create(page, () -> key, value -> value,
            ignored -> section(() -> SceneScrollArea.create(page, content.get(), () -> new SceneScrollArea.Options(), theme).node()),
            entrance).size(Size.fill(1), Size.fill(1));
    }

    private void saveCamera(Boolean value) {
        if (!editable.get() || savingCamera.get()) return;
        savingCamera.set(true);
        ScenePageContext owner = page;
        QzArchitectClientConfig.setFollowPlacementCamera(value).whenComplete((saved, failure) ->
            ArchitectClientRuntime.post(() -> {
                if (page != owner || owner.scope().isDisposed()) return;
                savingCamera.set(false);
                if (failure != null || !Boolean.TRUE.equals(saved)) toast(true, BlueprintUi.tr(PREFIX + "preference_save_failed"));
            }));
    }

    /** MC tick/控制器事件只比较事实水位；未变化时不造树、不格式化文字。 */
    void observe() {
        if (page == null || page.scope().isDisposed()) return;
        ClientPlacementSession session = controller.getSession();
        RegionBounds bounds = session == null ? null : session.getBounds();
        Blueprint blueprint = session == null ? null : session.getBlueprint();
        OrthogonalTransform transform = session == null ? null : session.getTransform();
        int flags = session == null ? 0 : (session.isEditable() ? 1 : 0) | (session.isForce() ? 2 : 0)
            | (session.isSkipUnplaceable() ? 4 : 0) | (session.canUndoTransform() ? 8 : 0);
        float yaw = session == null ? 0 : session.getYawOffset(), pitch = session == null ? 0 : session.getPitchOffset();
        PlacementGhostStats ghost = controller.getGhostStats();
        ResultDetail failure = controller.getLastFailureDetail();
        int limit = ClientBlueprintLimitSync.effectiveMaxBytes();
        LayerOrder layerOrder = session == null ? null : session.getLayerOrder();
        if (session == seenSession && bounds == seenBounds && blueprint == seenBlueprint && transform == seenTransform
            && flags == seenFlags && yaw == seenYaw && pitch == seenPitch && java.util.Objects.equals(ghost, seenGhost)
            && failure == seenFailure && limit == seenLimit && java.util.Objects.equals(layerOrder, seenLayerOrder)) return;
        boolean newFailure = failure != seenFailure;
        seenSession = session; seenBounds = bounds; seenBlueprint = blueprint; seenTransform = transform;
        seenFlags = flags; seenYaw = yaw; seenPitch = pitch; seenGhost = ghost; seenFailure = failure; seenLimit = limit;
        seenLayerOrder = layerOrder;
        revision.set(++serial);
        if (newFailure && failure != null && failure.getKind() != ResultDetail.Kind.NONE) diagnostics.set(true);
    }

    void refresh(String key) {
        statusKey = key == null ? "" : key;
        if (page != null) { status.set(statusKey); observe(); }
    }

    void toast(boolean error, String message) {
        if (page != null && !page.scope().isDisposed()) notifications.show(
            () -> new SceneNotice.Message(error ? SceneNotice.Kind.ERROR : SceneNotice.Kind.SUCCESS, "", message), 4_000_000_000L);
    }

    private void perform(Runnable action) {
        try { action.run(); }
        catch (RuntimeException failure) {
            QzArchitect.LOG.error("放置页面动作失败", failure);
            controller.reportActionFailure("placement");
        }
        finally { observe(); }
    }

    private SceneCommand command(Runnable action) { return SceneCommand.of(this::mayLeave, () -> perform(action)); }
    private boolean mayLeave() { ClientPlacementSession current = session(); return current == null || !current.isSubmitting(); }
    private ClientPlacementSession session() { revision.get(); return controller.getSession(); }
    private boolean force() { ClientPlacementSession current = session(); return current != null && current.isForce(); }
    private boolean wide() { return page.viewportWidth().get() >= Math.round(theme.get().textStyle.logicalEm * 64); }
    private ReadableSignal<String> label(String key) { return text(() -> BlueprintUi.tr(PREFIX + key)); }
    private ReadableSignal<String> text(Supplier<String> source) {
        return page.domain().computed(sectionOwner == null ? page.scope() : sectionOwner, source);
    }

    /** 标签内容可反复挂载，派生文本只活到本次业务分区卸载。 */
    private SceneNode section(Supplier<SceneNode> content) {
        Owner owner = page.scope().child(), previous = sectionOwner;
        sectionOwner = owner;
        try { return content.get().own(owner); }
        catch (RuntimeException | Error failure) { owner.dispose(); throw failure; }
        finally { sectionOwner = previous; }
    }

    private String originText() {
        ClientPlacementSession s = session();
        return s == null ? "" : BlueprintUi.tr(PREFIX + "readout.origin", s.getBounds().minX(), s.getBounds().minY(), s.getBounds().minZ());
    }
    private String sizeText() {
        ClientPlacementSession s = session();
        if (s == null) return "";
        BlueprintHeader h = s.getBlueprint().getHeader();
        return BlueprintUi.tr(PREFIX + "readout.size", h.getSizeX(), h.getSizeY(), h.getSizeZ());
    }
    private String cameraText() {
        ClientPlacementSession s = session();
        return s == null ? "" : BlueprintUi.tr(PREFIX + "readout.camera", s.getYawOffset(), s.getPitchOffset());
    }
    private String limitText() {
        revision.get(); QzArchitectClientConfig.preferenceRevision().get();
        return BlueprintUi.tr(PREFIX + "readout.limit", QzArchitectClientConfig.maxBlueprintBytes(), seenLimit > 0
            ? Integer.toString(seenLimit) : BlueprintUi.tr(PREFIX + "readout.limit_unconfirmed"));
    }
    private String statusText() {
        ClientPlacementSession s = session();
        return BlueprintUi.tr(s != null && s.isSubmitting() ? PREFIX + "status.submitting" : status.get());
    }
    private String statusHint() {
        String key = status.get();
        if (key.equals(PREFIX + "status.out_of_bounds") || key.equals(PREFIX + "status.submitting")
            || key.equals(PREFIX + "result.conflict") || key.equals(PREFIX + "result.not_enough_items")
            || key.equals(PREFIX + "result.unsupported_transform")) return BlueprintUi.tr(key + ".hint");
        return "";
    }
    private String poseText() {
        ClientPlacementSession s = session();
        if (s == null) return "";
        StringBuilder value = new StringBuilder();
        for (int column = 0; column < 3; column++) {
            if (column > 0) value.append(" · ");
            value.append("XYZ".charAt(column)).append('→');
            for (int row = 0; row < 3; row++) {
                int sign = s.getTransform().get(row, column);
                if (sign != 0) value.append(BlueprintUi.tr(PREFIX + "pose." + DIRECTIONS[row][sign > 0 ? 0 : 1]));
            }
        }
        value.append(" · ").append(BlueprintUi.tr(PREFIX + (s.getTransform().determinant() < 0 ? "pose.mirrored" : "pose.unmirrored")));
        return BlueprintUi.tr(PREFIX + "readout.pose", value.toString());
    }
}
