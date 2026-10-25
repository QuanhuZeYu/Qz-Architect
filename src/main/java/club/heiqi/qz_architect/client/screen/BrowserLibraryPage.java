package club.heiqi.qz_architect.client.screen;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.placement.BlueprintEntryFilter;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAnimatedContent;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCheckBox;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDataTable;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.control.SceneMasterDetail;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTextPolicy;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.motion.EntranceOptions;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 蓝图库只声明业务组合；列宽、虚拟化、滚动、焦点和动效全部沿正式 UILib 控件。 */
final class BrowserLibraryPage implements ScenePage {
    private final LibraryState state;
    private final ClientBlueprintPlacementController controller;

    BrowserLibraryPage(LibraryState state, ClientBlueprintPlacementController controller) {
        this.state = state;
        this.controller = controller;
    }

    @Override
    public void build(ScenePageContext page) {
        long lifetime = state.attach();
        page.own(() -> state.detach(lifetime));
        page.mountOwned(new View(page, state, controller).create());
    }

    private static final class View {
        // 这是逻辑分页的业务边界；真实挂载数量由数据表视口及有限预取决定。
        private static final int PAGE_SIZE = 128;
        private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
        private final ScenePageContext page;
        private final LibraryState state;
        private final ClientBlueprintPlacementController controller;
        private final SceneAppearance style;
        private final ReadableSignal<SceneTheme> theme;
        private final Signal<String> group;
        private final Signal<Integer> sort, pageIndex;
        private final Signal<Boolean> detailActive, renameOpen, groupOpen, deleteOpen, resultOpen;
        private final Signal<LibraryState.Request> request;
        private final Signal<LibraryState.Outcome> presentedResult;
        private final Signal<String> formError;
        private final SceneEditState search;
        private final ReadableSignal<Boolean> split, sidebar;
        private final ReadableSignal<Integer> hidden;
        private final Signal<Integer> tableWidth;
        private final ReadableSignal<String> notice;
        private final ReadableSignal<List<SceneSelect.Option<String>>> groups;
        private final List<SceneSelect.Option<Integer>> sorts;
        private FormBlueprintDialog naming, grouping;
        private SceneDataTable<BlueprintFileLoader.Entry, Path, String> table;

        View(ScenePageContext page, LibraryState state, ClientBlueprintPlacementController controller) {
            this.page = page;
            this.state = state;
            this.controller = controller;
            style = BlueprintUi.appearance(page);
            theme = () -> style.colors.get().source;
            group = page.domain().signal("*");
            sort = page.domain().signal(BlueprintEntryFilter.SORT_NAME);
            pageIndex = page.domain().signal(0);
            detailActive = page.domain().signal(false);
            renameOpen = page.domain().signal(false);
            groupOpen = page.domain().signal(false);
            deleteOpen = page.domain().signal(false);
            resultOpen = page.domain().signal(false);
            request = page.domain().signal(null);
            presentedResult = page.domain().signal(null);
            formError = page.domain().signal("");
            search = new SceneEditState(page.domain(), "");
            tableWidth = page.domain().signal(0);
            notice = page.domain().computed(page.scope(), this::listingNotice);
            groups = page.domain().computed(page.scope(), this::groupOptions);
            sorts = sortOptions();
            split = page.domain().computed(page.scope(), () -> page.viewportWidth().get() >= em(66));
            sidebar = page.domain().computed(page.scope(), () -> page.viewportWidth().get() >= em(90));
            hidden = page.domain().computed(page.scope(), () -> {
                int count = 0;
                for (Path key : state.checked.get()) if (!state.view.get().paths.contains(key)) count++;
                return count;
            });
            page.domain().effect(page.scope(), () -> state.project(state.snapshot.get(),
                new LibraryState.Query(search.text().get(), group.get(), sort.get(), pageIndex.get(), PAGE_SIZE)));
        }

