package club.heiqi.qz_architect.client.screen;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonPrimitive;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneToast;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.AbstractSceneHostWidget;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.layout.LogicalBox;
import club.heiqi.uilib.ui.scene.layout.MainAxisAlign;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.scene.theme.SceneSurfaceBinder;
import club.heiqi.uilib.ui.scene.theme.SceneTheme;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;

/**
 * 本地蓝图档案浏览器。
 *
 * <h3>为什么是「keyed 行复用 + 分页」而不是全量挂载</h3>
 * <p>旧实现每次开屏把整目录一次性建成节点、且重命名后重建整个 Screen：挂载节点数与文件数成正比
 * （用户偏好验收口径第 3 条明确禁止），分页位置也无法保留。这里改用库的
 * {@code SceneRuntime.forEach}——按 {@code Entry.path} 做 key，只订阅列表信号，增删改名才动节点；
 * 分页把「同时挂载的行数」钉在可视行数上。真虚拟化（{@code SceneVirtualGrid}）是网格语义，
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
 * <p>显示名 / 尺寸 / 大小 / 修改时间分列，列宽用百分比而非像素，随面板宽度伸缩；完整信息
 * （含绝对路径）走行 tooltip，不再挤进按钮标签。行主体只承担「选中」，重命名退为行内次级按钮。</p>
 */
public final class BlueprintBrowserScreen extends McScreenBridge {

    private final ClientBlueprintPlacementController controller;
    private final BrowserSurface surface;

    public BlueprintBrowserScreen(
        ClientBlueprintPlacementController controller,
        List<BlueprintFileLoader.Entry> entries) {
        this(controller, new BrowserSurface(entries));
    }

    private BlueprintBrowserScreen(ClientBlueprintPlacementController controller, BrowserSurface surface) {
        super(null, surface);
        this.controller = Objects.requireNonNull(controller, "controller");
        this.surface = surface;
    }

