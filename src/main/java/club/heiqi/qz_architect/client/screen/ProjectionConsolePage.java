package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.placement.PlacementFailureText;
import club.heiqi.qz_architect.client.BuildProgressText;
import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.DemandStatus;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout.MaterialLine;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout.ObservationSummary;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import club.heiqi.uilib.host.client.image.MinecraftItemSource;
import club.heiqi.uilib.ui.host.minecraft.control.MinecraftItemList;
import club.heiqi.uilib.ui.scene.image.ImageSource;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAnimatedContent;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDataTable;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneMasterDetail;
import club.heiqi.uilib.ui.scene.control.SceneNotice;
import club.heiqi.uilib.ui.scene.control.SceneNotifications;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneSwitch;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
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

/**
 * 投影工作区：队列、材料和动作由正式控件虚拟化，业务只组合读模型、意图和独立供料槽。
 *
 * <p>两种入口共用同一份详情构建：控制台从队列进入，可以换目标；投影杖从世界内
 * 对着投影实体右键进入，只服务那一份投影，没有队列也没有换目标的入口。</p>
 */
final class ProjectionConsolePage implements ScenePage {
    private static final String P = "qz_architect.placement.";
    private final ClientBlueprintPlacementController controller;
    /** 非 0 表示实体模式：页面锁定这一份投影，队列与目标切换都不存在。 */
    private final long entityId;
    private ScenePageContext page;
    private SceneAppearance style;
    private ReadableSignal<SceneTheme> theme, danger;
    private ReadableSignal<EntranceOptions> entrance;
    private SceneNotifications notifications;
    private Signal<View> view;
    private Signal<Long> selectedId;
    private Signal<ProjectionReadout> selected;
    private Signal<List<MaterialRow>> materials;
    private Signal<ObservationSummary> observation;
    private Signal<ResultDetail> failure;
    private Signal<Boolean> moving, detailOpen;
    private Signal<Integer> moveX, moveY, moveZ;
    private Signal<Long> endTarget;
    private Signal<String> status;
    private Signal<Long> statusTarget;
    private SupplySlot normal, dynamic;
    private Runnable close;
    private String statusKey = "";
    private long feedbackTarget;
    private ResultDetail feedbackDetail = ResultDetail.none();
    private Owner sectionOwner;

    ProjectionConsolePage(ClientBlueprintPlacementController controller) { this(controller, 0L); }

    /**
     * @param entityId 世界内右键命中的投影 id；0 表示从控制台入口进入
     */
    ProjectionConsolePage(ClientBlueprintPlacementController controller, long entityId) {
        this.controller = controller;
        this.entityId = Math.max(0L, entityId);
    }

    void closeWith(Runnable close) { this.close = close; }

