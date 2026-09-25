package club.heiqi.qz_architect.client.screen;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.placement.BlueprintEntryFilter;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.Effect;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonPrimitive;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneCheckbox;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneInputType;
import club.heiqi.uilib.ui.scene.control.SceneSegmented;
import club.heiqi.uilib.ui.scene.control.SceneTextInput;
import club.heiqi.uilib.ui.scene.control.SceneToast;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.AbstractSceneHostWidget;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.LogicalBox;
import club.heiqi.uilib.ui.scene.layout.MainAxisAlign;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.SceneChromeTokens;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.scene.runtime.ScenePortalHandle;
import club.heiqi.uilib.ui.scene.theme.SceneSurfaceBinder;
import club.heiqi.uilib.ui.scene.theme.SceneTheme;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import net.minecraft.client.Minecraft;

/**
 * 本地蓝图档案浏览器。
 *
 * <h3>为什么是「keyed 行复用 + 分页」而不是全量挂载</h3>
 * <p>旧实现每次开屏把整目录一次性建成节点、且重命名后重建整个 Screen：挂载节点数与文件数成正比
 * （用户偏好验收口径第 3 条明确禁止），分页位置也无法保留。这里改用库的
 * {@code SceneRuntime.forEach}——key 取「行的内容指纹」（路径 + 显示名 + 字节数 + 修改时间，
 * 见 {@code BrowserSurface#rowKey}），内容没变的行原地复用、变了才重建，分页把「同时挂载的行数」
 * 钉在可视行数上。真虚拟化（{@code SceneVirtualGrid}）是网格语义，
 * 单列列表要走它就得接受固定 cellHeight 轨道，故本批不做。</p>
 *
 * <h3>整棵树建在 mount 构建作用域内</h3>
 * <p>{@code Computed/Effect} 的归属由 {@code Owner} 决定：宿主构造函数里没有当前 Owner，
 * 在那里建派生会退化成「调度器托管的独立 effect」——界面关闭后仍挂在全局调度器上，
 * 连带整棵 runtime 无法回收。因此全部派生与控件都在 {@code runtime.mount(root, ...)} 的
 * builder 作用域内建立，随界面卸载一并回收。</p>
 *
 * <h3>行高与每页行数的失效通道</h3>
 * <p>行高由字体度量派生、每页行数由逻辑屏高派生，两者都挂 {@code fontEpochSignal/layoutDoneSignal}
 * 失效通道，不做任何无失效来源的静态快照。</p>
 *
 * <h3>结构化列</h3>
 * <p>显示名 / 尺寸 / 大小 / 修改时间分列；尺寸 / 大小 / 时间用百分比随面板宽度伸缩，显示名是唯一
 * 弹性列，操作列宽按两个行内按钮的实测标签宽派生。完整信息（含绝对路径）走行 tooltip，不再挤进
 * 按钮标签。行主体只承担「选中」，重命名与删除是行内次级按钮。</p>
 *
 * <h3>分组不单独占列</h3>
 * <p>一层分组（{@link club.heiqi.qz_architect.client.capture.BlueprintPaths}）用「名字」列的次级行
 * 与行 tooltip 表达，不切独立列：多一列就要从弹性列里再拿走宽度，而窄窗口下最先被牺牲的正是名字。
 * 列表仍是一列平铺，分组只改变「这一行在哪」的显示。</p>
 *
 * <h3>百分比列与列间距为什么必须留一列弹性</h3>
 * <p>百分比宽是相对<b>父内宽</b>算的，而 ROW 的 gap 在百分比之外逐列累加：五列占比合计 100 再叠
 * 四个 gap，最后一列必然被顶出行背景（表头同款，只是它没有背景所以看不出来）。ROW 的 grow 求解
 * 器会先扣掉百分比列、固定列与<b>全部 gap</b>再分配余量，因此「一列 flexGrow=1 吃余量」就能让
 * 百分比列与 gap 共存：窗口变宽变窄、面板被 minWidth/maxWidth 夹住时都不会溢出。</p>
 */
public final class BlueprintBrowserScreen extends McScreenBridge {

    private final ClientBlueprintPlacementController controller;
    private final BrowserSurface surface;
    /** 下一次 {@link #drawScreen} 要弹的「分组读不出来」提示；无提示为 {@code null}。 */
    private String pendingListingNotice;

    public BlueprintBrowserScreen(
        ClientBlueprintPlacementController controller,
        BlueprintFileLoader.Listing listing) {
        this(controller, new BrowserSurface(listing.getEntries()));
        pendingListingNotice = listingNotice(listing);
    }

    private BlueprintBrowserScreen(ClientBlueprintPlacementController controller, BrowserSurface surface) {
        super(null, surface);
        this.controller = Objects.requireNonNull(controller, "controller");
        this.surface = surface;
    }

    /**
     * 标记列表已过期（上一次刷新失败）。
     *
     * <p>过期状态必须看得见，而且不能只靠一次 toast：toast 一闪而过之后，界面看上去仍是一份正常列表，
     * 玩家会据此做批量删除 / 移动。这里挂一条常驻提示（下一次成功刷新时自动消失），并在过期期间**禁用
     * 批量删除与移到分组**——用户跨页勾的选中项刻意保留（一次瞬时失败不该抹掉他的勾选），被拦下的是
     * 「在一份不确定是否还在原处的清单上做批量改动」。</p>
     */
    public void markListingFailed() {
        surface.markListingFailed();
    }

    /**
     * 清空批量选择。
     *
     * <p>供「移到分组」落地后调用：被移动的条目已不在原路径上，而移动发生在另一个界面里，档案界面拿不到
     * 那个时点。显式清掉、不依赖随后的刷新是否成功——刷新失败时列表与选中会一起陈旧，副标题还报着
     * 「已选 N」、按钮仍可点。</p>
     */
    public void clearSelection() {
        surface.clearSelection();
    }

    /**
     * 列表增量刷新：只改数据信号，重建的是行而不是屏，因此分页位置不跳。
     *
     * <p>重命名后走这条路径，不再像旧实现那样 {@code displayGuiScreen} 一个全新实例。</p>
     */
    public void updateEntries(BlueprintFileLoader.Listing listing) {
        surface.updateEntries(listing.getEntries());
        pendingListingNotice = listingNotice(listing);
    }

    /**
     * toast 里最多列几个分组名：数量已经单独报出，名字只是帮玩家定位，多到撑爆宽度反而看不清。
     */
    private static final int MAX_LISTED_GROUPS = 3;

    /**
     * @param listing 一次列举的结果
     * @return 「有内容没列出来」的提示文案；全部列出时为 {@code null}
     *
     * <p>两类跳过必须分开说，且都不许静默：读失败（打开目录流失败，或迭代途中失败——后者意味着该组
     * <b>可能</b>已有部分条目进了列表，故文案留余地）与「看起来是分组、其实是符号链接 / junction，
     * 内容在别处」。界面上只会看到「文件少了」，而玩家的第一反应是文件丢了或没保存。</p>
     */
    private static String listingNotice(BlueprintFileLoader.Listing listing) {
        List<String> unreadable = listing.getUnreadableGroups();
        List<String> skipped = listing.getSkippedGroups();
        StringBuilder notice = new StringBuilder();
        if (!unreadable.isEmpty()) {
            notice.append(ClientFeedback.describe(
                "qz_architect.placement.browser.groups_unreadable",
                Integer.valueOf(unreadable.size()),
                groupNames(unreadable)));
        }
        if (!skipped.isEmpty()) {
            if (notice.length() > 0) {
                notice.append('\n');
            }
            notice.append(ClientFeedback.describe(
                "qz_architect.placement.browser.groups_skipped",
                Integer.valueOf(skipped.size()),
                groupNames(skipped)));
        }
        return notice.length() == 0 ? null : notice.toString();
    }

