package club.heiqi.qz_architect.platform.forge;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import cpw.mods.fml.common.registry.GameRegistry;

/** 四种正式工具各自有固定职责。 */
public final class ArchitectTools {
    public enum Kind { PLACEMENT, LIBRARY, SELECTION, ADMIN }
    public static final ToolItem PLACEMENT=new ToolItem(Kind.PLACEMENT,"placement_tool");
    public static final ToolItem LIBRARY=new ToolItem(Kind.LIBRARY,"library_tool");
    public static final ToolItem SELECTION=new ToolItem(Kind.SELECTION,"selection_tool");
    public static final ToolItem ADMIN=new ToolItem(Kind.ADMIN,"admin_tool");
    private static final CreativeTabs TAB=new CreativeTabs("qz_architect") {
        @Override public Item getTabIconItem(){return PLACEMENT;}
    };
    private static boolean registered;
    private ArchitectTools() {}
    public static void register(){
        if(registered)return;registered=true;
        register(PLACEMENT,"placement_tool");register(LIBRARY,"library_tool");
        register(SELECTION,"selection_tool");register(ADMIN,"admin_tool");
    }
    private static void register(ToolItem item,String name){item.setCreativeTab(TAB);GameRegistry.registerItem(item,name);}
}
