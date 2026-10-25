package club.heiqi.qz_architect.item;

import java.util.List;

import club.heiqi.qz_architect.QzArchitect;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;
import net.minecraft.world.World;

/**
 * 建筑师工具组：一类入口一个物品。
 *
 * <h3>为什么拆成三个</h3>
 * <p>原先一个物品 + 潜行修饰承担捕获、档案、投影三种语义，玩家得靠记忆分辨「这一下右键是谁」。
 * 现在捕获杖、蓝图管理台、投影杖各自只有一个含义，手上的物品就是当前在做什么。</p>
 *
 * <h3>右键派发顺序</h3>
 * <p>命中方块走 {@code onItemUseFirst}（早于 {@code block.onBlockActivated}）：用 {@code onItemUse}
 * 会晚一步，对着箱子 / 门 / 按钮这类会认领右键的方块时它一次都不会被调用。</p>
 *
 * <h3>贴图</h3>
 * <p>三个物品使用同尺寸 32x32 贴图，按入口身份区分颜色；正式美术资源另行替换。</p>
 */
public final class ArchitectItems {

    /** 建筑类物品的独立标签页，避免混进原版杂项里找不到。 */
    private static final CreativeTabs TAB = new CreativeTabs("qz_architect") {

        @Override
        public Item getTabIconItem() {
            return captureWand;
        }
    };

    /** 捕获入口：世界内选区与后台捕获队列。 */
    public static final Item captureWand = new ArchitectTool("capture_wand", ArchitectToolKind.CAPTURE);
    /** 管理入口：蓝图档案、任务、放置。 */
    public static final Item blueprintConsole = new ArchitectTool("blueprint_console", ArchitectToolKind.MANAGE);
    /** 投影入口：直接与世界里已经放下的投影交互。 */
    public static final Item projectionWand = new ArchitectTool("projection_wand", ArchitectToolKind.PROJECTION);

    private ArchitectItems() {
    }

    /** 注册物品与合成表；只能在 {@code FMLPreInitializationEvent} 期间调用一次。 */
    public static void register() {
        GameRegistry.registerItem(captureWand, "capture_wand");
        GameRegistry.registerItem(blueprintConsole, "blueprint_console");
        GameRegistry.registerItem(projectionWand, "projection_wand");
        registerRecipes();
        QzArchitect.LOG.info("Registered architect tools");
    }

    /** 物品到入口身份的映射；不是建筑师工具时返回 {@code null}。留给需要按手持物判定入口的外部调用。 */
    public static ArchitectToolKind kindOf(ItemStack stack) {
        if (stack == null || !(stack.getItem() instanceof ArchitectTool)) {
            return null;
        }
        return ((ArchitectTool) stack.getItem()).kind;
    }

    /**
     * 三张配方各自承担「这个东西是干什么的」的语义提示。
     *
     * <p>没有配方时生存玩家拿不到入口，会变成创造模式专属能力。</p>
     */
    private static void registerRecipes() {
        GameRegistry.addRecipe(
            new ItemStack(captureWand),
            " P ",
            " S ",
            " R ",
            'P', Items.paper,
            'S', Items.stick,
            'R', Items.redstone);
        GameRegistry.addRecipe(
            new ItemStack(blueprintConsole),
            "PPP",
            " C ",
            " S ",
            'P', Items.paper,
            'C', Items.compass,
            'S', Items.stick);
        GameRegistry.addRecipe(
            new ItemStack(projectionWand),
            " P ",
            " S ",
            " G ",
            'P', Items.paper,
            'S', Items.stick,
            'G', Items.glowstone_dust);
    }

    /**
     * 工具本体：只做载体，右键语义按身份交给客户端代理。
     *
     * <p>服务端不做任何事——界面、选区与投影都是客户端能力。</p>
     */
    private static final class ArchitectTool extends Item {

        private final String id;
        private final ArchitectToolKind kind;

        private ArchitectTool(String id, ArchitectToolKind kind) {
            this.id = id;
            this.kind = kind;
            setMaxStackSize(1);
            setTextureName("qz_architect:" + id);
            setUnlocalizedName("qz_architect." + id);
            setCreativeTab(TAB);
        }

        @Override
        public ItemStack onItemRightClick(ItemStack stack, World world, EntityPlayer player) {
            if (world.isRemote) {
                QzArchitect.proxy.onArchitectToolUsed(kind);
            }
            return stack;
        }

        /**
         * 瞄准方块时右键：<b>在方块交互之前</b>接住这次右键。
         *
         * <p>返回 true 表示这次右键由本工具消费：方块交互与 {@code onItemRightClick} 都不再发生。
         * 投影杖只在真正指向一份投影时返回 true——对着箱子 / 门 / 拉杆右键要放行，
         * 否则工具会把原版交互整片吞掉。</p>
         */
        @Override
        public boolean onItemUseFirst(ItemStack stack, EntityPlayer player, World world, int x, int y, int z,
                                      int side, float hitX, float hitY, float hitZ) {
            if (world.isRemote) {
                return QzArchitect.proxy.onArchitectToolUsedOnBlock(kind);
            }
            return kind != ArchitectToolKind.PROJECTION;
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Override
        public void addInformation(ItemStack stack, EntityPlayer player, List lines, boolean advanced) {
            lines.add(StatCollector.translateToLocal("item.qz_architect." + id + ".tooltip"));
        }
    }
}