    @Override
    public void build(ScenePageContext context) {
        page = context;
        style = BlueprintUi.appearance(page);
        theme = () -> style.colors.get().source;
        view = page.domain().signal(null);
        selectedId = page.domain().signal(0L);
        selected = page.domain().signal(null);
        materials = page.domain().signal(Collections.emptyList());
        observation = page.domain().signal(null);
        failure = page.domain().signal(feedbackDetail);
        moving = page.domain().signal(false);
        detailOpen = page.domain().signal(false);
        moveX = page.domain().signal(0); moveY = page.domain().signal(0); moveZ = page.domain().signal(0);
        endTarget = page.domain().signal(0L);
        status = page.domain().signal(statusKey);
        statusTarget = page.domain().signal(feedbackTarget);
        normal = new SupplySlot(SupplyMode.NORMAL);
        dynamic = new SupplySlot(SupplyMode.REPLENISH);
        Signal<Boolean> motion = page.domain().signal(true);
        page.motionPolicy(() -> motion.get() ? MotionPolicy.NORMAL : MotionPolicy.OFF);
        danger = page.domain().computed(page.scope(), () -> {
            SceneTheme t = theme.get(); int error = style.colors.get().error;
            return t.withColors(t.panel, error, error, error, t.focus, t.disabled, t.disabledText,
                t.tooltip, t.tooltipText).withTextStyle(t.textStyle.withColor(0xFFFFFFFF));
        });
        entrance = page.domain().computed(page.scope(), () -> new EntranceOptions(
            theme.get().spatialMotion, theme.get().feedbackMotion, 0, 12));
        notifications = SceneNotifications.createToast(page, theme, 3,
            () -> new SceneNotifications.Options(SceneNotifications.Position.TOP_CENTER));
        observe();
        detailOpen.set(selected.get() != null);
        SceneNode tools = SceneLayouts.wrap(8)
            .add(ArchitectPageLayout.themeToggle(style))
            .add(SceneSwitch.create(page, motion, () -> BlueprintUi.tr("qz_architect.ui.motion"), theme, motion::set))
            .add(style.action(label("console.close"), null,
                SceneCommand.of(() -> !moving.get(), close), SceneAppearance.Role.GHOST));
        SceneNode title = ArchitectPageLayout.heading(page, style,
            label(entityMode() ? "entity.title" : "section.console"),
            () -> BlueprintUi.tr("qz_architect.ui.projections.description"), tools);
        SceneNode body = entityMode() ? detail()
            : SceneMasterDetail.create(page, queue(), detail(),
                () -> new SceneMasterDetail.Policy(wide(), detailOpen.get() && selected.get() != null, 2, 5, 1,
                    style.colors.get().border));
        SceneNode shell = ArchitectPageLayout.frame(page, style, title, body, style.label(label("detail.authority"), .78f, true))
            .bind(NodeBinding.value(() -> !moving.get(), SceneNode::visible));
        SceneNode move = movePage().bind(NodeBinding.value(moving, SceneNode::visible));
        SceneNode root = SceneLayouts.overlay().add(shell).add(move).add(endDialog()).add(notifications.node())
            .bind(NodeBinding.value(() -> moving.get() ? 0 : style.colors.get().canvas, SceneNode::background))
            .onEscape(() -> {
                if (controller.isMoving()) perform(controller::cancelMove);
                // 实体模式没有队列可退回：Esc 直接离开这个投影
                else if (!entityMode() && !wide() && detailOpen.get()) detailOpen.set(false);
                else close.run();
                return true;
            });
        page.own(() -> { if (page == context) page = null; });
        // 首帧就用控制器事实填充读模型：实体页的目标是既定的，不能先闪一帧“不存在”
        observe();
        page.mountOwned(root);
    }

    private SceneNode queue() {
        ReadableSignal<List<ProjectionReadout>> items = page.domain().computed(page.scope(),
            () -> view.get() == null ? Collections.emptyList() : view.get().getProjections());
        SceneVirtualList<ProjectionReadout, Long> rows = SceneVirtualList.create(page, items,
            ProjectionReadout::getId, item -> {
                Owner owner = page.scope().child();
                ReadableSignal<String> name = page.domain().computed(owner, () -> BlueprintUi.tr(P + "console.selected",
                    item.get().getId(), item.get().getOwnerName()));
                ReadableSignal<String> state = page.domain().computed(owner, () -> BlueprintUi.tr(P + "console.state_and_run",
                    BlueprintUi.tr(PlacementStatusKeys.projectionStateKey(item.get().getState())),
                    item.get().getRun() == null ? "" : BlueprintUi.tr(PlacementStatusKeys.runPhaseKey(item.get().getRun().getPhase()))));
                ReadableSignal<String> anchor = page.domain().computed(owner, () -> BlueprintUi.tr(P + "readout.origin",
                    item.get().getOriginX(), item.get().getOriginY(), item.get().getOriginZ()));
                SceneNode content = BlueprintUi.column(4)
                    .add(style.label(name, 1, false)).add(style.label(state, .82f, true)).add(style.label(anchor, .8f, true));
                return style.action(name, content, SceneCommand.of(() -> !moving.get(), () -> {
                    controller.selectProjection(item.get().getId()); observe(); detailOpen.set(true);
                }), SceneAppearance.Role.GHOST, () -> selectedId.get().longValue() == item.get().getId())
                    .size(Size.fill(1), Size.natural()).own(owner);
            }, () -> new SceneVirtualList.Options().estimatedRowHeight(Math.round(theme.get().textStyle.logicalEm * 5))
                .overscan(Math.round(theme.get().textStyle.logicalEm * 8)));
        SceneNode empty = BlueprintUi.column(6)
            .add(style.label(text(() -> BlueprintUi.tr(P + (view.get() == null ? "console.no_view" : "console.no_rows"))), 1, true))
            .bind(NodeBinding.value(() -> items.get().isEmpty(), SceneNode::visible));
        SceneNode heading = BlueprintUi.column(6)
            .add(style.label(() -> BlueprintUi.tr("qz_architect.management.projections"), 1f, false))
            .add(style.label(label("projection.none"), .85f, true)
                .bind(NodeBinding.value(() -> selected.get() == null && !items.get().isEmpty(), SceneNode::visible)))
            .add(style.line());
        return style.card(SceneLayouts.frame(heading,
            SceneLayouts.overlay().add(rows.node()).add(SceneLayouts.center(empty)), new SceneNode()))
            .size(Size.fill(1), Size.fill(1));
    }

