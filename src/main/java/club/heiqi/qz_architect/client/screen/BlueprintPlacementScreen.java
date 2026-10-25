package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;

/** 放置宿主只接生命周期；草稿和提交仍由控制器拥有，普通关闭不丢弃草稿。 */
public final class BlueprintPlacementScreen extends MinecraftSceneScreen {
    private final ClientBlueprintPlacementController controller;
    private final PlacementEditorPage editor;

    public BlueprintPlacementScreen(ClientBlueprintPlacementController controller) {
        this(Objects.requireNonNull(controller, "controller"), new PlacementEditorPage(controller));
    }

    private BlueprintPlacementScreen(ClientBlueprintPlacementController controller, PlacementEditorPage editor) {
        super(ArchitectClientRuntime.domain(), editor);
        this.controller = controller;
        this.editor = editor;
        editor.closeWith(() -> BlueprintUi.close(null));
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        ArchitectClientRuntime.execute(editor::observe);
    }

    @Override
    public void onGuiClosed() {
        try { super.onGuiClosed(); }
        finally { controller.onPlacementScreenClosed(this); }
    }

    @Override
    public boolean doesGuiPauseGame() { return false; }

    @Override
    public void drawDefaultBackground() { }

    /** 控制器公开反馈入口保留；状态发布不进入 drawScreen。 */
    public void refresh(String statusKey) {
        ArchitectClientRuntime.execute(() -> editor.refresh(statusKey));
    }

    public void refreshLimit() { ArchitectClientRuntime.execute(editor::observe); }

    public void toast(boolean error, String message) {
        ArchitectClientRuntime.execute(() -> editor.toast(error, message));
    }
}
