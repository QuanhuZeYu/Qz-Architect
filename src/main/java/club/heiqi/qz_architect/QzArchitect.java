package club.heiqi.qz_architect;

import club.heiqi.qz_architect.proxy.CommonProxy;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.SidedProxy;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;

@Mod(
    modid = QzArchitect.MOD_ID,
    name = "Qz Architect",
    version = Tags.VERSION,
    dependencies = "required-after:qz_uilib@[5.0.0-beta3-miner-ui-r23.2,6.0.0)",
    guiFactory = "club.heiqi.qz_architect.client.ui.ArchitectConfigGuiFactory")
public final class QzArchitect {

    public static final String MOD_ID = "qz_architect";
    @SidedProxy(
        clientSide = "club.heiqi.qz_architect.proxy.ClientProxy",
        serverSide = "club.heiqi.qz_architect.proxy.CommonProxy")
    public static CommonProxy proxy;

    @Mod.EventHandler
    public void initializing(FMLInitializationEvent event) {
        club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionChunks.initialize(this);
        club.heiqi.qz_architect.platform.forge.construction.ForgeRailcraftTntPersistence.initialize();
        club.heiqi.qz_architect.platform.forge.instance.MergedMaterialItem.register(this);
        proxy.initialize(event);
    }

    @Mod.EventHandler
    public void loaded(cpw.mods.fml.common.event.FMLLoadCompleteEvent event) {
        club.heiqi.qz_architect.platform.forge.content.ForgeGregTechMachines.initialize();
    }

    @Mod.EventHandler
    public void starting(FMLServerStartingEvent event) {
        proxy.starting(event);
    }

    @Mod.EventHandler
    public void stopping(FMLServerStoppingEvent event) {
        proxy.stopping();
    }
}
