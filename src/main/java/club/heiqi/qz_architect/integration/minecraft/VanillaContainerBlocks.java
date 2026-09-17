package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/**
 * 1.7.10 原版带物品栏/物品槽的容器类 TileEntity 方块清单。
 *
 * <p>生存/冒险放置时，这些方块的蓝图 TileEntity NBT（含物品栏内容）禁止恢复进世界
 * （见《生存创造模式适配器设计》「容器 NBT 策略」）。<b>论据口径（2026-09-17 独立审查订正）</b>：
 * 偏松一侧的后果首先是<b>放不下来</b>——需求会带上蓝图 TE NBT，而需求匹配要求玩家持有
 * {@code BlockEntityTag} 完全一致的物品（实测：普通空箱子匹配失败 ⇒ {@code NOT_ENOUGH_ITEMS}）；
 * 此前的「否则可被反复放置复制物品」缺证据，不再作为论据。</p>
 *
 * <p>判定用方块枚举（注册表身份），不读世界 TileEntity。身份来自已注册的原版方块，纯 JUnit JVM 里
 * 注册表可访问但为空（{@code Blocks} 的方块字段全为 null；注册要经 FML {@code GameData}，测试 JVM
 * 没有 LaunchClassLoader）。<b>因此本清单的十一个身份本身仍无自动化证据</b>——门控<b>链路</b>已有
 * 调用点级用例（自注册贡献者 + 裸机方块），但"这十一个方块真的被判为容器"只能实机验证。</p>
 *
 * <p><b>查询入口不是本类</b>：门控是可扩展的（模组容器遍地都是，见
 * {@link club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters}），
 * 本类只是"原版清单"这一份内置贡献者的实现。调用方应当问扩展点，而不是直接问本类——
 * 直接问会绕过第三方注册的模组容器，把它们的内容照旧克隆进世界（物品复制路径）。</p>
 */
public final class VanillaContainerBlocks {

    private VanillaContainerBlocks() {}

    /**
     * 原版清单判定。
     *
     * <p>只应由 {@code VanillaContainerGate} 调用；其它调用点请改用
     * {@code ContainerGateAdapters.isContainer}（并集语义，含第三方贡献者）。</p>
     *
     * @param block 方块
     * @return 是否属于原版容器清单
     */
    public static boolean isVanillaContainer(Block block) {
        if (block == null) {
            // 注册表未初始化时 Blocks.* 全为 null，若不显式挡掉，null 会"等于"每个未初始化的
            // 原版容器——纯 JVM 下曾因此返回 true（生产环境注册表已初始化，不可达，但判据不该靠这个）
            return false;
        }
        return block == Blocks.chest
            || block == Blocks.trapped_chest
            || block == Blocks.furnace
            || block == Blocks.lit_furnace
            || block == Blocks.dispenser
            || block == Blocks.dropper
            || block == Blocks.hopper
            || block == Blocks.brewing_stand
            || block == Blocks.ender_chest
            || block == Blocks.flower_pot
            || block == Blocks.jukebox;
    }
}