    private static String groupNames(List<String> groups) {
        StringBuilder names = new StringBuilder();
        int shown = Math.min(groups.size(), MAX_LISTED_GROUPS);
        for (int index = 0; index < shown; index++) {
            if (names.length() > 0) {
                names.append(", ");
            }
            names.append(groups.get(index));
        }
        if (groups.size() > shown) {
            names.append(", …");
        }
        return names.toString();
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        // 列举结果里的提示留到界面真正在屏时才弹：构造函数里弹 toast 时界面还没被 displayGuiScreen
        // 接管，浮层挂在哪个 runtime 上并不确定。
        if (pendingListingNotice != null) {
            String notice = pendingListingNotice;
            pendingListingNotice = null;
            toast(true, notice);
        }
        BlueprintFileLoader.Entry renameEntry = surface.consumeRenameRequest();
        if (renameEntry != null) {
            controller.renameBlueprint(renameEntry, this);
            return;
        }
        // 删除是「请求 → 二次确认 → 确认」两段式：确认对话框只写信号，真正的删除在这里落地。
        // 放在消费路径而不是对话框按钮回调里，是因为回调执行时当前 Owner 是对话框的 portal 作用域，
        // 失败 toast 会随对话框一起被回收——见 BrowserSurface#confirmDelete。
        BlueprintFileLoader.Entry deleteEntry = surface.consumeDeleteRequest();
        if (deleteEntry != null) {
            surface.confirmDelete(deleteEntry);
            return;
        }
        BlueprintFileLoader.Entry confirmedDelete = surface.consumeDeleteConfirmed();
        if (confirmedDelete != null) {
            controller.deleteBlueprint(confirmedDelete);
        }
        BlueprintFileLoader.Entry duplicateEntry = surface.consumeDuplicateRequest();
        if (duplicateEntry != null) {
            controller.duplicateBlueprint(duplicateEntry);
            return;
        }
        List<BlueprintFileLoader.Entry> moveEntries = surface.consumeMoveRequest();
        if (moveEntries != null && !moveEntries.isEmpty()) {
            controller.moveBlueprintsToGroup(moveEntries, this);
            return;
        }
        // 批量删除同样是两段式；确认后立即清空选中——被删的文件不该继续留在选中集合里。
        if (surface.consumeDeleteSelectedRequest()) {
            surface.confirmDeleteSelected();
            return;
        }
        if (surface.consumeDeleteSelectedConfirmed()) {
            controller.deleteBlueprints(surface.selectedEntries());
            surface.clearSelection();
            return;
        }
        if (surface.consumeFolderRequest()) {
            controller.openBlueprintDirectory();
        }
        if (surface.consumeRefreshRequest()) {
            controller.refreshBrowser();
        }
        BlueprintFileLoader.Entry selected = surface.consumeOpenRequest();
        if (selected != null) {
            controller.selectBlueprint(selected);
        } else if (surface.consumeCloseRequest()) {
            Minecraft.getMinecraft().displayGuiScreen(null);
        }
    }

    @Override
    public void onGuiClosed() {
        controller.cancelBlueprintOpen(this);
        super.onGuiClosed();
    }

    @Override
    public void drawDefaultBackground() {}

    /** 界面内反馈：错误用 ERROR toast、其余用 SUCCESS toast，不依赖聊天栏是否被顶走。 */
    public void toast(boolean error, String message) {
        surface.toast(error, message);
    }

    private static final class BrowserSurface extends AbstractSceneHostWidget {

        /** 行高下限：字号很小时仍保证可点面积。 */
        private static final int ROW_HEIGHT_MIN = 44;
        /** 行内名字两行之间的间距。 */
        private static final int NAME_GAP = 2;
        /** 行垂直内边距（上下各半）。 */
        private static final int ROW_VERTICAL_PADDING = 8;
        private static final int ROW_GAP = 6;
        private static final int BUTTON_HEIGHT = 32;
        private static final int NAME_FONT_SIZE = 14;
        private static final int SECONDARY_FONT_SIZE = 12;
        private static final int VALUE_FONT_SIZE = 12;
        /**
         * 每页行数下限 / 上限：下限保「极窄窗口仍能翻页」，上限保「超高窗口也不无限挂载」。
         *
         * <p>已知边界：逻辑高低于约 150px 时，面板本身（标题/工具条/表头/分页/页脚）就会超出屏高，
         * 这是本批未解的面板适配问题，随「窗口从 1280 拉到 3840」一并交实机确认，不在代码里
         * 用硬编码高度假装解决。</p>
         */
        private static final int PAGE_ROW_MIN = 2;
        private static final int PAGE_ROW_MAX = 14;
        /** 列表区占逻辑屏高的百分比（其余留给标题、工具条、表头、分页、页脚）。 */
        private static final int PAGE_VIEWPORT_PERCENT = 55;
        /** 逻辑屏高尚未可用时的兜底行数。 */
        private static final int PAGE_FALLBACK_ROWS = 6;
        /** 行内列间距；表头与数据行必须同源，否则百分比基准与 gap 扣减对不上。 */
        private static final int COLUMN_GAP = 8;
        /** 行内操作按钮高度。 */
        private static final int ACTION_BUTTON_HEIGHT = 30;
        /** 行内两个操作按钮之间的间距。 */
        private static final int ACTION_BUTTON_GAP = 6;
        /**
         * 列宽占比：尺寸 / 大小 / 时间。<b>显示名与操作列不占百分比</b>——前者是弹性列，余量全归它；
         * 后者按两个按钮的实测标签宽派生，见 {@link #bindActionColumnWidth}。
         */
        private static final int COL_SIZE_PERCENT = 11;
        private static final int COL_BYTES_PERCENT = 10;
        private static final int COL_TIME_PERCENT = 15;
        /**
         * 操作列宽占行内容宽的上限（百分比）。
         *
         * <p>操作列宽按按钮实测标签宽派生，长文案语言或超大字号下会一路变宽；上限保证「百分比列 +
         * 间距 + 操作列」永远不超过行内容宽——超限时两个按钮按权重一起收窄（标签由按钮自身的
         * clipChildren 裁掉），而不是把列顶出行背景。</p>
         */
        private static final int COL_ACTION_MAX_PERCENT = 30;

        /**
         * 搜索框的输入上界。
         *
         * <p>这是码点口径的防爆上限（与命名框同理：真正的约束不在长度上），关键词只用于内存过滤，
         * 不落盘、不上线。</p>
         */
        private static final int SEARCH_MAX_LENGTH = 64;

        /**
         * 选择列宽（像素）。
         *
         * <p>取 {@code SceneCheckbox} 根节点的实占宽：方块 16px + 与空 label 之间的 {@code GAP_MD} 8px
         * = 24px。此前按「本体 16px + 余量」给 20px，比实占宽少 4px（溢出到列间距里，看着不齐）。
         * 表头与数据行共用本值，列基准才不会各算各的。</p>
         */
        private static final int SELECTION_COLUMN_WIDTH = 24;

        private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

        private final SceneNode root;
        private final Signal<List<BlueprintFileLoader.Entry>> entriesSignal;
        private final Signal<BlueprintFileLoader.Entry> selectedEntry = Signal.create(null);
        private final Signal<Boolean> openRequested = Signal.create(Boolean.FALSE);
        private final Signal<BlueprintFileLoader.Entry> renameRequested = Signal.create(null);
        private final Signal<Boolean> closeRequested = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> folderRequested = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> refreshRequested = Signal.create(Boolean.FALSE);
        private final Signal<BlueprintFileLoader.Entry> deleteRequested = Signal.create(null);
        private final Signal<BlueprintFileLoader.Entry> deleteConfirmed = Signal.create(null);
        /** 操作列宽（像素）：两个按钮实测标签宽之和，按行内容宽封顶；表头与所有行同源。 */
        private final Signal<Integer> actionColumnWidth = Signal.create(Integer.valueOf(0));
        /** 上一次刷新是否失败（true = 屏幕上这份列表可能已过期）。 */
        private final Signal<Boolean> listingFailed = Signal.create(Boolean.FALSE);
        /** 当前删除确认对话框句柄；正文要带走文件名，故每次确认新建一个，上一个在这里回收。 */
        private ScenePortalHandle deleteDialog;
        private final Signal<Integer> page = Signal.create(Integer.valueOf(0));
        /** 搜索关键词；空串 = 不过滤（只作用于内存快照，不重新列目录）。 */
        private final Signal<String> searchQuery = Signal.create("");
        /** 排序档位，与 {@link BlueprintEntryFilter} 的 {@code SORT_*} 一一对应。 */
        private final Signal<Integer> sortMode =
            Signal.create(Integer.valueOf(BlueprintEntryFilter.SORT_NAME));
        /**
         * 批量删除的选中集合（蓝图文件路径）。
         *
         * <p>存路径而不是 {@code Entry}：列表刷新后条目实例会换新，路径是稳定标识（行 keyed 复用
         * 用的也是它）。用户按下确认后立即清空——被删的文件不该继续留在选中集合里。</p>
         */
        private final Signal<List<Path>> selection = Signal.create(Collections.<Path>emptyList());
        /** 复制请求携带来源条目（与单份删除同款的「请求 → 消费」模式）。 */
        private final Signal<BlueprintFileLoader.Entry> duplicateRequested = Signal.create(null);
        /** 「移到分组」请求携带当前选中项（与删除选中同款的「请求 → 消费」模式）。 */
        private final Signal<List<BlueprintFileLoader.Entry>> moveRequested = Signal.create(null);
        private final Signal<Boolean> deleteSelectedRequested = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> deleteSelectedConfirmed = Signal.create(Boolean.FALSE);