        SceneNode create() {
            SceneNode header = header();
            table = table();
            page.own(table.horizontalViewport().observe(viewport -> {
                // 正式视口只发布呈现宽度，列切换仍由共享声明结算；隐藏/模态期间保留上次有效宽。
                if (viewport != null && viewport.box.width > 0 && tableWidth.get() != viewport.box.width)
                    tableWidth.set(viewport.box.width);
            }));
            SceneNode empty = style.label(() -> BlueprintUi.tr(state.snapshot.get().entries.isEmpty()
                ? "qz_architect.placement.browser.empty" : "qz_architect.placement.browser.no_match"), 1.1f, true)
                .padding(16).bind(NodeBinding.value(() -> state.phase.get() == LibraryState.Phase.READY
                    && !state.filtering.get() && state.view.get().rows.isEmpty(), SceneNode::visible));
            SceneNode master = SceneLayouts.frame(new SceneNode().size(Size.fill(1), Size.fixed(0)),
                SceneLayouts.overlay().add(table.node()).add(SceneLayouts.center(empty)), pager());
            SceneNode detail = detail();
            SceneNode workspace = SceneMasterDetail.create(page, style.card(master).size(Size.fill(1), Size.fill(1)), detail,
                () -> new SceneMasterDetail.Policy(split.get(), state.selected() != null && (split.get() || detailActive.get()),
                    5, 3, 1, style.colors.get().border));
            SceneNode body = BlueprintUi.row(16).size(Size.fill(1), Size.fill(1)).add(sidebar()).add(workspace);
            SceneNode frame = ArchitectPageLayout.frame(page, style, header, body, footer())
                .onEscape(() -> {
                    if (!split.get() && detailActive.get()) { detailActive.set(false); return true; }
                    BlueprintUi.close(null);
                    return true;
                });
            SceneNode root = SceneLayouts.overlay().add(frame);
            addForms(root);
            root.add(deleteDialog()).add(resultDialog());
            return root;
        }

        private SceneNode header() {
            SceneNode tools = SceneLayouts.wrap(8)
                .add(action("qz_architect.placement.browser.refresh", () -> !state.busy(), state::refresh, SceneAppearance.Role.OUTLINE))
                .add(ArchitectPageLayout.themeToggle(style));
            SceneNode top = ArchitectPageLayout.heading(page, style,
                () -> BlueprintUi.tr("qz_architect.placement.browser.title"),
                () -> BlueprintUi.tr("qz_architect.placement.browser.subtitle_filtered",
                    state.view.get().matches, state.snapshot.get().entries.size()), tools);
            SceneSearchField.View field = SceneSearchField.create(page, search, theme, submission -> {
                if (search.accept(submission, submission.text)) pageIndex.set(0);
            }, SceneTextField.SubmitPolicy.INPUT, () -> BlueprintUi.tr("qz_architect.placement.browser.search_placeholder"),
                () -> BlueprintUi.tr("qz_architect.placement.browser.clear_search"), () -> { search.reset(""); pageIndex.set(0); });
            SceneNode filters = SceneLayouts.wrap(8)
                .add(SceneSelect.create(page, groups, group, this::chooseGroup,
                    () -> BlueprintUi.tr("qz_architect.placement.browser.workspace"), theme)
                    .size(Size.natural(), Size.natural()).bind(NodeBinding.value(() -> !sidebar.get(), SceneNode::visible)))
                .add(SceneSelect.create(page, () -> sorts, sort, value -> { sort.set(value); pageIndex.set(0); },
                    () -> BlueprintUi.tr("qz_architect.placement.browser.sort"), theme).size(Size.natural(), Size.natural()));
            SceneNode searchBar = SceneLayouts.split(field.node, filters, () -> new SceneLayouts.SplitOptions(em(20), 8));
            SceneNode batch = SceneLayouts.wrap(8)
                .add(style.label(() -> BlueprintUi.tr("qz_architect.group.selected", state.checked.get().size())
                    + (hidden.get() == 0 ? "" : BlueprintUi.tr("qz_architect.placement.browser.selection_page_hidden", hidden.get())), .86f, true))
                .add(action("qz_architect.placement.browser.move_selected", () -> state.ready() && !state.checked.get().isEmpty(),
                    () -> openForm(LibraryState.Operation.MOVE, true), SceneAppearance.Role.OUTLINE))
                .add(action("qz_architect.placement.browser.delete_selected", () -> state.ready() && !state.checked.get().isEmpty(),
                    () -> openForm(LibraryState.Operation.DELETE, true), SceneAppearance.Role.OUTLINE))
                .add(action("qz_architect.placement.browser.clear_selection", () -> true, state::clearSelection, SceneAppearance.Role.GHOST))
                .bind(NodeBinding.value(() -> !state.checked.get().isEmpty(), SceneNode::visible));
            SceneNode status = style.label(() -> state.busy() ? BlueprintUi.tr("qz_architect.placement.browser.io_busy")
                : state.phase.get() == LibraryState.Phase.REFRESHING ? BlueprintUi.tr("qz_architect.placement.browser.refreshing")
                : state.filtering.get() ? BlueprintUi.tr("qz_architect.placement.browser.filtering") : "", .86f, true)
                .bind(NodeBinding.value(() -> state.busy() || state.phase.get() == LibraryState.Phase.REFRESHING || state.filtering.get(), SceneNode::visible));
            SceneNode stale = style.error(() -> state.stale.get() && !state.busy()
                ? BlueprintUi.tr("qz_architect.placement.browser.stale") : "");
            SceneNode partial = style.label(notice, .86f, true)
                .bind(NodeBinding.value(() -> !notice.get().isEmpty(), SceneNode::visible));
            return BlueprintUi.column(10).add(top).add(searchBar).add(batch).add(status).add(stale).add(partial).add(resultBanner());
        }