    private SceneNode detail() {
        Signal<String> tab = page.domain().signal("materials");
        List<SceneTabs.Tab<String>> tabs = Arrays.asList(
            new SceneTabs.Tab<>("materials", label("console.material"), () -> animated("materials", this::materialPage)),
            new SceneTabs.Tab<>("run", () -> BlueprintUi.tr("qz_architect.ui.projections.supply_run"),
                () -> animatedScroll("run", this::runPage)),
            new SceneTabs.Tab<>("actions", () -> BlueprintUi.tr("qz_architect.ui.projections.actions"),
                () -> animatedScroll("actions", this::operationsPage)),
            new SceneTabs.Tab<>("diagnostics", label("diagnostics"), () -> animatedScroll("diagnostics", this::diagnosticsPage)));
        SceneNode header = BlueprintUi.column(6)
            .add(style.action(label("console.back"), null, SceneCommand.of(() -> !moving.get(), () -> detailOpen.set(false)), SceneAppearance.Role.GHOST)
                .bind(NodeBinding.value(() -> !wide() && !entityMode(), SceneNode::visible)))
            .add(style.label(text(() -> selected.get() == null ? BlueprintUi.tr(P + "projection.none")
                : BlueprintUi.tr(P + "console.selected", selected.get().getId(), selected.get().getOwnerName())), 1.25f, false))
            .add(style.label(text(this::identityText), .82f, true))
            .add(style.error(text(() -> closing() ? BlueprintUi.tr(P + "console.closing") : "")));
        SceneNode content = SceneTabs.create(page, () -> tabs, tab, tab::set, theme).node();
        SceneNode detail = SceneLayouts.frame(boundedScroll(header, .14f, 8), content, actions())
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::padding))
            .bind(NodeBinding.value(() -> selected.get() != null, SceneNode::visible));
        SceneNode empty = style.label(label(entityMode() ? "entity.missing" : "projection.none"), 1, true)
            .bind(NodeBinding.value(() -> selected.get() == null, SceneNode::visible));
        return SceneLayouts.overlay().add(detail).add(empty);
    }

    private SceneNode materialPage() {
        List<SceneDataTable.Column<MaterialRow, String>> base = new ArrayList<>();
        base.add(column("P", "console.prefix", 4, 1, row -> budgetPrefixKnown() ? Long.toString(row.line.getBudgetPrefix()) : "—"));
        base.add(column("M", "console.budget", 4, 1, row -> selected.get() != null && selected.get().isBudgetEnabled() && selected.get().getBudgetStatus() == BudgetStatus.VALID
            ? Long.toString(row.line.getBudgetTotal()) : "—"));
        base.add(column("S", "console.supplied", 4, 1, row -> Long.toString(row.line.getSuppliedTotal())));
        base.add(column("B", "console.balance", 4, 1, row -> Long.toString(row.line.getBufferBalance())));
        base.add(column("D", "console.demand", 4, 1, row -> demandValid() ? Long.toString(row.line.getRunDemand()) : "—"));
        base.add(column("missing", "console.missing", 5, 1, row -> demandValid() ? Long.toString(row.line.getRunMissing()) : "—"));
        SceneDataTable.Column<MaterialRow, String> opening = column("closing", "console.closing_opening", 5, 1,
            row -> Long.toString(row.line.getClosingOpeningBalance()));
        ReadableSignal<List<SceneDataTable.Column<MaterialRow, String>>> columns = page.domain().computed(sectionOwner == null ? page.scope() : sectionOwner, () -> {
            if (!closing()) return base;
            List<SceneDataTable.Column<MaterialRow, String>> all = new ArrayList<>(base); all.add(opening); return all;
        });
        SceneDataTable<MaterialRow, Integer, String> table = MinecraftItemList.create(page, materials,
            row -> row.index, "material", label("console.material"), row -> row.image.source(),
            row -> ProjectionConsoleText.materialName(row.line), columns,
            () -> new SceneDataTable.Options().columnGap(theme.get().gap)
                .rows(new SceneVirtualList.Options().overscan(Math.round(theme.get().textStyle.logicalEm * 6))), theme);
        SceneNode noRows = style.label(label("console.no_materials"), .85f, true)
            .bind(NodeBinding.value(() -> materials.get().isEmpty(), SceneNode::visible));
        // 预算、需求与结算说明归可滚动概览；材料页只把有限视口交给虚拟表格。
        return SceneLayouts.overlay().add(table.node()).add(noRows);
    }

    /** 读模型只含注册名、damage 和匹配标记；图标为展示样本，不伪造未传输的 NBT。 */
    private static ImageSource materialImage(MaterialLine line) {
        Object item = Item.itemRegistry.getObject(line.getName());
        return item instanceof Item
            ? new MinecraftItemSource(new ItemStack((Item) item, 1, line.getDamage()))
            : ImageSource.parse("item:" + line.getName(), MinecraftItemSource::parse);
    }

    private SceneDataTable.Column<MaterialRow, String> column(String id, String title, int minEm, int weight,
            Function<MaterialRow, String> value) {
        return new SceneDataTable.Column<>(id,
            () -> Size.fill(weight).bounds(Math.round(theme.get().textStyle.logicalEm * minEm), Integer.MAX_VALUE),
            () -> {
                Owner owner = page.scope().child();
                return style.label(page.domain().computed(owner, () -> BlueprintUi.tr(P + title)), .78f, true).own(owner);
            }, item -> {
                Owner owner = page.scope().child();
                ReadableSignal<String> rendered = page.domain().computed(owner, () -> value.apply(item.get()));
                return style.label(rendered, .83f, false).own(owner);
            });
    }

    private SceneNode runPage() {
        SceneNode summary = BlueprintUi.column(0)
            .add(ArchitectPageLayout.section(style, label("console.budget"), () -> "",
                style.label(text(() -> ProjectionConsoleText.budget(selected.get())), .85f, false)))
            .add(ArchitectPageLayout.section(style, label("console.demand"), () -> "",
                style.label(text(() -> ProjectionConsoleText.demand(selected.get())), .85f, false)))
            .add(style.label(text(() -> ProjectionConsoleText.totals(selected.get())), .8f, true))
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::gap));
        SceneNode build = BlueprintUi.column(6)
            .add(BuildProgressText.create(page, controller.getBuildProgressStage(), controller.getBuildProgressLine())
                .add(style.label(controller.getBuildActionSummary(), .85f, true)))
            .add(style.label(text(() -> ProjectionConsoleText.run(selected.get())), .9f, false));
        return BlueprintUi.column(0)
            .add(summary)
            .add(ArchitectPageLayout.section(style, label("build.status_heading"), label("build.hint"), build))
            .add(supplyCard(normal, "projection.fill_button", "supply.normal_hint"))
            .add(supplyCard(dynamic, "projection.replenish_button", "supply.replenish_hint"))
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::gap));
    }

    private SceneNode supplyCard(SupplySlot slot, String title, String hint) {
        SceneNode content = BlueprintUi.column(6)
            .add(style.label(slot.description(), .85f, false))
            .add(SceneLayouts.wrap(() -> theme.get().gap)
                .add(style.action(label(title), null, slot.command(), SceneAppearance.Role.OUTLINE)
                    .bind(NodeBinding.value(() -> !closing(), SceneNode::visible))));
        return ArchitectPageLayout.section(style, label(title), label(hint), content);
    }

    private SceneNode diagnosticsPage() {
        return ArchitectPageLayout.section(style, label("diagnostics"), () -> "", BlueprintUi.column(6)
            .add(style.label(text(() -> ProjectionConsoleText.observation(selected.get(), observation.get())), .85f, false))
            .add(style.error(text(() -> PlacementFailureText.describe(diagnosticDetail())))));
    }

    private SceneNode actions() {
        ReadableSignal<String> message = text(() -> statusTarget.get().equals(selectedId.get())
            ? BlueprintUi.tr(status.get()) : "");
        SceneNode feedback = style.label(message, .85f, false)
            .bind(NodeBinding.value(() -> !message.get().isEmpty(), SceneNode::visible));
        SceneNode build = style.action(label("projection.build_button"), null, SceneCommand.of(() -> canOperate()
            && selected.get().getState() != ProjectionState.BUILDING, () -> perform(controller::buildProjection)), SceneAppearance.Role.PRIMARY)
            .bind(NodeBinding.value(() -> !closing(), SceneNode::visible));
        // 高频主操作留在紧凑操作区；供料回执、位置调整和终结交给各自内容页。
        return boundedScroll(SceneLayouts.split(feedback, build,
            () -> new SceneLayouts.SplitOptions(ArchitectPageLayout.em(style, 12), theme.get().gap)), .10f, 5);
    }

    private SceneNode operationsPage() {
        SceneNode manipulation = SceneLayouts.wrap(() -> theme.get().gap)
            .add(style.action(label("projection.move_button"), null, SceneCommand.of(this::mayReposition,
                () -> perform(controller::beginMove)), SceneAppearance.Role.OUTLINE))
            .add(style.action(label("console.marked"), null, SceneCommand.of(this::mayReposition,
                () -> perform(controller::reeditProjection)), SceneAppearance.Role.GHOST));
        SceneNode position = ArchitectPageLayout.section(style, label("editor.position"), label("console.move_hint"), manipulation)
            .bind(NodeBinding.value(() -> !closing(), SceneNode::visible));
        SceneNode terminate = SceneButton.create(page, text(() -> BlueprintUi.tr(P + (closing() ? "console.end_retry" : "console.end"))), danger,
            SceneCommand.of(() -> selected.get() != null && !moving.get(), () -> endTarget.set(selectedId.get())));
        return BlueprintUi.column(0)
            .add(position)
            .add(ArchitectPageLayout.section(style, label("console.end"), label("console.end_hint"),
                SceneLayouts.wrap(() -> theme.get().gap).add(terminate)))
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::gap));
    }

    private SceneNode movePage() {
        PlacementStepControls movement = new PlacementStepControls(page, style, controller, moving, this::perform);
        SceneNode content = BlueprintUi.column(10)
            .add(style.label(label("status.moving"), 1.15f, false))
            .add(style.label(text(() -> BlueprintUi.tr(P + "console.move_target", moveX.get(), moveY.get(), moveZ.get())), .95f, false))
            .add(movement.node()).add(style.label(label("console.move_hint"), .8f, true))
            .add(style.error(text(() -> statusTarget.get().equals(selectedId.get()) ? BlueprintUi.tr(status.get()) : "")));
        SceneNode footer = SceneLayouts.wrap(6)
            .add(style.action(label("projection.move_cancel_button"), null, SceneCommand.of(moving,
                () -> perform(controller::cancelMove)), SceneAppearance.Role.OUTLINE))
            .add(style.action(label("projection.move_confirm_button"), null,
                SceneCommand.of(() -> moving.get() && selected.get() != null && !closing(),
                    () -> perform(controller::submitMove)), SceneAppearance.Role.PRIMARY));
        SceneNode inspector = style.card(SceneLayouts.frame(new SceneNode(), scroll(content), footer))
            .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::padding))
            .bind(SceneMotion.enter(entrance))
            .bind(SceneMotion.presence(moving, () -> new PresenceOptions(theme.get().feedbackMotion).budget(1)));
        // MOVE 只保留锚点步进、确认、取消；队列、供料、建造与终结都不在这个上下文内。
        return SceneMasterDetail.create(page, new SceneNode(), inspector,
            () -> new SceneMasterDetail.Policy(wide(), true, 7, 3, 0, 0))
            .bind(movement.shortcuts());
    }

    private SceneNode endDialog() {
        SceneNode keep = style.action(label("cancel"), null,
            () -> endTarget.set(0L), SceneAppearance.Role.OUTLINE);
        SceneNode end = SceneButton.create(page, label("console.end"), danger,
            SceneCommand.of(() -> endTarget.get() > 0L && endTarget.get().equals(selectedId.get())
                && selected.get() != null && !moving.get(), () -> {
                    endTarget.set(0L); perform(controller::cancelProjection);
                }));
        return SceneDialog.create(page, theme, () -> endTarget.get() > 0L,
            () -> new SceneDialog.Options(BlueprintUi.tr(P + "console.end_title", endTarget.get()),
                Math.round(theme.get().textStyle.logicalEm * 36), Math.round(theme.get().textStyle.logicalEm * 24)),
            new SceneDialog.Content(style.label(text(() -> BlueprintUi.tr(P + "console.end_title", endTarget.get())), 1.2f, false),
                scroll(style.label(label("console.end_hint"), .95f, true)), SceneLayouts.wrap(6).add(keep).add(end), keep,
                () -> endTarget.set(0L)));
    }

    /** MC tick只接收控制器事实；视图/选择变更才投影材料行，不逐帧格式化读数。 */
    void observe() {
        if (page == null || page.scope().isDisposed()) return;
        View nextView = controller.getProjectionView();
        long nextId = entityMode() ? entityId : controller.getCurrentProjectionId();
        View previousView = view.get();
        boolean viewChanged = (previousView == null) != (nextView == null)
            || previousView != null && nextView != null && (previousView.getRevision() != nextView.getRevision()
                || !previousView.getProjections().equals(nextView.getProjections()));
        if (viewChanged || selectedId.get().longValue() != nextId) {
            view.set(nextView); selectedId.set(nextId);
            ProjectionReadout next = null;
            if (nextView != null) for (ProjectionReadout candidate : nextView.getProjections()) {
                if (candidate.getId() == nextId) { next = candidate; break; }
            }
            if (selected.get() != next) {
                selected.set(next);
                List<MaterialRow> projected = new ArrayList<>();
                if (next != null) {
                    int index = 0;
                    List<MaterialRow> previous = materials.get();
                    for (MaterialLine line : next.getMaterials()) {
                        projected.add(new MaterialRow(index, line, index < previous.size() ? previous.get(index) : null));
                        index++;
                    }
                }
                materials.set(Collections.unmodifiableList(projected));
            }
            if (next == null) detailOpen.set(false);
        }
        moving.set(controller.isMoving());
        moveX.set(controller.getMoveTargetX()); moveY.set(controller.getMoveTargetY()); moveZ.set(controller.getMoveTargetZ());
        ObservationSummary nextObservation = selected.get() == null ? null : controller.getObservationSummary(selectedId.get());
        if (!sameObservation(observation.get(), nextObservation)) observation.set(nextObservation);
        normal.observe(); dynamic.observe();
    }

    void refresh(String key) {
        refresh(key, controller.getCurrentProjectionId(), ResultDetail.none());
    }

    /** 捕获事件当时的原目标和载荷；tick 只更新读模型，不读取可能属于其他投影的全局失败。 */
    void refresh(String key, long projectionId, ResultDetail detail) {
        statusKey = key == null ? "" : key;
        feedbackTarget = projectionId;
        feedbackDetail = detail == null ? ResultDetail.none() : detail;
        if (page != null) {
            status.set(statusKey); statusTarget.set(feedbackTarget); failure.set(feedbackDetail); observe();
        }
    }

    private ResultDetail diagnosticDetail() {
        if (statusTarget.get().equals(selectedId.get()) && failure.get().getKind() != ResultDetail.Kind.NONE) return failure.get();
        ProjectionReadout target = selected.get();
        return target != null && target.getOutcome() != null ? target.getOutcome().getDetail() : ResultDetail.none();
    }
    void toast(boolean error, String message) {
        if (page != null && !page.scope().isDisposed()) notifications.show(
            () -> new SceneNotice.Message(error ? SceneNotice.Kind.ERROR : SceneNotice.Kind.SUCCESS, "", message), 4_000_000_000L);
    }
    private void perform(Runnable action) {
        try { action.run(); }
        catch (RuntimeException failure) {
            QzArchitect.LOG.error("投影控制台动作失败", failure);
            controller.reportActionFailure("projection");
        } finally { observe(); }
    }
    private SceneNode scroll(SceneNode content) {
        return SceneScrollArea.create(page, content, () -> new SceneScrollArea.Options(), theme).node();
    }
    /** 页内附属信息可滚动且有界，正文尺寸仍完全由 UILib 的 frame 分配。 */
    private SceneNode boundedScroll(SceneNode content, float viewportShare, float maximumEm) {
        return scroll(content).bind(NodeBinding.value(
            () -> Math.max(0, Math.min(Math.round(page.viewportHeight().get() * viewportShare),
                ArchitectPageLayout.em(style, maximumEm))),
            (node, height) -> node.size(Size.fill(1), Size.natural().bounds(0, height))));
    }
    private SceneNode animatedScroll(String key, Supplier<SceneNode> content) {
        return animated(key, () -> scroll(content.get()));
    }
    private SceneNode animated(String key, Supplier<SceneNode> content) {
        return SceneAnimatedContent.create(page, () -> key, value -> value, ignored -> section(content), entrance)
            .size(Size.fill(1), Size.fill(1));
    }
    private static boolean sameObservation(ObservationSummary a, ObservationSummary b) {
        if (a == b) return true;
        return a != null && b != null && a.getTargetGeneration() == b.getTargetGeneration()
            && a.getRuleGeneration() == b.getRuleGeneration() && a.getObservationGeneration() == b.getObservationGeneration()
            && a.getConnectionEpoch() == b.getConnectionEpoch() && a.getChunkEpoch() == b.getChunkEpoch()
            && a.getBatch() == b.getBatch() && a.getSatisfied() == b.getSatisfied() && a.getMissing() == b.getMissing()
            && a.getContentPending() == b.getContentPending() && a.getUnobserved() == b.getUnobserved()
            && a.getUnsupported() == b.getUnsupported() && a.getIgnored() == b.getIgnored()
            && a.isComplete() == b.isComplete() && a.getDiagnostic().equals(b.getDiagnostic());
    }
    private boolean entityMode() { return entityId > 0L; }
    private boolean wide() { return page.viewportWidth().get() >= Math.round(theme.get().textStyle.logicalEm * 64); }
    private boolean closing() { return selected.get() != null && selected.get().getState() == ProjectionState.CLOSING; }
    private boolean canOperate() { return selected.get() != null && !moving.get() && !closing(); }
    private boolean mayReposition() {
        if (!canOperate()) return false;
        ProjectionReadout value = selected.get();
        // 只拒绝协议已经证明的 BUILD 冻结；缺少持久冻结字段时由服务端回执裁决未知资格。
        return value.getState() != ProjectionState.BUILDING && value.getState() != ProjectionState.COMPLETE
            && (value.getIdentity() == null || value.getIdentity().getOperation() != Operation.BUILD.getCode());
    }
    private boolean budgetPrefixKnown() {
        ProjectionReadout value = selected.get();
        return value != null && value.isBudgetEnabled()
            && (value.getBudgetStatus() == BudgetStatus.PARTIAL || value.getBudgetStatus() == BudgetStatus.VALID);
    }
    private boolean demandValid() { return selected.get() != null && selected.get().getDemandStatus() == DemandStatus.VALID; }
    private ReadableSignal<String> label(String key) { return text(() -> BlueprintUi.tr(P + key)); }
    private ReadableSignal<String> text(Supplier<String> source) {
        return page.domain().computed(sectionOwner == null ? page.scope() : sectionOwner, source);
    }
    /** 分区反复挂载时，文本与表列投影跟随本次业务内容释放。 */
    private SceneNode section(Supplier<SceneNode> content) {
        Owner owner = page.scope().child(), previous = sectionOwner;
        sectionOwner = owner;
        try { return content.get().own(owner); }
        catch (RuntimeException | Error failure) { owner.dispose(); throw failure; }
        finally { sectionOwner = previous; }
    }
    private String identityText() {
        ProjectionReadout value = selected.get();
        return value == null ? "" : BlueprintUi.tr(PlacementStatusKeys.projectionStateKey(value.getState())) + " · "
            + BlueprintUi.tr(P + "readout.origin", value.getOriginX(), value.getOriginY(), value.getOriginZ()) + " · "
            + BlueprintUi.tr(P + "layer_order.value", value.getLayerOrder().getAxis() == 0 ? "X" : value.getLayerOrder().getAxis() == 1 ? "Y" : "Z",
                BlueprintUi.tr(P + (value.getLayerOrder().getDirection() == club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.DESCENDING
                    ? "layer_order.descending" : "layer_order.ascending")));
    }

    private final class SupplySlot {
        final SupplyMode mode;
        final Signal<Boolean> pending;
        final Signal<Receipt> receipt;
        final Signal<SupplySnapshot> snapshot;
        SupplySlot(SupplyMode mode) {
            this.mode = mode;
            pending = page.domain().signal(false);
            receipt = page.domain().signal(null);
            snapshot = page.domain().signal(null);
        }
        void observe() {
            pending.set(controller.isSupplyRequestPending(mode));
            receipt.set(controller.getSupplyReceipt(mode));
            SupplySnapshot next = controller.getSupplySnapshot(mode);
            SupplySnapshot previous = snapshot.get();
            if ((next == null) != (previous == null) || next != null && (next.getRequestId() != previous.getRequestId()
                || next.getRun() != previous.getRun() || next.getOutcome() != previous.getOutcome()
                || !next.getIdentity().sameRun(previous.getIdentity()))) snapshot.set(next);
        }
        ReadableSignal<String> description() {
            return text(() -> ProjectionConsoleText.supply(pending.get(), receipt.get(), snapshot.get()));
        }
        SceneCommand command() {
            // 两个槽只关自己的 pending/活动运行；预算或 D 未知不是全局 busy，等待服务端回执裁决。
            return SceneCommand.of(() -> canOperate() && !pending.get()
                && (snapshot.get() == null || snapshot.get().getOutcome() != null),
                () -> perform(() -> controller.supplyProjection(mode)));
        }
    }

    private static final class MaterialRow {
        final int index;
        final MaterialLine line;
        final MaterialImage image;
        MaterialRow(int index, MaterialLine line, MaterialRow previous) {
            this.index = index; this.line = line;
            image = previous != null && previous.line.getName().equals(line.getName())
                && previous.line.getDamage() == line.getDamage() ? previous.image : new MaterialImage(line);
        }
    }

    /** 只在进入可见区时创建快照；纯数量更新沿用来源，缓存随材料行移除而释放。 */
    private static final class MaterialImage {
        private final MaterialLine sample;
        private ImageSource source;
        MaterialImage(MaterialLine sample) { this.sample = sample; }
        ImageSource source() {
            if (source == null) source = materialImage(sample);
            return source;
        }
    }
}
