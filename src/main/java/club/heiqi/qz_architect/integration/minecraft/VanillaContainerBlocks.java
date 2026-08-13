package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/**
 * 1.7.10 原版带物品栏/物品槽的容器类 TileEntity 方块清单。
 *
 * <p>生存/冒险放置时，这些方块的蓝图 TileEntity NBT（含物品栏内容）禁止克隆进世界，
 * 否则同一份蓝图可被反复放置复制物品；见《生存创造模式适配器设计》「容器 NBT 策略」。
 * 判定用方块枚举（注册表身份），不读世界 TileEntity，可无世界依赖地单测。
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
