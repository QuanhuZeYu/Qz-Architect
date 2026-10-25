package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.capture.CaptureDraft;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 捕获草稿的生命周期宿主；普通关闭只释放页面，不发起捕获或丢弃草稿。 */
@SideOnly(Side.CLIENT)
public final class CaptureDraftScreen extends MinecraftSceneScreen {
    private final CaptureDraftPage editor;

    public CaptureDraftScreen(ClientBlueprintCaptureController controller, CaptureDraft draft) {
        this(new CaptureDraftPage(Objects.requireNonNull(controller, "controller"),
            Objects.requireNonNull(draft, "draft")));
    }

    private CaptureDraftScreen(CaptureDraftPage editor) {
        super(ArchitectClientRuntime.domain(), editor);
        this.editor = editor;
        editor.closeWith(() -> {
            if (mc != null && mc.currentScreen == this) BlueprintUi.close(null);
        });
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        ArchitectClientRuntime.execute(editor::observe);
    }

    @Override
    public boolean doesGuiPauseGame() { return false; }

    @Override
    public void drawDefaultBackground() { }
}