    /**
     * 列表增量刷新：只改数据信号，重建的是行而不是屏，因此分页位置不跳。
     *
     * <p>重命名后走这条路径，不再像旧实现那样 {@code displayGuiScreen} 一个全新实例。</p>
     */
    public void updateEntries(List<BlueprintFileLoader.Entry> entries) {
        surface.updateEntries(entries);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        BlueprintFileLoader.Entry renameEntry = surface.consumeRenameRequest();
        if (renameEntry != null) {
            controller.renameBlueprint(renameEntry, this);
            return;
        }
        if (surface.consumeFolderRequest()) {
            controller.openBlueprintDirectory();
        }
        if (surface.consumeRefreshRequest()) {
            controller.refreshBrowser();
        }
        BlueprintFileLoader.Entry selected = surface.consumeSelection();
        if (selected != null) {
            controller.selectBlueprint(selected);
        } else if (surface.consumeCloseRequest()) {
            Minecraft.getMinecraft().displayGuiScreen(null);
        }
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
        private static final int SECONDARY_FONT_SIZE = 11;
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
        /** 列宽占比：显示名 / 尺寸 / 大小 / 时间 / 操作，合计 100。 */
        private static final int COL_NAME_PERCENT = 34;
        private static final int COL_SIZE_PERCENT = 16;
        private static final int COL_BYTES_PERCENT = 13;
        private static final int COL_TIME_PERCENT = 17;
        private static final int COL_ACTION_PERCENT = 20;

        private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

        private final SceneNode root;
        private final Signal<List<BlueprintFileLoader.Entry>> entriesSignal;
        private final Signal<BlueprintFileLoader.Entry> selectedEntry = Signal.create(null);
        private final Signal<BlueprintFileLoader.Entry> renameRequested = Signal.create(null);
        private final Signal<Boolean> closeRequested = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> folderRequested = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> refreshRequested = Signal.create(Boolean.FALSE);
        private final Signal<Integer> page = Signal.create(Integer.valueOf(0));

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
            final ReadableSignal<Integer> entryCount = Computed.create(
                Integer.valueOf(entriesSignal.get().size()),
                () -> Integer.valueOf(entriesSignal.get().size()));
            final ReadableSignal<Integer> pageCount = Computed.create(
                Integer.valueOf(pageCountOf(entriesSignal.get().size(), rowsPerPage.get().intValue())),
                () -> Integer.valueOf(pageCountOf(
                    entryCount.get().intValue(), rowsPerPage.get().intValue())));
            final ReadableSignal<Integer> pageIndex = Computed.create(
                Integer.valueOf(0),
                () -> Integer.valueOf(BlueprintUi.clamp(
                    page.get().intValue(), 0, pageCount.get().intValue() - 1)));
            final ReadableSignal<List<BlueprintFileLoader.Entry>> pageEntries = Computed.create(
                pageSlice(entriesSignal.get(), 0, rowsPerPage.get().intValue()),
                () -> pageSlice(
                    entriesSignal.get(), pageIndex.get().intValue(), rowsPerPage.get().intValue()));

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
                I18n.format("qz_architect.placement.browser.title"),
                SceneThemes.foreground(runtime),
                24,
                32));
            panel.appendChild(BlueprintUi.boundText(
                runtime,
                Computed.create(
                    subtitleText(entryCount.get().intValue()),
                    () -> subtitleText(entryCount.get().intValue())),
                SceneThemes.mutedForeground(runtime),
                13,
                22));
            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.accent(runtime)));

            SceneNode toolbar = SceneNode.row(8);
            toolbar.setFillParentWidth(true);
            toolbar.setPreferredHeight(BUTTON_HEIGHT + 4);
            toolbar.setCrossAxisAlign(CrossAxisAlign.CENTER);
            mountLabeledButton(toolbar, "qz_architect.placement.browser.refresh",
                BlueprintUi.ALWAYS_ENABLED,
                () -> refreshRequested.set(Boolean.TRUE), SceneButtonVariant.STANDARD);
            SceneNode spacer = new SceneNode();
            spacer.setFlexGrow(1);
            spacer.setHitTestable(false);
            toolbar.appendChild(spacer);
            mountLabeledButton(toolbar, "qz_architect.placement.browser.open_folder",
                BlueprintUi.ALWAYS_ENABLED,
                () -> folderRequested.set(Boolean.TRUE), SceneButtonVariant.STANDARD);
            panel.appendChild(toolbar);

            panel.appendChild(columnHeader(valueTextHeight));

            SceneNode listArea = SceneNode.column(ROW_GAP);
            listArea.setFillParentWidth(true);
            listArea.setFlexGrow(1);
            panel.appendChild(listArea);

            SceneNode rowsHost = SceneNode.column(ROW_GAP);
            rowsHost.setFillParentWidth(true);
            listArea.appendChild(rowsHost);
            runtime.forEach(
                rowsHost,
                pageEntries,
                entry -> entry.getPath(),
                entry -> fileRow(
                    entry, rowHeight, primaryTextHeight, secondaryTextHeight, valueTextHeight));

            SceneNode emptyHost = SceneNode.column();
            emptyHost.setFillParentWidth(true);
            listArea.appendChild(emptyHost);
            runtime.show(
                emptyHost,
                Computed.create(
                    Boolean.valueOf(entriesSignal.get().isEmpty()),
                    () -> Boolean.valueOf(entriesSignal.get().isEmpty())),
                this::emptyState);

            panel.appendChild(pager(pageIndex, pageCount));
            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.accent(runtime)));
            panel.appendChild(footer());
            return panel;
        }

        private static String subtitleText(int count) {
            return I18n.format("qz_architect.placement.browser.subtitle", Integer.valueOf(count));
        }

        private void mountLabeledButton(
            SceneNode parent,
            String translationKey,
            ReadableSignal<Boolean> enabled,
            Runnable action,
            SceneButtonVariant variant) {
            String label = I18n.format(translationKey);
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

        /** 表头：与行内列宽同源占比，避免「表头与数据对不齐」这类静默漂移。 */
        private SceneNode columnHeader(int textHeight) {
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(textHeight);
            row.setHitTestable(false);
            row.appendChild(headerCell("qz_architect.placement.browser.column.name", COL_NAME_PERCENT));
            row.appendChild(headerCell("qz_architect.placement.browser.column.size", COL_SIZE_PERCENT));
            row.appendChild(headerCell("qz_architect.placement.browser.column.bytes", COL_BYTES_PERCENT));
            row.appendChild(headerCell("qz_architect.placement.browser.column.time", COL_TIME_PERCENT));
            SceneNode actionSpacer = SceneNode.column();
            actionSpacer.setPercentWidth(COL_ACTION_PERCENT);
            actionSpacer.setHitTestable(false);
            row.appendChild(actionSpacer);
            return row;
        }

        private SceneNode headerCell(String translationKey, int percentWidth) {
            SceneNode cell = SceneNode.column();
            cell.setPercentWidth(percentWidth);
            cell.setHitTestable(false);
            SceneNode label = BlueprintUi.text(
                runtime, I18n.format(translationKey), SceneThemes.mutedForeground(runtime), 11, 16);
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

            SceneNode content = SceneNode.row(8);
            content.setFillParentWidth(true);
            content.setCrossAxisAlign(CrossAxisAlign.CENTER);
            row.appendChild(content);
            SceneSurfaceBinder.bind(
                runtime,
                row,
                content,
                SceneThemes.surface(runtime, SceneTheme.Role.INPUT),
                BlueprintUi.ALWAYS_ENABLED,
                primitive.interaction());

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

        private SceneNode nameColumn(
            BlueprintFileLoader.Entry entry, int primaryTextHeight, int secondaryTextHeight) {
            SceneNode column = SceneNode.column(NAME_GAP);
            column.setPercentWidth(COL_NAME_PERCENT);
            String displayName = entry.getDisplayName();
            boolean hasName = displayName != null && !displayName.isEmpty();
            SceneNode primary = BlueprintUi.text(
                runtime,
                hasName ? displayName : entry.getFileName(),
                hasName ? SceneThemes.foreground(runtime) : SceneThemes.mutedForeground(runtime),
                NAME_FONT_SIZE,
                primaryTextHeight);
            column.appendChild(primary);
            if (hasName) {
                SceneNode secondary = BlueprintUi.text(
                    runtime,
                    entry.getFileName(),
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
            SceneNode label = BlueprintUi.text(
                runtime, value, SceneThemes.mutedForeground(runtime), VALUE_FONT_SIZE, textHeight);
            column.appendChild(label);
            BlueprintUi.bindEllipsis(runtime, column, label);
            return column;
        }

        /** 行内次级操作：只承担重命名，行主体留给「选中」。 */
        private SceneNode actionColumn(final BlueprintFileLoader.Entry entry) {
            SceneNode host = SceneNode.column();
            host.setPercentWidth(COL_ACTION_PERCENT);
            host.setMainAxisAlign(MainAxisAlign.CENTER);
            MountHandle handle = BlueprintUi.mount(
                runtime,
                host,
                SceneButton.create(runtime, new SceneButton.Props(
                    Signal.create(I18n.format("qz_architect.placement.browser.rename")),
                    BlueprintUi.ALWAYS_ENABLED,
                    () -> renameRequested.set(entry))));
            handle.getRoot().setFillParentWidth(true);
            handle.getRoot().setPreferredHeight(30);
            return host;
        }

        /** 尺寸列：头部不可读时给「未知」，而不是把 0 当成真实尺寸显示。 */
        private static String sizeText(BlueprintFileLoader.Entry entry) {
            BlueprintHeader header = entry.getHeader();
            if (header == null) {
                return I18n.format("qz_architect.placement.browser.size_unknown");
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
            builder.append(I18n.format("qz_architect.placement.browser.tooltip.file"))
                .append(' ').append(entry.getFileName()).append('\n');
            builder.append(I18n.format("qz_architect.placement.browser.column.size"))
                .append(' ').append(sizeText(entry)).append('\n');
            builder.append(I18n.format("qz_architect.placement.browser.column.bytes"))
                .append(' ').append(BlueprintUi.formatBytes(entry.getByteLength())).append('\n');
            builder.append(I18n.format("qz_architect.placement.browser.column.time"))
                .append(' ').append(timestampText(entry)).append('\n');
            builder.append(I18n.format("qz_architect.placement.browser.tooltip.path"))
                .append(' ').append(entry.getPath().toString());
            return builder.toString();
        }

        // ---------------------------------------------------------------- 空态 / 分页 / 页脚

        /**
         * 空态：不只说「没有文件」，要给操作路径与出口。
         *
         * <p>同类工具的高热问题是「玩家找不到蓝图文件到底在哪」，因此这里同时给出捕获路径说明与
         * 「打开蓝图文件夹」按钮。</p>
         */
        private SceneNode emptyState() {
            SceneNode card = SceneNode.column(8);
            card.setFillParentWidth(true);
            card.setPadding(14);
            BlueprintUi.bindSurface(runtime, card, SceneTheme.Role.GROUP);
            card.appendChild(BlueprintUi.text(
                runtime,
                I18n.format("qz_architect.placement.browser.empty"),
                SceneThemes.warningText(runtime),
                14,
                22));
            card.appendChild(BlueprintUi.text(
                runtime,
                I18n.format("qz_architect.placement.browser.empty_hint"),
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
                SceneThemes.mutedForeground(runtime),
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
            return I18n.format(
                "qz_architect.placement.browser.page",
                Integer.valueOf(index + 1),
                Integer.valueOf(Math.max(1, total)));
        }

        private SceneNode footer() {
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(BUTTON_HEIGHT + 4);
            row.setMainAxisAlign(MainAxisAlign.END);
            mountLabeledButton(row, "qz_architect.placement.cancel",
                BlueprintUi.ALWAYS_ENABLED,
                () -> closeRequested.set(Boolean.TRUE), SceneButtonVariant.STANDARD);
            return row;
        }

        // ---------------------------------------------------------------- 增量刷新与出参

        void updateEntries(List<BlueprintFileLoader.Entry> entries) {
            entriesSignal.set(immutableCopy(entries));
            runtime.flush();
        }

        private BlueprintFileLoader.Entry consumeSelection() {
            BlueprintFileLoader.Entry value = selectedEntry.get();
            if (value != null) {
                selectedEntry.set(null);
                runtime.flush();
            }
            return value;
        }

        private BlueprintFileLoader.Entry consumeRenameRequest() {
            BlueprintFileLoader.Entry value = renameRequested.get();
            if (value != null) {
                renameRequested.set(null);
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