        private List<SceneSelect.Option<String>> groupOptions() {
            List<SceneSelect.Option<String>> options = new ArrayList<>();
            options.add(new SceneSelect.Option<>("*", () -> BlueprintUi.tr("qz_architect.placement.browser.workspace")));
            options.add(new SceneSelect.Option<>("", () -> BlueprintUi.tr("qz_architect.placement.browser.root")));
            for (String name : state.snapshot.get().groups) options.add(new SceneSelect.Option<>(name, () -> name));
            return options;
        }

        private List<SceneSelect.Option<Integer>> sortOptions() {
            return Arrays.asList(
                new SceneSelect.Option<>(BlueprintEntryFilter.SORT_NAME, () -> BlueprintUi.tr("qz_architect.placement.browser.sort.name")),
                new SceneSelect.Option<>(BlueprintEntryFilter.SORT_SIZE, () -> BlueprintUi.tr("qz_architect.placement.browser.sort.size")),
                new SceneSelect.Option<>(BlueprintEntryFilter.SORT_BYTES, () -> BlueprintUi.tr("qz_architect.placement.browser.sort.bytes")),
                new SceneSelect.Option<>(BlueprintEntryFilter.SORT_TIME, () -> BlueprintUi.tr("qz_architect.placement.browser.sort.time")));
        }

        private void chooseGroup(String value) { group.set(value); pageIndex.set(0); detailActive.set(false); }

