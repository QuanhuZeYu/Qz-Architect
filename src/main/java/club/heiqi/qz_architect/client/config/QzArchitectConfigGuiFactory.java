package club.heiqi.qz_architect.client.config;

import java.util.Collections;
import java.util.Set;

import cpw.mods.fml.client.IModGuiFactory;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/**
 * Qz-Architect 客户端偏好页的 Forge GUI 工厂（Mods 列表 Config 按钮的反射入口）。
 *
 * <p>与 Qz-Miner 的下游接入形态一致：{@code @Mod(guiFactory = ...)} 只存类名字符串，工厂类本身只被客户端
 * Mods 列表加载，专用服务端的类加载路径不触碰它（{@code CommonProxy} 也不引用本包任何类型）。</p>
 */
public class QzArchitectConfigGuiFactory implements IModGuiFactory {

    @Override
    public void initialize(Minecraft minecraftInstance) {}

    @Override
    public Class<? extends GuiScreen> mainConfigGuiClass() {
        return QzArchitectConfigGUI.class;
    }

    @Override
    public Set<RuntimeOptionCategoryElement> runtimeGuiCategories() {
        return Collections.emptySet();
    }

    @Override
    public RuntimeOptionGuiHandler getHandlerFor(RuntimeOptionCategoryElement element) {
        return null;
    }
}
