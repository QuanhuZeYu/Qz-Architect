package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.Set;
import cpw.mods.fml.client.IModGuiFactory;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/** Forge 只负责进入正式 UILib 页面，主菜单与游戏内共用配置事实源。 */
public final class ArchitectConfigGuiFactory implements IModGuiFactory {
    @Override public void initialize(Minecraft minecraftInstance) {}
    @Override public Class<? extends GuiScreen> mainConfigGuiClass(){return DiagnosticsPage.Screen.class;}
    @Override public Set<RuntimeOptionCategoryElement> runtimeGuiCategories(){return Collections.emptySet();}
    @Override public RuntimeOptionGuiHandler getHandlerFor(RuntimeOptionCategoryElement element){return null;}
}
