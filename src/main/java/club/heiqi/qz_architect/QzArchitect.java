package club.heiqi.qz_architect;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.SidedProxy;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLLoadCompleteEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;

@Mod(
    modid = QzArchitect.MODID,
    version = Tags.VERSION,
    name = QzArchitect.MOD_NAME,
    acceptedMinecraftVersions = "[1.7.10]",
    // Mods 列表 Config 按钮的反射入口；只存类名，工厂类本身只在客户端加载（见 QzArchitectConfigGuiFactory）
    guiFactory = "club.heiqi.qz_architect.client.config.QzArchitectConfigGuiFactory",
    dependencies = "required-after:qz_uilib@[5.0.0-beta3-miner-ui-r14,6.0.0);")
public final class QzArchitect {

    public static final String MODID = "qz_architect";
    public static final String MOD_NAME = "Qz Architect";
    public static final Logger LOG = LogManager.getLogger(MODID);

    @SidedProxy(
        clientSide = "club.heiqi.qz_architect.ClientProxy",
        serverSide = "club.heiqi.qz_architect.CommonProxy")
    public static CommonProxy proxy;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        proxy.preInit(event);
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        proxy.init(event);
    }

    @Mod.EventHandler
    public void postInit(FMLPostInitializationEvent event) {
        proxy.postInit(event);
    }

    /**
     * 加载完成（各模组的 preInit/init/postInit 与 IMC 之后、{@code GameData.freezeData()} 之前）：
     * 关闭扩展点注册窗口。见 {@link CommonProxy#loadComplete(FMLLoadCompleteEvent)}。
     */
    @Mod.EventHandler
    public void loadComplete(FMLLoadCompleteEvent event) {
        proxy.loadComplete(event);
    }

    @Mod.EventHandler
    public void serverStarting(FMLServerStartingEvent event) {
        proxy.serverStarting(event);
    }

    @Mod.EventHandler
    public void serverStopping(FMLServerStoppingEvent event) {
        proxy.serverStopping(event);
    }
}