        private BrowserSurface(List<BlueprintFileLoader.Entry> entries) {
            super(new LwjglInputSource(new LwjglStateReader()));
            Objects.requireNonNull(entries, "entries");
            entriesSignal = Signal.create(immutableCopy(entries));

            root = SceneNode.column();
            root.setFillParentWidth(true);
            root.setFillParentHeight(true);
            root.setCrossAxisAlign(CrossAxisAlign.CENTER);
            root.setMainAxisAlign(MainAxisAlign.CENTER);
            root.setBackgroundColor(BlueprintUi.SCRIM);

            // mount 的返回值已 append 到 root，不能再 appendChild（库契约规则 2）。
            runtime.mount(root, this::buildPanel);
            runtime.flush();
        }

        @Override
        protected SceneNode getRoot() {
            return root;
        }

        void toast(boolean error, String message) {
            if (error) {
                SceneToast.showError(runtime, message);
            } else {
                SceneToast.showSuccess(runtime, message);
            }
        }

        // ---------------------------------------------------------------- 构建

        private SceneNode buildPanel() {
            final int primaryTextHeight = runtime.lineHeight(NAME_FONT_SIZE) + 4;
            final int secondaryTextHeight = runtime.lineHeight(SECONDARY_FONT_SIZE) + 1;
            final int valueTextHeight = runtime.lineHeight(VALUE_FONT_SIZE) + 2;
            final int initialRowHeight = Math.max(
                ROW_HEIGHT_MIN,
                primaryTextHeight + NAME_GAP + secondaryTextHeight + ROW_VERTICAL_PADDING * 2);

            // 行高：字体度量派生；字号纪元变化即时跟随。
            final ReadableSignal<Integer> rowHeight = Computed.create(
                Integer.valueOf(initialRowHeight),
                () -> {
                    runtime.fontEpochSignal().get();
                    int primary = runtime.lineHeight(NAME_FONT_SIZE) + 4;
                    int secondary = runtime.lineHeight(SECONDARY_FONT_SIZE) + 1;
                    return Integer.valueOf(Math.max(
                        ROW_HEIGHT_MIN,
                        primary + NAME_GAP + secondary + ROW_VERTICAL_PADDING * 2));
                });
            // 每页行数：逻辑屏高派生；逻辑屏高未就绪时用兜底行数。
            final ReadableSignal<Integer> rowsPerPage = Computed.create(
                Integer.valueOf(PAGE_FALLBACK_ROWS),
                () -> {
                    runtime.layoutDoneSignal().get();
                    LogicalBox box = runtime.logicalBox().get();
                    int rowPixels = Math.max(1, rowHeight.get().intValue());
                    int budget = box != null && box.isPresent() && box.heightPx() > 0
                        ? box.heightPx() * PAGE_VIEWPORT_PERCENT / 100
                        : PAGE_FALLBACK_ROWS * rowPixels;
                    return Integer.valueOf(BlueprintUi.clamp(
                        budget / rowPixels, PAGE_ROW_MIN, PAGE_ROW_MAX));
                });
            // 搜索 / 排序只变换内存快照：文件系统列表由 entriesSignal 承载，视图派生全部走 visibleEntries。
            final ReadableSignal<List<BlueprintFileLoader.Entry>> visibleEntries = Computed.create(
                BlueprintEntryFilter.apply(entriesSignal.get(), searchQuery.get(), sortMode.get().intValue()),
                () -> BlueprintEntryFilter.apply(
                    entriesSignal.get(), searchQuery.get(), sortMode.get().intValue()));
            final ReadableSignal<Integer> entryCount = Computed.create(
                Integer.valueOf(visibleEntries.get().size()),
                () -> Integer.valueOf(visibleEntries.get().size()));
            final ReadableSignal<Integer> pageCount = Computed.create(
                Integer.valueOf(pageCountOf(visibleEntries.get().size(), rowsPerPage.get().intValue())),
                () -> Integer.valueOf(pageCountOf(
                    entryCount.get().intValue(), rowsPerPage.get().intValue())));
            final ReadableSignal<Integer> pageIndex = Computed.create(
                Integer.valueOf(0),
                () -> Integer.valueOf(BlueprintUi.clamp(
                    page.get().intValue(), 0, pageCount.get().intValue() - 1)));
            final ReadableSignal<List<BlueprintFileLoader.Entry>> pageEntries = Computed.create(
                pageSlice(visibleEntries.get(), 0, rowsPerPage.get().intValue()),
                () -> pageSlice(
                    visibleEntries.get(), pageIndex.get().intValue(), rowsPerPage.get().intValue()));

            SceneNode panel = SceneNode.column(12);
            panel.setPercentWidth(86);
            panel.setMinWidth(420);
            panel.setMaxWidth(760);
            panel.setPercentHeight(82);
            panel.setMaxHeight(620);
            panel.setPadding(20);
            BlueprintUi.bindSurface(runtime, panel, SceneTheme.Role.PANEL);

            panel.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.placement.browser.title"),
                SceneThemes.foreground(runtime),
                24,
                32));
            panel.appendChild(BlueprintUi.boundText(
                runtime,
                Computed.create(
                    subtitleText(
                        entriesSignal.get().size(),
                        entryCount.get().intValue(),
                        selection.get().size(),
                        hiddenSelectionCount()),
                    () -> subtitleText(
                        entriesSignal.get().size(),
                        entryCount.get().intValue(),
                        selection.get().size(),
                        hiddenSelectionCount())),
                SceneThemes.mutedForeground(runtime),
                13,
                22));
            // 过期提示：条件渲染，只在刷新失败后挂载（列表回到最新时自动卸载）。
            runtime.show(
                panel,
                Computed.create(Boolean.FALSE, () -> listingFailed.get()),
                this::staleBanner);
            // 分隔线用中性边框色，不用 accent（理由见 BlueprintPlacementScreen 同处注释）。
            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));

            SceneNode toolbar = SceneNode.row(8);
            toolbar.setFillParentWidth(true);
            toolbar.setPreferredHeight(BUTTON_HEIGHT + 4);
            toolbar.setCrossAxisAlign(CrossAxisAlign.CENTER);
            mountLabeledButton(toolbar, "qz_architect.placement.browser.refresh",
                BlueprintUi.ALWAYS_ENABLED,
                () -> refreshRequested.set(Boolean.TRUE), SceneButtonVariant.STANDARD);
            // 复制不破坏数据，但一次只复制一份：选中恰好 1 项时可用，避免「批量复制出一堆副本」。
            mountLabeledButton(toolbar, "qz_architect.placement.browser.duplicate_selected",
                Computed.create(
                    Boolean.FALSE,
                    () -> Boolean.valueOf(selectedEntries().size() == 1)),
                () -> {
                    List<BlueprintFileLoader.Entry> selected = selectedEntries();
                    if (selected.size() == 1) {
                        duplicateRequested.set(selected.get(0));
                    }
                }, SceneButtonVariant.STANDARD);
            // 移到分组同样作用于选中项：无选中时禁用，避免「点了没反应」的困惑。
            // 过期期间禁用批量改动：列表可能不是当前事实，批量操作要等一次成功刷新。
            mountLabeledButton(toolbar, "qz_architect.placement.browser.move_selected",
                Computed.create(
                    Boolean.FALSE,
                    () -> Boolean.valueOf(!selection.get().isEmpty() && !listingFailed.get())),
                () -> moveRequested.set(selectedEntries()), SceneButtonVariant.STANDARD);
            // 批量删除是破坏性操作：按钮常驻但无选中时禁用，避免「点了没反应」的困惑。
            mountLabeledButton(toolbar, "qz_architect.placement.browser.delete_selected",
                Computed.create(
                    Boolean.FALSE,
                    () -> Boolean.valueOf(!selection.get().isEmpty() && !listingFailed.get())),
                () -> deleteSelectedRequested.set(Boolean.TRUE), SceneButtonVariant.DANGER);
            panel.appendChild(toolbar);
            panel.appendChild(searchRow());
            panel.appendChild(sortRow());

            panel.appendChild(columnHeader(valueTextHeight, pageEntries));

            SceneNode workArea = SceneNode.row(12);
            workArea.setFillParentWidth(true);
            workArea.setFlexGrow(1);

            SceneNode listArea = SceneNode.column(ROW_GAP);
            listArea.setFlexGrow(1);
            workArea.appendChild(listArea);

            SceneNode rowsHost = SceneNode.column(ROW_GAP);
            rowsHost.setFillParentWidth(true);
            listArea.appendChild(rowsHost);
            runtime.forEach(
                rowsHost,
                pageEntries,
                BlueprintBrowserScreen.BrowserSurface::rowKey,
                entry -> fileRow(
                    entry, rowHeight, primaryTextHeight, secondaryTextHeight, valueTextHeight));

            SceneNode emptyHost = SceneNode.column();
            emptyHost.setFillParentWidth(true);
            listArea.appendChild(emptyHost);
            runtime.show(
                emptyHost,
                Computed.create(
                    Boolean.valueOf(visibleEntries.get().isEmpty()),
                    () -> Boolean.valueOf(visibleEntries.get().isEmpty())),
                this::emptyState);

            SceneNode preview = previewPane();
            preview.setPreferredWidth(220);
            workArea.appendChild(preview);
            panel.appendChild(workArea);
            panel.appendChild(pager(pageIndex, pageCount));
            // 分隔线用中性边框色，不用 accent（理由见 BlueprintPlacementScreen 同处注释）。
            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));
            panel.appendChild(footer());
            return panel;
        }

        /**
         * 副标题：无过滤时报总数；有过滤时报「匹配 N / 共 M」，让「列表变短了」有解释；
         * 有勾选时再追加「已选 K」——批量删除按钮不带计数，选中规模得有个可见出处。
         */
        private static String subtitleText(int total, int visible, int selected, int hidden) {
            String base = visible == total
                ? ClientFeedback.describe("qz_architect.placement.browser.subtitle", Integer.valueOf(total))
                : ClientFeedback.describe(
                    "qz_architect.placement.browser.subtitle_filtered",
                    Integer.valueOf(visible),
                    Integer.valueOf(total));
            if (selected <= 0) {
                return base;
            }
            String counted = base + ClientFeedback.describe(
                "qz_architect.placement.browser.selection_count", Integer.valueOf(selected));
            // 勾选后又被搜索/过滤隐藏的项**仍会被删除**，必须在计数处就说清楚，不能只报总数。
            return hidden > 0
                ? counted + ClientFeedback.describe(
                    "qz_architect.placement.browser.selection_hidden", Integer.valueOf(hidden))
                : counted;
        }

        /**
         * 搜索框。
         *
         * <p>关键词只作用于当前内存快照（不重新列目录）；输入变化时把页码拨回第 1 页——否则用户会停在
         * 一个对过滤后结果并不存在的页上（{@code pageIndex} 虽有 clamp 兜底，「回到开头」更直观）。</p>
         */
        private SceneNode searchRow() {
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(BUTTON_HEIGHT + 4);
            row.setCrossAxisAlign(CrossAxisAlign.CENTER);
            MountHandle input = runtime.mount(row, SceneTextInput.create(runtime, new SceneTextInput.Props(
                searchQuery,
                BlueprintUi.ALWAYS_ENABLED,
                Signal.create(Boolean.FALSE),
                ClientFeedback.describe("qz_architect.placement.browser.search_placeholder"),
                SEARCH_MAX_LENGTH,
                SceneInputType.TEXT,
                next -> {
                    searchQuery.set(next);
                    page.set(Integer.valueOf(0));
                })));
            input.getRoot().setFlexGrow(1);
            input.getRoot().setPreferredHeight(BUTTON_HEIGHT);
            return row;
        }

        /** 排序档位：与 {@link BlueprintEntryFilter} 的四档一一对应，切换后回到第 1 页。 */
        private SceneNode sortRow() {
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(BUTTON_HEIGHT + 2);
            row.setCrossAxisAlign(CrossAxisAlign.CENTER);
            row.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.placement.browser.sort"),
                SceneThemes.foreground(runtime),
                VALUE_FONT_SIZE,
                18));
            List<String> options = Arrays.asList(
                ClientFeedback.describe("qz_architect.placement.browser.sort.name"),
                ClientFeedback.describe("qz_architect.placement.browser.sort.size"),
                ClientFeedback.describe("qz_architect.placement.browser.sort.bytes"),
                ClientFeedback.describe("qz_architect.placement.browser.sort.time"));
            BlueprintUi.mount(runtime, row, SceneSegmented.create(runtime, new SceneSegmented.Props(
                sortMode,
                options,
                BlueprintUi.ALWAYS_ENABLED,
                index -> {
                    sortMode.set(Integer.valueOf(index));
                    page.set(Integer.valueOf(0));
                })));
            return row;
        }

        /**
         * 标签按钮（工具条 / 页脚 / 空态共用）。
         *
         * <p>挂载点若不是行内容器，无需 {@link BlueprintUi#stopRowClickBubble}；一旦按钮被放进行内
         * （祖先链上有承担语义的 CLICK 处理器），必须补上，否则点击会连带触发祖先的动作。</p>
         */
        private void mountLabeledButton(
            SceneNode parent,
            String translationKey,
            ReadableSignal<Boolean> enabled,
            Runnable action,
            SceneButtonVariant variant) {
            String label = ClientFeedback.describe(translationKey);
            MountHandle handle = BlueprintUi.mount(
                runtime,
                parent,
                SceneButton.create(runtime, new SceneButton.Props(
                    Signal.create(label), enabled, action, variant)));
            SceneNode node = handle.getRoot();
            // 同 ROW 存在 flexGrow 兄弟时必须钉外宽：按钮根自身无 preferredWidth，否则 grow 分配被放弃。
            BlueprintUi.bindPinnedWidth(runtime, node, label);
            node.setPreferredHeight(BUTTON_HEIGHT);
        }

        /**
         * 表头：与行内列宽同源（百分比列同占比、弹性列同 flexGrow、操作列同实测宽），
         * 避免「表头与数据对不齐」这类静默漂移。
         *
         * <p>外层 ROW 的水平内边距与行主体（{@code SceneButtonPrimitive} 根）同值：百分比与 gap
         * 都相对<b>父内宽</b>算，表头少了这一层内边距，基准就比数据行宽 16px，越靠右偏得越多。</p>
         */
        private SceneNode columnHeader(int textHeight, ReadableSignal<List<BlueprintFileLoader.Entry>> pageEntries) {
            SceneNode row = SceneNode.row(COLUMN_GAP);
            row.setFillParentWidth(true);
            row.setPreferredHeight(textHeight);
            row.setPadding(0, ROW_VERTICAL_PADDING, 0, ROW_VERTICAL_PADDING);
            row.setHitTestable(false);
            SceneNode content = SceneNode.row(COLUMN_GAP);
            content.setFillParentWidth(true);
            content.setHitTestable(false);
            row.appendChild(content);
            content.appendChild(headerSelectionCell(pageEntries));
            content.appendChild(headerCell("qz_architect.placement.browser.column.name", 0));
            content.appendChild(headerCell("qz_architect.placement.browser.column.size", COL_SIZE_PERCENT));
            content.appendChild(headerCell("qz_architect.placement.browser.column.bytes", COL_BYTES_PERCENT));
            content.appendChild(headerCell("qz_architect.placement.browser.column.time", COL_TIME_PERCENT));
            content.appendChild(actionSpacer());
            // 操作列宽按表头行内容宽封顶：表头先于所有行建好，行与表头绑同一个宽度信号。
            bindActionColumnWidth(content);
            return row;
        }

        /** 表头单元格：占比 0 = 弹性列（与 {@link #nameColumn} 同款）。 */
        private SceneNode headerCell(String translationKey, int percentWidth) {
            SceneNode cell = SceneNode.column();
            if (percentWidth > 0) {
                cell.setPercentWidth(percentWidth);
            } else {
                cell.setFlexGrow(1);
            }
            cell.setHitTestable(false);
            SceneNode label = BlueprintUi.text(
                runtime, ClientFeedback.describe(translationKey), SceneThemes.foreground(runtime), 12, 16);
            cell.appendChild(label);
            BlueprintUi.bindEllipsis(runtime, cell, label);
            return cell;
        }

        // ---------------------------------------------------------------- 行

        /**
         * 单行：命中单元走 {@link SceneButtonPrimitive}（无样式交互核心），表面交给主题绑定器。
         *
         * <p>不用 {@code SceneButton} 是因为行内要放结构化列，按钮会把自带 label 布局进根节点；
         * primitive 允许摘掉 label 换上自定义内容，交互/焦点/键盘激活语义完全一致。</p>
         */
        private SceneNode fileRow(
            final BlueprintFileLoader.Entry entry,
            ReadableSignal<Integer> rowHeight,
            int primaryTextHeight,
            int secondaryTextHeight,
            int valueTextHeight) {
            SceneButtonPrimitive.Result primitive = SceneButtonPrimitive.create(
                runtime,
                new SceneButtonPrimitive.Props(
                    Signal.create(""),
                    BlueprintUi.ALWAYS_ENABLED,
                    () -> selectedEntry.set(entry)));
            SceneNode row = primitive.root();
            row.removeChild(primitive.label());
            row.setPadding(ROW_VERTICAL_PADDING);
            row.setFillParentWidth(true);
            row.setPreferredHeight(rowHeight.get().intValue());
            runtime.bind(rowHeight, value -> row.setPreferredHeight(value.intValue()));

            // 行内布局容器一律退出叶命中候选：UILib 的 hover/pressed 只写「最深命中节点」、不向祖先链
            // 回写（ui.scene.input.SceneInputRouter），容器参与命中会让行根永远拿不到 hover —— 表现为
            // 行 tooltip 与行 hover 高亮只在行内边距带生效。契约见 UILib ui.scene.control package-info R6。
            SceneNode content = SceneNode.row(COLUMN_GAP);
            content.setFillParentWidth(true);
            content.setCrossAxisAlign(CrossAxisAlign.CENTER);
            content.setHitTestable(false);
            row.appendChild(content);
            SceneSurfaceBinder.bind(
                runtime,
                row,
                content,
                SceneThemes.surface(runtime, SceneTheme.Role.INPUT),
                BlueprintUi.ALWAYS_ENABLED,
                primitive.interaction());

            content.appendChild(selectionCell(entry));
            content.appendChild(nameColumn(entry, primaryTextHeight, secondaryTextHeight));
            content.appendChild(valueColumn(COL_SIZE_PERCENT, sizeText(entry), valueTextHeight));
            content.appendChild(valueColumn(
                COL_BYTES_PERCENT, BlueprintUi.formatBytes(entry.getByteLength()), valueTextHeight));
            content.appendChild(valueColumn(COL_TIME_PERCENT, timestampText(entry), valueTextHeight));
            content.appendChild(actionColumn(entry));

            SceneTooltip.attach(runtime, new SceneTooltip.Props(
                row, Signal.create(detailTooltip(entry)), null, 400, 360, 6));
            return row;
        }

        /**
         * 行首勾选框（批量删除的选择载体）。
         *
         * <p>受控双向：勾选态由 {@code selection} 派生，控件自己不翻转，切换经回调写回信号。
         * 外层 cell 退出命中候选（理由见 {@link #fileRow}），命中落在复选框根上。</p>
         */
        private SceneNode selectionCell(final BlueprintFileLoader.Entry entry) {
            SceneNode cell = SceneNode.row();
            cell.setPreferredWidth(SELECTION_COLUMN_WIDTH);
            cell.setHitTestable(false);
            ReadableSignal<Boolean> checked = Computed.create(
                Boolean.valueOf(selection.get().contains(entry.getPath())),
                () -> Boolean.valueOf(selection.get().contains(entry.getPath())));
            MountHandle checkbox = BlueprintUi.mount(
                runtime,
                cell,
                SceneCheckbox.create(runtime, new SceneCheckbox.Props(
                    checked,
                    Signal.create(""),
                    BlueprintUi.ALWAYS_ENABLED,
                    value -> setSelected(entry, value.booleanValue()))));
            // 勾选框同样必须止冒泡：否则点一下既勾上、又触发行选中 → 下一帧被消费成「进放置界面」，
            // 批量选择根本用不起来（与 7ac79be 的行内按钮同款缺陷）。
            BlueprintUi.stopRowClickBubble(runtime, checkbox.getRoot());
            return cell;
        }

        /**
         * 表头勾选框：全选 / 取消全选<b>当前页</b>。
         *
         * <p>刻意不做「全选所有页」：删除是破坏性操作，一键跨页选中几十份的误触代价远大于省下的点击。</p>
         */
        private SceneNode headerSelectionCell(ReadableSignal<List<BlueprintFileLoader.Entry>> pageEntries) {
            SceneNode cell = SceneNode.row();
            cell.setPreferredWidth(SELECTION_COLUMN_WIDTH);
            cell.setHitTestable(false);
            ReadableSignal<Boolean> allSelected = Computed.create(
                Boolean.FALSE,
                () -> Boolean.valueOf(
                    !pageEntries.get().isEmpty() && selection.get().containsAll(pathsOf(pageEntries.get()))));
            BlueprintUi.mount(runtime, cell, SceneCheckbox.create(runtime, new SceneCheckbox.Props(
                allSelected,
                Signal.create(""),
                BlueprintUi.ALWAYS_ENABLED,
                value -> setSelectionFor(pageEntries.get(), value.booleanValue()))));
            return cell;
        }

        private static List<Path> pathsOf(List<BlueprintFileLoader.Entry> entries) {
            List<Path> paths = new ArrayList<Path>(entries.size());
            for (BlueprintFileLoader.Entry entry : entries) {
                paths.add(entry.getPath());
            }
            return paths;
        }

        private SceneNode nameColumn(
            BlueprintFileLoader.Entry entry, int primaryTextHeight, int secondaryTextHeight) {
            SceneNode column = SceneNode.column(NAME_GAP);
            // 弹性列：行内容宽扣掉百分比列、间距与操作列之后的余量全归显示名（长名字优先于值列）。
            column.setFlexGrow(1);
            // 装饰列：命中穿透到行根（理由见 fileRow）。
            column.setHitTestable(false);
            String displayName = entry.getDisplayName();
            boolean hasName = displayName != null && !displayName.isEmpty();
            String primaryText = hasName ? displayName : entry.getFileName();
            SceneNode primary = BlueprintUi.text(
                runtime,
                primaryText,
                hasName ? SceneThemes.foreground(runtime) : SceneThemes.mutedForeground(runtime),
                NAME_FONT_SIZE,
                primaryTextHeight);
            column.appendChild(primary);
            // 次级行回答「这份蓝图在哪儿」：有显示名时主行是显示名，次级行给「分组/文件名」；头部不可读
            // 时主行已经是文件名，次级行只补分组名。与主行逐字相同的串不再重复显示（用户完全可以把显示名
            // 起成与文件名一样），直属且无显示名时没有次级行可写，退化成单行。
            String secondaryText = hasName ? entry.getLocationLabel() : entry.getGroup();
            if (secondaryText != null && !secondaryText.equals(primaryText)) {
                SceneNode secondary = BlueprintUi.text(
                    runtime,
                    secondaryText,
                    SceneThemes.mutedForeground(runtime),
                    SECONDARY_FONT_SIZE,
                    secondaryTextHeight);
                column.appendChild(secondary);
                BlueprintUi.bindEllipsis(runtime, column, primary, secondary);
            } else {
                BlueprintUi.bindEllipsis(runtime, column, primary);
            }
            return column;
        }

        private SceneNode valueColumn(int percentWidth, String value, int textHeight) {
            SceneNode column = SceneNode.column();
            column.setPercentWidth(percentWidth);
            // 装饰列：命中穿透到行根（理由见 fileRow）。
            column.setHitTestable(false);
            SceneNode label = BlueprintUi.text(
                runtime, value, SceneThemes.foreground(runtime), VALUE_FONT_SIZE, textHeight);
            column.appendChild(label);
            BlueprintUi.bindEllipsis(runtime, column, label);
            return column;
        }

        /**
         * 行内次级操作：重命名 / 删除并排，行主体留给「选中」。
         *
         * <p>两个按钮只按权重分操作列宽、不钉死外宽：列宽被上限压窄时两者一起收窄，标签由按钮
         * 自身的 clipChildren 裁掉，不会顶出列外、压到行背景之外。</p>
         */
        private SceneNode actionColumn(final BlueprintFileLoader.Entry entry) {
            SceneNode host = SceneNode.row(ACTION_BUTTON_GAP);
            host.setCrossAxisAlign(CrossAxisAlign.CENTER);
            host.setPreferredWidth(actionColumnWidth.get().intValue());
            runtime.bind(actionColumnWidth, value -> host.setPreferredWidth(value.intValue()));
            // 列壳退出命中候选：列内留白归行根；两个按钮是独立交互单元，保持可命中（理由见 fileRow）。
            host.setHitTestable(false);
            mountActionButton(host, "qz_architect.placement.browser.rename", 3,
                () -> renameRequested.set(entry), SceneButtonVariant.STANDARD);
            mountActionButton(host, "qz_architect.placement.browser.delete", 2,
                () -> deleteRequested.set(entry), SceneButtonVariant.DANGER);
            return host;
        }

        /**
         * 行内动作按钮。
         *
         * <p>字号钉在 {@link #VALUE_FONT_SIZE}，与 {@link #measuredActionColumnWidth} 的测量口径同源；
         * 宽度只由权重决定（按标签字数分配，重命名 3 : 删除 2）。</p>
         */
        private void mountActionButton(SceneNode parent, String translationKey, int growWeight,
                                       Runnable action, SceneButtonVariant variant) {
            MountHandle handle = BlueprintUi.mount(runtime, parent, SceneButton.create(runtime,
                SceneButton.Props.builder(Signal.create(ClientFeedback.describe(translationKey)))
                    .onClick(action)
                    .variant(variant)
                    .fontSizePx(VALUE_FONT_SIZE)
                    .build()));
            SceneNode node = handle.getRoot();
            // 按钮的 CLICK 必须止于按钮：否则点「重命名/删除」的同时会选中该行、下一帧被消费成「进放置界面」。
            BlueprintUi.stopRowClickBubble(runtime, node);
            node.setFlexGrow(growWeight);
            node.setPreferredHeight(ACTION_BUTTON_HEIGHT);
        }

        /** 表头末列占位：与行内操作列同宽（同一个宽度信号），只是没有按钮。 */
        private SceneNode actionSpacer() {
            SceneNode spacer = SceneNode.column();
            spacer.setHitTestable(false);
            spacer.setPreferredWidth(actionColumnWidth.get().intValue());
            runtime.bind(actionColumnWidth, value -> spacer.setPreferredWidth(value.intValue()));
            return spacer;
        }

        /**
         * 操作列宽度信号：两个按钮的实测标签宽 + 各自内边距 + 按钮间距，并按行内容宽封顶。
         *
         * <p>测量口径与按钮一致（{@link #VALUE_FONT_SIZE} 定值字号、{@link SceneChromeTokens#PAD_MD}
         * 内边距——{@code SceneButton} 的 padding 就取自该 token），因此列宽天然容得下两个按钮。</p>
         *
         * <p>上限的失效通道是布局纪元与字号纪元：行内容宽是布局结果而不是静态量，窗口缩放、面板被
         * minWidth/maxWidth 夹住、换语言换字号都会重算；量不出内容宽时先用实测值，下一帧跟上。</p>
         *
         * @param headerContent 表头行内容节点：其缓存宽 = 行内容宽（表头与数据行同基准）
         */
        private void bindActionColumnWidth(final SceneNode headerContent) {
            final Runnable apply = () -> {
                int measured = measuredActionColumnWidth();
                Object cached = headerContent.getCachedLayout();
                int available = cached instanceof LayoutBox ? ((LayoutBox) cached).getWidth() : 0;
                int width = available > 0
                    ? Math.min(measured, Math.max(1, available * COL_ACTION_MAX_PERCENT / 100))
                    : measured;
                actionColumnWidth.set(Integer.valueOf(width));
            };
            apply.run();
            runtime.bind(runtime.layoutDoneSignal(), epoch -> Effect.untrack(apply));
            runtime.bind(runtime.fontEpochSignal(), epoch -> Effect.untrack(apply));
        }

        /** 两个行内按钮实测所需宽度：标签宽 + 按钮内边距（两侧）+ 按钮间距。 */
        private int measuredActionColumnWidth() {
            int padding = SceneChromeTokens.PAD_MD * 2;
            return runtime.measureTextWidth(
                    ClientFeedback.describe("qz_architect.placement.browser.rename"), VALUE_FONT_SIZE) + padding
                + ACTION_BUTTON_GAP
                + runtime.measureTextWidth(
                    ClientFeedback.describe("qz_architect.placement.browser.delete"), VALUE_FONT_SIZE) + padding;
        }

        /** 尺寸列：头部不可读时给「未知」，而不是把 0 当成真实尺寸显示。 */
        private static String sizeText(BlueprintFileLoader.Entry entry) {
            BlueprintHeader header = entry.getHeader();
            if (header == null) {
                return ClientFeedback.describe("qz_architect.placement.browser.size_unknown");
            }
            return header.getSizeX() + " x " + header.getSizeY() + " x " + header.getSizeZ();
        }

        private static String timestampText(BlueprintFileLoader.Entry entry) {
            return TIMESTAMP.format(Instant.ofEpochMilli(entry.getLastModifiedMillis()));
        }

        private static String detailTooltip(BlueprintFileLoader.Entry entry) {
            StringBuilder builder = new StringBuilder();
            String displayName = entry.getDisplayName();
            if (displayName != null && !displayName.isEmpty()) {
                builder.append(displayName).append('\n');
            }
            builder.append(ClientFeedback.describe("qz_architect.placement.browser.tooltip.file"))
                .append(' ').append(entry.getLocationLabel()).append('\n');
            builder.append(ClientFeedback.describe("qz_architect.placement.browser.column.size"))
                .append(' ').append(sizeText(entry)).append('\n');
            builder.append(ClientFeedback.describe("qz_architect.placement.browser.column.bytes"))
                .append(' ').append(BlueprintUi.formatBytes(entry.getByteLength())).append('\n');
            builder.append(ClientFeedback.describe("qz_architect.placement.browser.column.time"))
                .append(' ').append(timestampText(entry)).append('\n');
            builder.append(ClientFeedback.describe("qz_architect.placement.browser.tooltip.path"))
                .append(' ').append(entry.getPath().toString());
            return builder.toString();
        }

        // ---------------------------------------------------------------- 空态 / 分页 / 页脚

        /**
         * 列表过期提示：刷新失败后常驻，下一次成功刷新时卸载。
         *
         * <p>用 GROUP 底色 + 警示文字色，与空态卡同款「这是一条状态说明，不是可操作内容」的表达。</p>
         */
        private SceneNode staleBanner() {
            SceneNode card = SceneNode.column(4);
            card.setFillParentWidth(true);
            card.setPadding(8);
            // 固定兄弟必须给出高度：panel 里有 flexGrow 的列表区，而 COLUMN 的 grow 求解器要先扣掉
            // 全部固定兄弟的高度——一个「没有 preferredHeight 的容器兄弟」会让它无法先验，直接放弃
            // grow 分配（回退 shrink-to-fit）并每次布局刷一条 WARN。文本高 20 + 上下内边距 8*2。
            card.setPreferredHeight(20 + 8 * 2);
            BlueprintUi.bindSurface(runtime, card, SceneTheme.Role.GROUP);
            card.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.placement.browser.stale"),
                SceneThemes.warningText(runtime),
                12,
                20));
            return card;
        }

        void markListingFailed() {
            // 只置过期标记：批量删除与移到分组由 listingFailed 直接禁用（见工具条 enabled 条件），
            // 选中本身保留——一次瞬时失败（网络盘抖动、文件正被外部进程占用）不该抹掉用户跨页勾的 N 项。
            listingFailed.set(Boolean.TRUE);
        }

        /**
         * 空态：不只说「没有文件」，要给操作路径与出口。
         *
         * <p>同类工具的高热问题是「玩家找不到蓝图文件到底在哪」，因此这里同时给出捕获路径说明与
         * 「打开蓝图文件夹」按钮。</p>
         */
        private SceneNode emptyState() {
            // 目录里有文件但可见为空 = 搜索无匹配：两条出路不同（一个讲「蓝图从哪来」，一个指向
            // 「清掉关键词」），因此文案与提示必须分开，不能共用「没有蓝图文件」。
            boolean noMatch = !entriesSignal.get().isEmpty();
            SceneNode card = SceneNode.column(8);
            card.setFillParentWidth(true);
            card.setPadding(14);
            BlueprintUi.bindSurface(runtime, card, SceneTheme.Role.GROUP);
            card.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe(noMatch
                    ? "qz_architect.placement.browser.no_match"
                    : "qz_architect.placement.browser.empty"),
                SceneThemes.warningText(runtime),
                14,
                22));
            card.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe(noMatch
                    ? "qz_architect.placement.browser.no_match_hint"
                    : "qz_architect.placement.browser.empty_hint"),
                SceneThemes.mutedForeground(runtime),
                12,
                20));
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(BUTTON_HEIGHT);
            mountLabeledButton(row, "qz_architect.placement.browser.open_folder",
                BlueprintUi.ALWAYS_ENABLED,
                () -> folderRequested.set(Boolean.TRUE), SceneButtonVariant.STANDARD);
            card.appendChild(row);
            return card;
        }

        private SceneNode previewPane() {
            SceneNode card = SceneNode.column(8);
            card.setPadding(12);
            card.setPreferredWidth(220);
            BlueprintUi.bindSurface(runtime, card, SceneTheme.Role.GROUP);
            card.appendChild(BlueprintUi.text(runtime, ClientFeedback.describe("qz_architect.placement.browser.preview.title"), SceneThemes.foreground(runtime), 14, 22));
            SceneNode body = SceneNode.column(4);
            body.setFillParentWidth(true);
            card.appendChild(body);
            runtime.show(body, Computed.create(Boolean.FALSE, () -> selectedEntry.get() == null), () -> BlueprintUi.text(runtime, ClientFeedback.describe("qz_architect.placement.browser.preview.empty"), SceneThemes.mutedForeground(runtime), 12, 40));
            runtime.show(body, Computed.create(Boolean.FALSE, () -> selectedEntry.get() != null), () -> {
                SceneNode details = SceneNode.column(4);
                details.setFillParentWidth(true);
                details.appendChild(BlueprintUi.boundText(runtime, Computed.create("", () -> previewName(selectedEntry.get())), SceneThemes.foreground(runtime), 14, 24));
                details.appendChild(BlueprintUi.boundText(runtime, Computed.create("", () -> previewDetails(selectedEntry.get())), SceneThemes.mutedForeground(runtime), 12, 72));
                return details;
            });
            return card;
        }

        private static String previewName(BlueprintFileLoader.Entry entry) {
            if (entry == null) return ClientFeedback.describe("qz_architect.placement.browser.preview.empty");
            String name = entry.getDisplayName();
            return name == null || name.isEmpty() ? entry.getFileName() : name;
        }

        private static String previewDetails(BlueprintFileLoader.Entry entry) {
            if (entry == null) return "";
            return ClientFeedback.describe("qz_architect.placement.browser.preview.details", sizeText(entry), BlueprintUi.formatBytes(entry.getByteLength()), timestampText(entry));
        }

        private SceneNode pager(
            ReadableSignal<Integer> pageIndex, ReadableSignal<Integer> pageCount) {
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(BUTTON_HEIGHT + 2);
            row.setCrossAxisAlign(CrossAxisAlign.CENTER);
            row.setMainAxisAlign(MainAxisAlign.CENTER);
            final ReadableSignal<Boolean> hasPrev = Computed.create(
                Boolean.FALSE,
                () -> Boolean.valueOf(pageIndex.get().intValue() > 0));
            final ReadableSignal<Boolean> hasNext = Computed.create(
                Boolean.FALSE,
                () -> Boolean.valueOf(pageIndex.get().intValue() < pageCount.get().intValue() - 1));
            mountLabeledButton(row, "qz_architect.placement.browser.page_prev", hasPrev,
                () -> page.set(Integer.valueOf(pageIndex.get().intValue() - 1)),
                SceneButtonVariant.STANDARD);
            SceneNode label = BlueprintUi.boundText(
                runtime,
                Computed.create(
                    pageText(0, 1),
                    () -> pageText(pageIndex.get().intValue(), pageCount.get().intValue())),
                SceneThemes.foreground(runtime),
                VALUE_FONT_SIZE,
                runtime.lineHeight(VALUE_FONT_SIZE) + 4);
            label.setPadding(10);
            row.appendChild(label);
            mountLabeledButton(row, "qz_architect.placement.browser.page_next", hasNext,
                () -> page.set(Integer.valueOf(pageIndex.get().intValue() + 1)),
                SceneButtonVariant.STANDARD);
            return row;
        }

        private static String pageText(int index, int total) {
            return ClientFeedback.describe(
                "qz_architect.placement.browser.page",
                Integer.valueOf(index + 1),
                Integer.valueOf(Math.max(1, total)));
        }

        /**
         * 页脚：出口类动作。工具条只放**作用于选中项**的操作，打开文件夹与关闭同属「离开这一屏」，
         * 因此放在一起。
         *
         * <p>这不只是归类问题：工具条按按钮实测标签宽钉死外宽，而面板有最小宽度——按 UILib 的度量
         * 口径（字号 16、中文一字宽 = 字号、按钮内边距 {@code PAD_MD*2}、行间距 8）算，工具条在最小
         * 面板宽度下的内宽只有 380px，「刷新 + 复制选中 + 移到分组 + 删除选中」已占 320px，再加
         * 「打开蓝图文件夹」（128px）就顶出面板了。</p>
         */
        private SceneNode footer() {
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(BUTTON_HEIGHT + 4);
            row.setMainAxisAlign(MainAxisAlign.END);
            mountLabeledButton(row, "qz_architect.placement.browser.open_selected",
                Computed.create(Boolean.FALSE, () -> Boolean.valueOf(selectedEntry.get() != null)),
                () -> openRequested.set(Boolean.TRUE), SceneButtonVariant.PRIMARY);
            mountLabeledButton(row, "qz_architect.placement.browser.open_folder",
                BlueprintUi.ALWAYS_ENABLED,
                () -> folderRequested.set(Boolean.TRUE), SceneButtonVariant.STANDARD);
            mountLabeledButton(row, "qz_architect.placement.cancel",
                BlueprintUi.ALWAYS_ENABLED,
                () -> closeRequested.set(Boolean.TRUE), SceneButtonVariant.STANDARD);
            return row;
        }

        // ---------------------------------------------------------------- 增量刷新与出参

        void updateEntries(List<BlueprintFileLoader.Entry> entries) {
            List<BlueprintFileLoader.Entry> fresh = immutableCopy(entries);
            // 拿到一份新的列举结果 = 列表重新可信：过期提示随之消失。
            listingFailed.set(Boolean.FALSE);
            entriesSignal.set(fresh);
            convergeSelection(fresh);
            runtime.flush();
        }

        /**
         * 把选中集合收敛到当前列表里仍然存在的路径。
         *
         * <p>只求交、不做别的：跨页与跨搜索的选中刻意保留（那是用户主动勾的），被移出列表的条目才丢。
         * 否则会出现「幽灵选中」——副标题报「已选 3」、屏幕上却一行都没勾、点删除还没反应。</p>
         */
        private void convergeSelection(List<BlueprintFileLoader.Entry> entries) {
            List<Path> paths = selection.get();
            if (paths.isEmpty()) {
                return;
            }
            List<Path> existing = pathsOf(entries);
            List<Path> next = new ArrayList<Path>(paths.size());
            for (Path path : paths) {
                if (existing.contains(path)) {
                    next.add(path);
                }
            }
            if (next.size() != paths.size()) {
                selection.set(Collections.unmodifiableList(next));
            }
        }

        /**
         * 删除二次确认：走 UILib 的 {@link SceneDialog}（portal/overlay 模态；ESC 与遮罩点击都按
         * 「取消」处理，取消时什么都不发生）。
         *
         * <p>正文要带走当前条目的文件名，而 {@code SceneDialog.Props} 只接受定值文案，因此每次确认都
         * 新建一个对话框；上一个句柄在这里显式回收，界面上最多留一个已关闭的句柄，随界面卸载一并清理。</p>
         *
         * <p><b>危险语义的边界</b>：主题里 {@code danger} 是<b>底色</b>角色（对 PANEL 名义底对比度
         * 约 1.43:1，不能当文字色用；文字级危险角色是 {@code errorText}），而 {@code SceneDialog} 的
         * 标题/正文前景由库内固定（正文取 mutedForeground）、本仓不改库；故危险语义落在「删除」按钮的
         * {@link SceneDialog.ButtonKind#DANGER}（= 主题 BUTTON_DANGER 角色）与写明「无法恢复」的文案上。</p>
         *
         * <p>按钮回调只写信号：真正的删除在 {@code BlueprintBrowserScreen.drawScreen} 的消费路径落地，
         * 那里不在本对话框的 portal builder 作用域内——否则删除失败的 toast 会挂在对话框的 Owner 上，
         * 随对话框一起被回收。</p>
         */
        void confirmDelete(final BlueprintFileLoader.Entry entry) {
            if (deleteDialog != null) {
                deleteDialog.dispose();
            }
            final Signal<Boolean> visible = Signal.create(Boolean.TRUE);
            deleteDialog = SceneDialog.create(runtime, new SceneDialog.Props(
                visible,
                ClientFeedback.describe("qz_architect.placement.browser.delete.confirm_title"),
                // 确认正文必须带位置：分组之后「a.qzbp」可能同时在根目录与某个分组里，破坏性确认
                // 不能有歧义（与行 tooltip、重命名 / 删除 toast 同一口径）。
                ClientFeedback.describe("qz_architect.placement.browser.delete.confirm_message", entry.getLocationLabel()),
                Arrays.asList(
                    SceneDialog.Button.of(ClientFeedback.describe("qz_architect.placement.cancel"), null),
                    new SceneDialog.Button(
                        ClientFeedback.describe("qz_architect.placement.browser.delete"),
                        SceneDialog.ButtonKind.DANGER,
                        true,
                        () -> deleteConfirmed.set(entry))),
                () -> visible.set(Boolean.FALSE)));
        }

        /**
         * 批量删除二次确认：与单份删除同一条路径，差别只在正文报出**份数**（「将永久删除选中的 N 份」）。
         *
         * <p>对话框按钮只写信号，真正的删除在 {@code drawScreen} 的消费路径落地——理由同
         * {@link #confirmDelete}（回调作用域是对话框 portal，失败 toast 会随它被回收）。</p>
         */
        void confirmDeleteSelected() {
            List<BlueprintFileLoader.Entry> selected = selectedEntries();
            if (selected.isEmpty()) {
                // 选中项已经不在列表里（外部改动、或上次删除只删掉了一部分）：清掉并如实说一句，
                // 不能表现成「点了删除没反应」。
                clearSelection();
                toast(true, ClientFeedback.describe("qz_architect.placement.delete.selection_stale"));
                return;
            }
            if (deleteDialog != null) {
                deleteDialog.dispose();
            }
            final int hidden = hiddenSelectionCount();
            String message = ClientFeedback.describe(
                "qz_architect.placement.browser.delete.selected_message",
                Integer.valueOf(selected.size()));
            if (hidden > 0) {
                message = message + "\n" + ClientFeedback.describe(
                    "qz_architect.placement.browser.delete.selected_hidden_message",
                    Integer.valueOf(hidden));
            }
            final Signal<Boolean> visible = Signal.create(Boolean.TRUE);
            deleteDialog = SceneDialog.create(runtime, new SceneDialog.Props(
                visible,
                ClientFeedback.describe("qz_architect.placement.browser.delete.selected_title"),
                message,
                Arrays.asList(
                    SceneDialog.Button.of(ClientFeedback.describe("qz_architect.placement.cancel"), null),
                    new SceneDialog.Button(
                        ClientFeedback.describe("qz_architect.placement.browser.delete"),
                        SceneDialog.ButtonKind.DANGER,
                        true,
                        () -> deleteSelectedConfirmed.set(Boolean.TRUE))),
                () -> visible.set(Boolean.FALSE)));
        }

        private BlueprintFileLoader.Entry consumeSelection() {
            return consumeEntry(selectedEntry);
        }

        private BlueprintFileLoader.Entry consumeOpenRequest() {
            if (openRequested.get() != Boolean.TRUE) {
                return null;
            }
            openRequested.set(Boolean.FALSE);
            BlueprintFileLoader.Entry value = selectedEntry.get();
            runtime.flush();
            return value;
        }

        private BlueprintFileLoader.Entry consumeRenameRequest() {
            return consumeEntry(renameRequested);
        }

        private BlueprintFileLoader.Entry consumeDeleteRequest() {
            return consumeEntry(deleteRequested);
        }

        private BlueprintFileLoader.Entry consumeDeleteConfirmed() {
            return consumeEntry(deleteConfirmed);
        }

        private BlueprintFileLoader.Entry consumeDuplicateRequest() {
            return consumeEntry(duplicateRequested);
        }

        private List<BlueprintFileLoader.Entry> consumeMoveRequest() {
            List<BlueprintFileLoader.Entry> value = moveRequested.get();
            if (value != null) {
                moveRequested.set(null);
                runtime.flush();
            }
            return value;
        }

        private boolean consumeDeleteSelectedRequest() {
            return consumeFlag(deleteSelectedRequested);
        }

        private boolean consumeDeleteSelectedConfirmed() {
            return consumeFlag(deleteSelectedConfirmed);
        }

        /** @return 与列表渲染同一口径的可见条目（搜索 + 排序）。 */
        private List<BlueprintFileLoader.Entry> visibleEntries() {
            return BlueprintEntryFilter.apply(
                entriesSignal.get(), searchQuery.get(), sortMode.get().intValue());
        }

        /**
         * @return 选中项里不在当前过滤结果内的数量。
         *
         * <p>它们仍会被删除——用户先勾选再搜索时，看不见的选中项照样进批量删除。计数与确认文案都要
         * 把这个数量报出来，否则「已选 3」而屏幕上只有 1 行被勾，破坏性操作就失去了可核对性。</p>
         */
        private int hiddenSelectionCount() {
            List<Path> paths = selection.get();
            if (paths.isEmpty()) {
                return 0;
            }
            List<Path> visible = pathsOf(visibleEntries());
            int hidden = 0;
            for (Path path : paths) {
                if (!visible.contains(path)) {
                    hidden++;
                }
            }
            return hidden;
        }

        /** @return 选中的条目（按列表顺序，只含当前仍在列表里的） */
        List<BlueprintFileLoader.Entry> selectedEntries() {
            List<Path> paths = selection.get();
            if (paths.isEmpty()) {
                return Collections.emptyList();
            }
            List<BlueprintFileLoader.Entry> result = new ArrayList<BlueprintFileLoader.Entry>();
            for (BlueprintFileLoader.Entry entry : entriesSignal.get()) {
                if (paths.contains(entry.getPath())) {
                    result.add(entry);
                }
            }
            return Collections.unmodifiableList(result);
        }

        /**
         * 行 key：路径 + 行上真正会被显示的内容（显示名 / 字节数 / 修改时间）。
         *
         * <p>{@code runtime.forEach} 同 key 直接复用已挂载的行、<b>不再调用</b>构建函数，所以 key 就是
         * 「这一行的内容指纹」：只取路径的话，刷新后同名文件的字节数 / 修改时间变了、或重命名改了显示名，
         * 已挂载的行会一直停在旧值上——看起来像「刷新没用」「改名没生效」。</p>
         */
        private static String rowKey(BlueprintFileLoader.Entry entry) {
            return entry.getPath() + "\u0000" + entry.getDisplayName() + "\u0000"
                + entry.getByteLength() + "\u0000" + entry.getLastModifiedMillis();
        }

        /** 删除落地后清空选中：被删的文件不该继续留在选中集合里。 */
        void clearSelection() {
            selection.set(Collections.<Path>emptyList());
        }

        private void setSelected(BlueprintFileLoader.Entry entry, boolean selected) {
            List<Path> next = new ArrayList<Path>(selection.get());
            if (selected) {
                if (!next.contains(entry.getPath())) {
                    next.add(entry.getPath());
                }
            } else {
                next.remove(entry.getPath());
            }
            selection.set(Collections.unmodifiableList(next));
        }

        private void setSelectionFor(List<BlueprintFileLoader.Entry> entries, boolean selected) {
            List<Path> next = new ArrayList<Path>(selection.get());
            for (BlueprintFileLoader.Entry entry : entries) {
                Path path = entry.getPath();
                if (selected) {
                    if (!next.contains(path)) {
                        next.add(path);
                    }
                } else {
                    next.remove(path);
                }
            }
            selection.set(Collections.unmodifiableList(next));
        }

        /** 出参：读一次并复位信号，避免同一请求在下一帧被重复消费。 */
        private BlueprintFileLoader.Entry consumeEntry(Signal<BlueprintFileLoader.Entry> source) {
            BlueprintFileLoader.Entry value = source.get();
            if (value != null) {
                source.set(null);
                runtime.flush();
            }
            return value;
        }

        private boolean consumeFolderRequest() {
            return consumeFlag(folderRequested);
        }

        private boolean consumeRefreshRequest() {
            return consumeFlag(refreshRequested);
        }

        private boolean consumeCloseRequest() {
            return consumeFlag(closeRequested);
        }

        private boolean consumeFlag(Signal<Boolean> flag) {
            if (flag.get() != Boolean.TRUE) {
                return false;
            }
            flag.set(Boolean.FALSE);
            runtime.flush();
            return true;
        }

        // ---------------------------------------------------------------- 静态工具

        private static int pageCountOf(int count, int rowsPerPage) {
            if (count <= 0 || rowsPerPage <= 0) {
                return 1;
            }
            return (count + rowsPerPage - 1) / rowsPerPage;
        }

        private static List<BlueprintFileLoader.Entry> pageSlice(
            List<BlueprintFileLoader.Entry> all, int pageIndex, int rowsPerPage) {
            if (all.isEmpty() || rowsPerPage <= 0) {
                return Collections.emptyList();
            }
            int start = Math.max(0, pageIndex) * rowsPerPage;
            if (start >= all.size()) {
                return Collections.emptyList();
            }
            int end = Math.min(all.size(), start + rowsPerPage);
            return Collections.unmodifiableList(
                new ArrayList<BlueprintFileLoader.Entry>(all.subList(start, end)));
        }

        private static List<BlueprintFileLoader.Entry> immutableCopy(
            List<BlueprintFileLoader.Entry> entries) {
            return Collections.unmodifiableList(new ArrayList<BlueprintFileLoader.Entry>(entries));
        }
    }
}
