package club.heiqi.qz_architect.client.config;

import club.heiqi.config.runtime.ConfigManager;
import club.heiqi.config.ui.ConfigScreen;
import club.heiqi.config.ui.ConfigUI;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.input.PlatformInputSource;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import net.minecraft.client.gui.GuiScreen;

/**
 * 客户端偏好配置页宿主（{@link McScreenBridge} + UILib {@code club.heiqi.config} 配置页）。
 *
 * <p>满足 Forge {@code IModGuiFactory} 的单参 {@code (GuiScreen)} 构造契约（Mods 列表的 Config 按钮经
 * {@code @Mod(guiFactory = ...)} 反射到本类），页面本体由 {@link ConfigUI#buildScreen} 按
 * {@link QzArchitectClientConfigSchema} 生成——与 Qz-Miner 的下游接入形态一致，不在本仓自建控件或布局。</p>
 *
 * <p>manager 取自 {@link QzArchitectClientConfig}（{@code ClientProxy.preInit} 建的长寿命权威），开屏不重复
 * bootstrap、不重复订阅；权威不可用时抛出带文件名与原因的异常，而不是给一个空页面。</p>
 *
 * <p>{@code doesGuiPauseGame} 返回 false：与 UILib 自己的配置页入口 {@code ModConfigGui} 同口径，两个开关
 * 的效果（捕获 HUD、界面内 toast）都在世界里，暂停世界反而看不到改动结果。</p>
 */
public final class QzArchitectConfigGUI extends McScreenBridge {

    /**
     * Forge guiFactory 反射入口。
     *
     * @param parentScreen 父界面（Mods 列表）
     */
    public QzArchitectConfigGUI(GuiScreen parentScreen) {
        super(parentScreen, buildSurface());
    }

    private static ConfigScreen buildSurface() {
        ConfigManager manager = QzArchitectClientConfig.manager();
        if (manager == null) {
            throw new IllegalStateException("Qz-Architect client preference authority is unavailable (config/"
                    + QzArchitectClientConfig.YAML_FILE_NAME + " failed to load and rebuild; see the client log)");
        }
        PlatformInputSource input = new LwjglInputSource(new LwjglStateReader());
        return ConfigUI.buildScreen(manager, input, QzArchitectConfigLocalization::install);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
