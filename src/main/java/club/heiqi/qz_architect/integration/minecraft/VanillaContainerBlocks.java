package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/**
 * 1.7.10 原版带物品栏/物品槽的容器类 TileEntity 方块清单。
 *
 * <p>生存/冒险放置时，这些方块的蓝图 TileEntity NBT（含物品栏内容）禁止克隆进世界，
 * 否则同一份蓝图可被反复放置复制物品；见《生存创造模式适配器设计》「容器 NBT 策略」。
 * 判定用方块枚举（注册表身份），不读世界 TileEntity；但身份来自已注册的原版方块，纯 JUnit JVM 里
 * 注册表可访问但为空（{@code Blocks} 的方块字段全为 null；注册要经 FML {@code GameData}，测试 JVM
 * 没有 LaunchClassLoader），因此本清单与
 * 生存/冒险丢弃、创造保留的 NBT 门控当前无自动化证据，改动后需实机验证。
 */
public final class VanillaContainerBlocks {

    private VanillaContainerBlocks() {}

    public static boolean isContainer(Block block) {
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