        private SceneNode sidebar() {
            SceneVirtualList<String, String> groups = SceneVirtualList.create(page, () -> state.snapshot.get().groups, value -> value,
                value -> style.action(value, style.ellipsis(value, .95f, false), () -> chooseGroup(value.get()),
                    SceneAppearance.Role.ENTRY, () -> value.get().equals(group.get())));
            SceneNode content = BlueprintUi.column(8).size(Size.fill(1), Size.fill(1))
                .add(style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.workspace"), .8f, true))
                .add(groupEntry("qz_architect.placement.browser.workspace", "*"))
                .add(groupEntry("qz_architect.placement.browser.root", ""))
                .add(style.line()).add(groups.node());
            return style.card(content).size(Size.fixed(0), Size.fill(1))
                .bind(NodeBinding.value(() -> em(12), (node, width) -> node.size(Size.fixed(width), Size.fill(1))))
                .bind(NodeBinding.value(sidebar, SceneNode::visible));
        }

        private SceneNode groupEntry(String title, String value) {
            ReadableSignal<String> name = () -> BlueprintUi.tr(title);
            return style.action(name, style.label(name, .95f, false), () -> chooseGroup(value),
                SceneAppearance.Role.ENTRY, () -> value.equals(group.get()));
        }

        private SceneDataTable<BlueprintFileLoader.Entry, Path, String> table() {
            SceneDataTable.Column<BlueprintFileLoader.Entry, String> check = new SceneDataTable.Column<>("checked", () -> Size.fixed(em(3)),
                () -> SceneCheckBox.create(page, this::pageCheckState, () -> BlueprintUi.tr("qz_architect.placement.browser.select_page"), theme,
                    state::checkPage, false),
                row -> SceneCheckBox.create(page, () -> state.checked.get().contains(LibraryState.identity(row.get().getPath()))
                    ? SceneCheckBox.State.CHECKED : SceneCheckBox.State.UNCHECKED,
                    () -> name(row.get()), theme, value -> state.check(row.get().getPath(), value), false));
            SceneDataTable.Column<BlueprintFileLoader.Entry, String> title = new SceneDataTable.Column<>("name", () -> Size.fill(3).bounds(em(10), Integer.MAX_VALUE),
                () -> style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.column.name"), .86f, true),
                row -> style.action(() -> name(row.get()), BlueprintUi.column(3)
                    .add(style.ellipsis(() -> name(row.get()), 1, false))
                    .add(style.ellipsis(() -> row.get().getLocationLabel(), .8f, true)),
                    SceneCommand.of(() -> state.snapshot.get().byPath.containsKey(LibraryState.identity(row.get().getPath())), () -> {
                        state.select(row.get().getPath()); detailActive.set(true);
                    }), SceneAppearance.Role.ENTRY, () -> LibraryState.identity(row.get().getPath()).equals(state.focused.get())));
            SceneDataTable.Column<BlueprintFileLoader.Entry, String> groupColumn = new SceneDataTable.Column<>("group", () -> Size.fill(1).bounds(em(6), em(14)),
                () -> style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.column.group"), .86f, true),
                row -> style.ellipsis(() -> row.get().getGroup() == null ? BlueprintUi.tr("qz_architect.placement.browser.root") : row.get().getGroup(), .86f, true));
            SceneDataTable.Column<BlueprintFileLoader.Entry, String> dimensions = new SceneDataTable.Column<>("size", () -> Size.fill(1).bounds(em(7), em(13)),
                () -> style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.column.size"), .86f, true),
                row -> style.ellipsis(() -> dimensions(row.get()), .86f, true));
            SceneDataTable.Column<BlueprintFileLoader.Entry, String> bytes = new SceneDataTable.Column<>("bytes", () -> Size.fill(1).bounds(em(6), em(10)),
                () -> style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.column.bytes"), .86f, true),
                row -> style.ellipsis(() -> bytes(row.get()), .86f, true));
            SceneDataTable.Column<BlueprintFileLoader.Entry, String> time = new SceneDataTable.Column<>("time", () -> Size.fill(1).bounds(em(11), em(15)),
                () -> style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.column.time"), .86f, true),
                row -> style.ellipsis(() -> timestamp(row.get()), .86f, true));
            ReadableSignal<List<SceneDataTable.Column<BlueprintFileLoader.Entry, String>>> columns = page.domain().computed(page.scope(), () -> {
                List<SceneDataTable.Column<BlueprintFileLoader.Entry, String>> visible = new ArrayList<>(Arrays.asList(check, title));
                // 只选择列声明；表头和行的真实列基准、横向滚动仍由同一正式数据表求解。
                if (tableWidth.get() >= em(38)) visible.add(groupColumn);
                if (tableWidth.get() >= em(26)) visible.add(dimensions);
                if (tableWidth.get() >= em(50)) visible.add(time);
                if (tableWidth.get() >= em(66)) visible.add(bytes);
                return Collections.unmodifiableList(visible);
            });
            return SceneDataTable.create(page, () -> state.view.get().rows, entry -> LibraryState.identity(entry.getPath()), columns,
                () -> new SceneDataTable.Options().columnGap(theme.get().gap)
                    .rows(new SceneVirtualList.Options().estimatedRowHeight(em(4)).overscan(em(8))), theme);
        }

        private SceneCheckBox.State pageCheckState() {
            Set<Path> paths = state.view.get().paths;
            int count = 0;
            for (Path path : paths) if (state.checked.get().contains(path)) count++;
            return count == 0 ? SceneCheckBox.State.UNCHECKED : count == paths.size() ? SceneCheckBox.State.CHECKED : SceneCheckBox.State.MIXED;
        }

        private SceneNode pager() {
            return SceneLayouts.wrap(8).padding(8)
                .add(action("qz_architect.placement.browser.page_prev", () -> !state.filtering.get() && state.view.get().page > 0,
                    () -> pageIndex.set(state.view.get().page - 1), SceneAppearance.Role.GHOST))
                .add(style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.page", state.view.get().page + 1, state.view.get().pages), .86f, true))
                .add(action("qz_architect.placement.browser.page_next", () -> !state.filtering.get() && state.view.get().page + 1 < state.view.get().pages,
                    () -> pageIndex.set(state.view.get().page + 1), SceneAppearance.Role.GHOST));
        }

        private SceneNode detail() {
            SceneNode back = action("qz_architect.placement.browser.back", () -> true,
                () -> detailActive.set(false), SceneAppearance.Role.GHOST)
                .bind(NodeBinding.value(() -> !split.get(), SceneNode::visible));
            SceneNode content = SceneAnimatedContent.create(page, state::selected,
                entry -> LibraryState.identity(entry.getPath()), row -> {
                    SceneNode identity = BlueprintUi.column(6)
                        .add(style.icon(SceneIconButton.Symbol.FILE))
                        .add(style.label(() -> name(row.get()), 1.25f, false));
                    SceneNode metadata = BlueprintUi.column(10)
                        .add(detailField("qz_architect.placement.browser.column.size", () -> dimensions(row.get())))
                        .add(detailField("qz_architect.placement.browser.column.bytes", () -> bytes(row.get())))
                        .add(detailField("qz_architect.placement.browser.column.time", () -> timestamp(row.get())))
                        .add(detailField("qz_architect.placement.browser.column.group", () -> row.get().getGroup() == null
                            ? BlueprintUi.tr("qz_architect.placement.browser.root") : row.get().getGroup()))
                        .add(detailField("qz_architect.ui.library.path", () -> row.get().getPath().toString()));
                    return BlueprintUi.column(12).add(identity)
                        .add(ArchitectPageLayout.section(style,
                            () -> BlueprintUi.tr("qz_architect.ui.library.file_details"), () -> "", metadata));
                }, () -> new EntranceOptions(theme.get().spatialMotion, theme.get().feedbackMotion, 12, 0))
                .size(Size.fill(1), Size.natural());
            // 操作节点保持稳定；文件切换只替换只读摘要，焦点不随入退场动画重建。
            SceneNode management = SceneLayouts.wrap(8)
                .add(action("qz_architect.placement.browser.rename", this::mayOpenSelected,
                    () -> openForm(LibraryState.Operation.RENAME, false), SceneAppearance.Role.OUTLINE))
                .add(action("qz_architect.placement.browser.move_selected", this::mayOpenSelected,
                    () -> openForm(LibraryState.Operation.MOVE, false), SceneAppearance.Role.OUTLINE))
                .add(action("qz_architect.placement.browser.duplicate_selected", this::mayOpenSelected,
                    () -> state.mutate(LibraryState.Operation.DUPLICATE, state.capture(false), null, result -> { }), SceneAppearance.Role.OUTLINE));
            SceneNode deletion = BlueprintUi.column(8)
                .add(style.error(() -> BlueprintUi.tr("qz_architect.ui.library.delete_hint")))
                .add(action("qz_architect.placement.browser.delete", this::mayOpenSelected,
                    () -> openForm(LibraryState.Operation.DELETE, false), SceneAppearance.Role.OUTLINE));
            SceneNode body = BlueprintUi.column(12).add(content)
                .add(ArchitectPageLayout.section(style,
                    () -> BlueprintUi.tr("qz_architect.ui.library.organize"),
                    () -> BlueprintUi.tr("qz_architect.ui.library.organize_hint"), management))
                .add(ArchitectPageLayout.section(style,
                    () -> BlueprintUi.tr("qz_architect.ui.library.delete"), () -> "", deletion));
            SceneNode open = action("qz_architect.placement.browser.open_editor", this::mayOpenSelected,
                this::openSelected, SceneAppearance.Role.PRIMARY);
            SceneNode header = BlueprintUi.column(8).add(back)
                .add(style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.preview.title"), .9f, true))
                .add(style.line());
            return SceneLayouts.frame(header,
                SceneScrollArea.create(page, body, SceneScrollArea.Options::new, theme).node(), open)
                .bind(NodeBinding.value(() -> theme.get().gap, SceneNode::padding));
        }

        private SceneNode detailField(String key, ReadableSignal<String> value) {
            return BlueprintUi.column(3)
                .add(style.label(() -> BlueprintUi.tr(key), .78f, true))
                .add(style.label(value, .92f, false));
        }

        private boolean mayOpenSelected() { return state.ready() && state.selected() != null; }

        private void openSelected() {
            BlueprintFileLoader.Entry entry = state.selected();
            if (state.ready() && entry != null) controller.selectBlueprint(entry);
        }


        private SceneNode resultBanner() {
            return BlueprintUi.column(4)
                .add(style.label(() -> state.outcome.get() == null ? "" : state.outcome.get().message(), .86f, true)
                    .bind(NodeBinding.value(() -> state.outcome.get() != null && !state.outcome.get().error, SceneNode::visible)))
                .add(style.error(() -> state.outcome.get() != null && state.outcome.get().error ? state.outcome.get().message() : ""))
                .add(action("qz_architect.placement.browser.result_details", () -> state.outcome.get() != null && !state.outcome.get().failures.isEmpty(),
                    () -> { presentedResult.set(state.outcome.get()); resultOpen.set(true); }, SceneAppearance.Role.GHOST)
                    .bind(NodeBinding.value(() -> state.outcome.get() != null && !state.outcome.get().failures.isEmpty(), SceneNode::visible)))
                .bind(NodeBinding.value(() -> state.outcome.get() != null, SceneNode::visible));
        }

        private SceneNode footer() {
            SceneNode actions = SceneLayouts.wrap(8)
                .add(action("qz_architect.placement.browser.open_folder", () -> true, state::openDirectory, SceneAppearance.Role.OUTLINE))
                .add(action("qz_architect.placement.browser.close", () -> true, () -> BlueprintUi.close(null), SceneAppearance.Role.GHOST));
            return actions;
        }

        private void addForms(SceneNode root) {
            ReadableSignal<Boolean> permitted = () -> state.current(request.get());
            ReadableSignal<String> context = () -> request.get() == null ? ""
                : BlueprintUi.tr("qz_architect.group.selected", request.get().paths.size());
            naming = new FormBlueprintDialog(page, style, theme, FormBlueprintDialog.Kind.NAME, renameOpen, "",
                () -> BlueprintUi.tr("qz_architect.placement.cancel"), context, () -> state.snapshot.get().groups,
                state::busy, permitted, formError, name -> mutate(LibraryState.Operation.RENAME, name, renameOpen), () -> cancel(renameOpen));
            grouping = new FormBlueprintDialog(page, style, theme, FormBlueprintDialog.Kind.GROUP, groupOpen, "",
                () -> BlueprintUi.tr("qz_architect.placement.cancel"), context, () -> state.snapshot.get().groups,
                state::busy, permitted, formError, name -> mutate(LibraryState.Operation.MOVE, name, groupOpen), () -> cancel(groupOpen));
            root.add(naming.node).add(grouping.node);
        }

        private void openForm(LibraryState.Operation operation, boolean batch) {
            LibraryState.Request captured = state.capture(batch);
            if (!state.current(captured)) return;
            request.set(captured);
            formError.set("");
            if (operation == LibraryState.Operation.RENAME) {
                String current = state.selected().getDisplayName();
                naming.reset(current == null ? "" : current);
                renameOpen.set(true);
            } else if (operation == LibraryState.Operation.MOVE) {
                grouping.reset("");
                groupOpen.set(true);
            } else deleteOpen.set(true);
        }

        private void cancel(Signal<Boolean> open) { open.set(false); request.set(null); formError.set(""); }

        private void mutate(LibraryState.Operation operation, String value, Signal<Boolean> open) {
            LibraryState.Request captured = request.get();
            state.mutate(operation, captured, value, result -> {
                // 用户取消并重开表单后，旧事务只能更新档案事实，不能关闭新上下文。
                if (request.get() != captured) return;
                if (result.complete()) cancel(open);
                else { request.set(state.failedRequest(result)); formError.set(result.message()); }
            });
        }

        private SceneNode deleteDialog() {
            ReadableSignal<String> message = () -> {
                LibraryState.Request captured = request.get();
                if (captured == null) return "";
                String text = BlueprintUi.tr("qz_architect.placement.browser.delete.selected_message", captured.paths.size());
                int hidden = 0;
                for (Path path : captured.paths) if (!state.view.get().paths.contains(path)) hidden++;
                if (hidden > 0) text += "\n" + BlueprintUi.tr("qz_architect.placement.browser.selection_page_hidden", hidden);
                if (!state.current(captured) && !state.busy()) text += "\n" + BlueprintUi.tr("qz_architect.placement.browser.snapshot_changed");
                return text;
            };
            SceneVirtualList<Path, Path> targets = SceneVirtualList.create(page,
                () -> request.get() == null ? Collections.emptyList() : request.get().paths, value -> value,
                path -> style.label(() -> {
                    BlueprintFileLoader.Entry entry = state.snapshot.get().byPath.get(path.get());
                    return entry == null ? path.get().toString() : entry.getLocationLabel();
                }, .86f, true));
            SceneNode cancel = action("qz_architect.placement.cancel", () -> true, () -> cancel(deleteOpen), SceneAppearance.Role.OUTLINE);
            ReadableSignal<SceneTheme> danger = () -> {
                SceneTheme source = theme.get();
                return source.withTextStyle(source.textStyle.withColor(style.colors.get().error));
            };
            SceneNode apply = SceneAppearance.button(page, () -> BlueprintUi.tr("qz_architect.placement.browser.delete"), danger,
                SceneCommand.of(() -> state.current(request.get()), () -> mutate(LibraryState.Operation.DELETE, null, deleteOpen)),
                SceneAppearance.Role.OUTLINE);
            SceneNode body = BlueprintUi.column(12).size(Size.fill(1), Size.fill(1))
                .add(style.label(message, .95f, true)).add(targets.node()).add(style.error(formError));
            return SceneDialog.create(page, theme, deleteOpen,
                () -> new SceneDialog.Options(BlueprintUi.tr("qz_architect.placement.browser.delete.selected_title"), em(38), em(28)),
                new SceneDialog.Content(style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.delete.selected_title"), 1.25f, false),
                    body, SceneLayouts.wrap(8).add(cancel).add(apply), cancel, () -> cancel(deleteOpen)));
        }

        private SceneNode resultDialog() {
            SceneVirtualList<LibraryState.Failure, Path> failures = SceneVirtualList.create(page,
                () -> presentedResult.get() == null ? Collections.emptyList() : presentedResult.get().failures, failure -> failure.path,
                failure -> style.label(() -> BlueprintUi.tr("qz_architect.placement.browser.result_failure", failure.get().location, failure.get().reason), .9f, false));
            SceneNode close = action("qz_architect.placement.browser.close", () -> true, () -> resultOpen.set(false), SceneAppearance.Role.OUTLINE);
            return SceneDialog.create(page, theme, resultOpen,
                () -> new SceneDialog.Options(BlueprintUi.tr("qz_architect.placement.browser.result_details"), em(42), em(30)),
                new SceneDialog.Content(style.label(() -> presentedResult.get() == null ? "" : presentedResult.get().message(), 1.2f, false),
                    failures.node(), close, close, () -> resultOpen.set(false)));
        }

        private SceneNode action(String key, ReadableSignal<Boolean> enabled, Runnable action, SceneAppearance.Role role) {
            return style.action(() -> BlueprintUi.tr(key), null, SceneCommand.of(enabled, action), role, SceneTextPolicy.WRAP);
        }

        private String listingNotice() {
            LibraryState.Snapshot listing = state.snapshot.get();
            List<String> messages = new ArrayList<>();
            if (!listing.unreadable.isEmpty()) messages.add(BlueprintUi.tr("qz_architect.placement.browser.groups_unreadable", listing.unreadable.size(), names(listing.unreadable)));
            if (!listing.skipped.isEmpty()) messages.add(BlueprintUi.tr("qz_architect.placement.browser.groups_skipped", listing.skipped.size(), names(listing.skipped)));
            if (listing.groupsFailed) messages.add(BlueprintUi.tr("qz_architect.placement.browser.groups_failed"));
            return String.join("\n", messages);
        }

        private static String names(List<String> names) { return String.join(", ", names.subList(0, Math.min(3, names.size()))) + (names.size() > 3 ? ", …" : ""); }
        private int em(float units) { return Math.max(1, Math.round(theme.get().textStyle.logicalEm * units)); }
        private static String name(BlueprintFileLoader.Entry entry) {
            String name = entry.getDisplayName();
            return name == null || name.isEmpty() ? entry.getFileName() : name;
        }
        private static String dimensions(BlueprintFileLoader.Entry entry) {
            BlueprintHeader header = entry.getHeader();
            return header == null ? BlueprintUi.tr("qz_architect.placement.browser.size_unknown")
                : header.getSizeX() + " × " + header.getSizeY() + " × " + header.getSizeZ();
        }
        private static String bytes(BlueprintFileLoader.Entry entry) { return entry.getByteLength() + " B"; }
        private static String timestamp(BlueprintFileLoader.Entry entry) {
            return TIMESTAMP.withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(entry.getLastModifiedMillis()));
        }
    }
}
