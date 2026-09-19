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
 * 建筑师工具物品：装完模组之后可发现的入口。
 *
 * <h3>为什么需要一个物品</h3>
 * <p>原先只有三个默认未绑定的热键——玩家装完模组找不到任何入口，后续所有界面改进都到不了面前。
 * 物品是「可发现入口」与「当前正在做什么的可视载体」的既有解，也让「手持工具才能提交」这类闸门
 * 有天然承载物。</p>
 *
 * <h3>闸门为何尚未落地</h3>
 * <p>「提交时必须手持本物品」是产品范围开关，必须可关（否则玩家一旦把工具放进箱子就再也提交不了），
 * 因此要等配置界面层（Q8）提供开关承载后再引入；本批只接入口，不引入硬闸门。</p>
 *
 * <h3>贴图</h3>
 * <p>用同源缩放的 32x32 版本：1.7.10 物品槽位是 16x16 逻辑像素，256x256 母版直接上屏会被缩到
 * 1/16 采样，细节容易糊。母版 {@code architect_tool_bead_256.png} 仍留在资源目录作为素材真源，
 * 换成母版只需改一个常量。</p>
 */
public final class ArchitectItems {

    /** 物品贴图（相对 {@code assets/qz_architect/textures/items/}）。 */
    private static final String TOOL_TEXTURE = "qz_architect:architect_tool_32";

    /** 建筑类物品的独立标签页，避免混进原版杂项里找不到。 */
    private static final CreativeTabs TAB = new CreativeTabs("qz_architect") {

        @Override
        public Item getTabIconItem() {
            return architectTool;
        }
    };

    /** 唯一的建筑师工具实例。 */
    public static final Item architectTool = new ArchitectTool();

    private ArchitectItems() {
    }

    /** 注册物品与合成表；只能在 {@code FMLPreInitializationEvent} 期间调用一次。 */
    public static void register() {
        GameRegistry.registerItem(architectTool, "architect_tool");
        registerRecipe();
        QzArchitect.LOG.info("Registered the architect tool item");
    }

    /**
     * 合成表：图纸（纸）+ 定位（指南针）+ 手柄（木棍）。
     *
     * <p>没有配方时生存玩家拿不到档案入口——捕获键本身不受影响，但「打开蓝图档案/放置面板」会
     * 变成创造模式专属能力。配方同时承担「这个东西是干什么的」的语义提示。</p>
     *
     * <pre>
     * 纸 纸 纸
     * .  指南针 .
     * .  木棍   .
     * </pre>
     */
    private static void registerRecipe() {
        GameRegistry.addRecipe(
            new ItemStack(architectTool),
            "PPP",
            " C ",
            " S ",
            'P', Items.paper,
            'C', Items.compass,
            'S', Items.stick);
    }

    /**
     * 工具本体。
     *
     * <p>右键只在客户端触发开屏，服务端不做任何事——界面与档案都在客户端，服务端不参与。</p>
     */
    private static final class ArchitectTool extends Item {

        private ArchitectTool() {
            setMaxStackSize(1);
            setTextureName(TOOL_TEXTURE);
            setUnlocalizedName("qz_architect.architect_tool");
            setCreativeTab(TAB);
        }

        @Override
        public ItemStack onItemRightClick(ItemStack stack, World world, EntityPlayer player) {
            if (world.isRemote) {
                QzArchitect.proxy.onArchitectToolUsed();
            }
            return stack;
        }

        /**
         * 瞄准方块时右键：<b>在方块交互之前</b>接住这次右键（153 方案 A）。
         *
         * <p>钩子必须选 {@code onItemUseFirst} 而不是 {@code onItemUse}。1.7.10 的派发顺序是
         * {@code onItemUseFirst} → {@code block.onBlockActivated} → 发送 C08 → 若方块已处理则 return →
         * {@code tryPlaceItemIntoWorld}（即 {@code onItemUse}）：用 {@code onItemUse} 会晚一步，
         * 挡不住方块交互，而且<strong>对着箱子 / 门 / 按钮 / 拉杆这类会认领右键的方块时它一次都不会被调用</strong>
         * （客户端在「方块已处理」处提前返回），角点根本设不上——第 74 路 F74-I1 用反编译原文实测这条顺序
         * （证据：工作站 temp/rev74/证据-153-原版右键派发顺序.txt）。</p>
         *
         * <p>返回 true 表示这次右键由本工具消费：方块交互与 {@code onItemRightClick} 都不再发生，
         * 命中方块的路径只从 {@link club.heiqi.qz_architect.ClientProxy#onArchitectToolUsedOnBlock()} 进。</p>
         */
        @Override
        public boolean onItemUseFirst(ItemStack stack, EntityPlayer player, World world, int x, int y, int z,
                                      int side, float hitX, float hitY, float hitZ) {
            if (world.isRemote) {
                QzArchitect.proxy.onArchitectToolUsedOnBlock();
            }
            return true;
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        @Override
        public void addInformation(ItemStack stack, EntityPlayer player, List lines, boolean advanced) {
            lines.add(StatCollector.translateToLocal("item.qz_architect.architect_tool.tooltip"));
        }
    }
}
