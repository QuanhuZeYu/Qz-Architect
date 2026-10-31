package club.heiqi.qz_architect.platform.forge;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;

import cpw.mods.fml.common.registry.GameRegistry;

/** 单人工具的捕获、浏览与实例交互入口。 */
public final class ArchitectTools {

    public enum Kind {
        CAPTURE,
        LIBRARY,
        INTERACT
    }

    public static final ToolItem CAPTURE = new ToolItem(Kind.CAPTURE, "selection_tool");
    public static final ToolItem LIBRARY = new ToolItem(Kind.LIBRARY, "library_tool");
    public static final ToolItem INTERACT = new ToolItem(Kind.INTERACT, "interaction_tool");
    private static final CreativeTabs TAB = new CreativeTabs("qz_architect") {

        @Override
        public Item getTabIconItem() {
            return CAPTURE;
        }
    };
    private static boolean registered;

    private ArchitectTools() {}

    public static void register() {
        if (registered) return;
        registered = true;
        register(CAPTURE, "selection_tool");
        register(LIBRARY, "library_tool");
        register(INTERACT, "interaction_tool");
    }

    private static void register(ToolItem item, String name) {
        item.setCreativeTab(TAB);
        GameRegistry.registerItem(item, name);
    }
}
