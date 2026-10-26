package club.heiqi.qz_architect.platform.forge;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import cpw.mods.fml.common.registry.GameRegistry;

/** 单人工具只有捕获和浏览两个固定入口。 */
public final class ArchitectTools {
    public enum Kind { CAPTURE, LIBRARY }
    public static final ToolItem CAPTURE=new ToolItem(Kind.CAPTURE,"selection_tool");
    public static final ToolItem LIBRARY=new ToolItem(Kind.LIBRARY,"library_tool");
    private static final CreativeTabs TAB=new CreativeTabs("qz_architect") {
        @Override public Item getTabIconItem(){return CAPTURE;}
    };
    private static boolean registered;
    private ArchitectTools() {}
    public static void register(){
        if(registered)return;registered=true;
        register(CAPTURE,"selection_tool");register(LIBRARY,"library_tool");
    }
    private static void register(ToolItem item,String name){item.setCreativeTab(TAB);GameRegistry.registerItem(item,name);}
}
