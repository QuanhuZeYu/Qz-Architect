package club.heiqi.qz_architect.client.config;

import net.minecraft.client.gui.GuiScreen;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;

/** Forge Mods 配置入口；表单与布局由正式 SettingsTemplate/SettingsFields 生成。 */
public final class QzArchitectConfigGUI extends MinecraftSceneScreen {
    public QzArchitectConfigGUI(GuiScreen parent) {
        super(ArchitectClientRuntime.domain(), new ArchitectSettingsPage(parent));
    }
    @Override public boolean doesGuiPauseGame() { return false; }
}
