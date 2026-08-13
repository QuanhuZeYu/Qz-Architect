package club.heiqi.qz_architect.client.screen;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneScrollContainer;
import club.heiqi.uilib.ui.scene.host.AbstractSceneHostWidget;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.layout.MainAxisAlign;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;

/** Transparent modal browser for direct local QZBP children. */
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

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        BlueprintFileLoader.Entry renameEntry = surface.consumeRenameRequest();
        if (renameEntry != null) {
            controller.renameBlueprint(renameEntry, this);
            return;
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

    private static final class BrowserSurface extends AbstractSceneHostWidget {

        private static final int PANEL_BG = 0xF20B1116;
        private static final int PANEL_BORDER = 0xFF35505D;
        private static final int ACCENT = 0xFF72D9C8;
        private static final int TITLE = 0xFFF3F7F6;
        private static final int MUTED = 0xFF9BB0B7;

        private final SceneNode root;
        private final Signal<BlueprintFileLoader.Entry> selectedEntry = Signal.create(null);
        private final Signal<BlueprintFileLoader.Entry> renameRequested = Signal.create(null);
        private final Signal<Boolean> closeRequested = Signal.create(Boolean.FALSE);

        private BrowserSurface(List<BlueprintFileLoader.Entry> entries) {
            super(new LwjglInputSource(new LwjglStateReader()));
            Objects.requireNonNull(entries, "entries");

            root = SceneNode.column();
            root.setFillParentWidth(true);
            root.setFillParentHeight(true);
            root.setCrossAxisAlign(CrossAxisAlign.CENTER);
            root.setMainAxisAlign(MainAxisAlign.CENTER);
            root.setBackgroundColor(0x6603070A);

            SceneNode panel = SceneNode.column(12);
            panel.setPercentWidth(86);
            panel.setMaxWidth(760);
            panel.setPercentHeight(82);
            panel.setMaxHeight(620);
            panel.setPadding(20);
            panel.setBorderWidth(1);
            panel.setBorderColor(PANEL_BORDER);
            panel.setCornerRadius(6);
            panel.setBackgroundColor(PANEL_BG);
            root.appendChild(panel);

            panel.appendChild(text(I18n.format("qz_architect.placement.browser.title"), TITLE, 24, 32));
            panel.appendChild(text(
                I18n.format("qz_architect.placement.browser.subtitle", Integer.valueOf(entries.size())),
                MUTED,
                13,
                22));
            panel.appendChild(rule());

            SceneScrollContainer.attach(runtime, panel, 4, 8, 0x00000000, 0, content -> {
                if (entries.isEmpty()) {
                    SceneNode empty = text(
                        I18n.format("qz_architect.placement.browser.empty"), MUTED, 15, 46);
                    empty.setPadding(10);
                    empty.setBorderWidth(1);
                    empty.setBorderColor(0xFF263A43);
                    empty.setBackgroundColor(0x99202B31);
                    content.appendChild(empty);
                    return;
                }
                for (final BlueprintFileLoader.Entry entry : entries) {
                    mountFile(content, entry);
                }
            });

            panel.appendChild(rule());
            SceneNode footer = SceneNode.row(8);
            footer.setPreferredHeight(38);
            footer.setMainAxisAlign(MainAxisAlign.END);
            panel.appendChild(footer);
            MountHandle close = runtime.mount(footer, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(I18n.format("qz_architect.placement.cancel")),
                Signal.create(Boolean.TRUE),
                () -> closeRequested.set(Boolean.TRUE))));
            close.getRoot().setPreferredWidth(140);
            close.getRoot().setPreferredHeight(36);

            runtime.flush();
        }

        @Override
        protected SceneNode getRoot() {
            return root;
        }

        private void mountFile(SceneNode parent, final BlueprintFileLoader.Entry entry) {
            SceneNode column = SceneNode.column(4);
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(38);
            String displayName = entry.getDisplayName();
            String selectLabel = abbreviate(displayName != null ? displayName : entry.getFileName(), 40)
                + "  [" + formatBytes(entry.getByteLength()) + ']';
            MountHandle select = runtime.mount(row, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(selectLabel),
                Signal.create(Boolean.TRUE),
                () -> selectedEntry.set(entry),
                SceneButtonVariant.STANDARD)));
            select.getRoot().setPreferredHeight(38);
            select.getRoot().setFlexGrow(1);
            MountHandle rename = runtime.mount(row, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(I18n.format("qz_architect.placement.browser.rename")),
                Signal.create(Boolean.TRUE),
                () -> renameRequested.set(entry),
                SceneButtonVariant.STANDARD)));
            rename.getRoot().setPreferredWidth(96);
            rename.getRoot().setPreferredHeight(38);
            column.appendChild(row);
            if (displayName != null) {
                SceneNode fileLine = text(abbreviate(entry.getFileName(), 72), MUTED, 11, 16);
                fileLine.setPadding(4);
                column.appendChild(fileLine);
            }
            parent.appendChild(column);
        }

        private BlueprintFileLoader.Entry consumeSelection() {
            BlueprintFileLoader.Entry selected = selectedEntry.get();
            if (selected != null) {
                selectedEntry.set(null);
                runtime.flush();
            }
            return selected;
        }

        private BlueprintFileLoader.Entry consumeRenameRequest() {
            BlueprintFileLoader.Entry entry = renameRequested.get();
            if (entry != null) {
                renameRequested.set(null);
                runtime.flush();
            }
            return entry;
        }

        private boolean consumeCloseRequest() {
            if (!Boolean.TRUE.equals(closeRequested.get())) {
                return false;
            }
            closeRequested.set(Boolean.FALSE);
            runtime.flush();
            return true;
        }

        private static SceneNode text(String value, int color, int fontSize, int height) {
            SceneNode node = new SceneNode();
            node.setText(value);
            node.setTextColor(color);
            node.setFontSize(fontSize);
            node.setPreferredHeight(height);
            node.setHitTestable(false);
            return node;
        }

        private static SceneNode rule() {
            SceneNode node = new SceneNode();
            node.setPreferredHeight(1);
            node.setBackgroundColor(ACCENT);
            node.setHitTestable(false);
            return node;
        }

        private static String formatBytes(long bytes) {
            if (bytes >= 1024L * 1024L) {
                return String.format(Locale.ROOT, "%.2f MiB", bytes / (1024.0D * 1024.0D));
            }
            if (bytes >= 1024L) {
                return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0D);
            }
            return bytes + " B";
        }

        private static String abbreviate(String value, int maxCodePoints) {
            if (value.codePointCount(0, value.length()) <= maxCodePoints) {
                return value;
            }
            int end = value.offsetByCodePoints(0, maxCodePoints - 3);
            return value.substring(0, end) + "...";
        }
    }
}
