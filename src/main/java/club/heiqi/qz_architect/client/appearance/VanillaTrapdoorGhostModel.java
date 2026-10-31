package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.util.IIcon;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 原版活板门按已保存的 metadata 生成稳定几何，替换方块的渲染与实体归宿主管理。 */
@SideOnly(Side.CLIENT)
final class VanillaTrapdoorGhostModel {

    private static final double THICKNESS = 3.0D / 16.0D;

    private VanillaTrapdoorGhostModel() {}

    static boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block) {
        int x = Math.toIntExact(context.getLocalX()), y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ()), metadata = access.getBlockMetadata(x, y, z);
        if (metadata < 0 || metadata > 15) return false;
        IIcon[] icons = new IIcon[6];
        for (int side = 0; side < icons.length; side++) {
            icons[side] = block.getIcon(side, metadata);
            if (icons[side] == null) return false;
        }
        double minX = 0, minY = 0, minZ = 0, maxX = 1, maxY = 1, maxZ = 1;
        if ((metadata & 4) == 0) {
            if ((metadata & 8) == 0) maxY = THICKNESS;
            else minY = 1 - THICKNESS;
        } else {
            switch (metadata & 3) {
                case 0:
                    minZ = 1 - THICKNESS;
                    break;
                case 1:
                    maxZ = THICKNESS;
                    break;
                case 2:
                    minX = 1 - THICKNESS;
                    break;
                default:
                    maxX = THICKNESS;
                    break;
            }
        }
        // MalisisDoors 等可替换原版身份，其边界依赖现场实体；这里仅解释已保存的原版状态。
        for (int side = 0; side < icons.length; side++) {
            VanillaGhostGeometry.face(context, output, icons[side], side, minX, minY, minZ, maxX, maxY, maxZ);
        }
        return true;
    }
}
