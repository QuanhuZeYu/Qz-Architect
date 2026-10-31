package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockRotatedPillar;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 状态边界、邻面裁剪与柱状 UV 属于同一盒模型；共享方块边界在退出时恢复。 */
@SideOnly(Side.CLIENT)
final class VanillaCuboidGhostModel {

    private static final int[] OFFSET_X = { 0, 0, 0, 0, -1, 1 };
    private static final int[] OFFSET_Y = { -1, 1, 0, 0, 0, 0 };
    private static final int[] OFFSET_Z = { 0, 0, -1, 1, 0, 0 };

    private VanillaCuboidGhostModel() {}

    static boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block) {
        return append(context, output, access, block, 0, null);
    }

    /** getIcon 选择品种，轴位决定端面与树皮走向；模型选择归上层提供者。 */
    static boolean appendPillar(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        BlockRotatedPillar pillar, int metadata) {
        if (metadata < 0 || metadata > 15) return false;
        int[] rotations = new int[6];
        switch (metadata & 12) {
            case 4:
                rotations[0] = rotations[1] = rotations[2] = rotations[3] = 1;
                break;
            case 8:
                rotations[4] = rotations[5] = 1;
                break;
            default:
                // Y 轴与全树皮沿用原纹理方向。
                break;
        }
        return append(context, output, access, pillar, metadata, rotations);
    }

    private static boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block,
        int metadata, int[] rotations) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        double[] previous = { block.getBlockBoundsMinX(), block.getBlockBoundsMinY(), block.getBlockBoundsMinZ(),
            block.getBlockBoundsMaxX(), block.getBlockBoundsMaxY(), block.getBlockBoundsMaxZ() };
        try {
            block.setBlockBoundsBasedOnState(access, x, y, z);
            double minX = block.getBlockBoundsMinX(), minY = block.getBlockBoundsMinY(),
                minZ = block.getBlockBoundsMinZ();
            double maxX = block.getBlockBoundsMaxX(), maxY = block.getBlockBoundsMaxY(),
                maxZ = block.getBlockBoundsMaxZ();
            if (!VanillaGhostGeometry.validBounds(minX, minY, minZ, maxX, maxY, maxZ)) return false;
            IIcon[] icons = new IIcon[6];
            boolean[] visible = new boolean[6];
            for (int side = 0; side < 6; side++) {
                icons[side] = rotations == null ? block.getIcon(access, x, y, z, side) : block.getIcon(side, metadata);
                if (icons[side] == null) return false;
                visible[side] = access.visible(block, x + OFFSET_X[side], y + OFFSET_Y[side], z + OFFSET_Z[side], side);
            }
            float[] color = VanillaGhostGeometry.color(block.colorMultiplier(access, x, y, z));
            for (int side = 0; side < 6; side++) {
                if (!visible[side]) continue;
                appendFace(
                    context,
                    output,
                    block,
                    icons[side],
                    side,
                    rotations,
                    color,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ);
            }
            return true;
        } finally {
            block.setBlockBounds(
                (float) previous[0],
                (float) previous[1],
                (float) previous[2],
                (float) previous[3],
                (float) previous[4],
                (float) previous[5]);
        }
    }

    private static void appendFace(ModelContext context, AppearanceMesh.Builder output, Block block, IIcon icon,
        int side, int[] rotations, float[] color, double minX, double minY, double minZ, double maxX, double maxY,
        double maxZ) {
        float shade = VanillaGhostGeometry.shade(side);
        if (rotations != null) {
            // 柱状端面使用整块纹理坐标；非对称小件按自身盒边界映射 UV。
            VanillaGhostGeometry.blockFace(
                output,
                side,
                icon,
                0L,
                0L,
                0L,
                minX,
                minY,
                minZ,
                maxX,
                maxY,
                maxZ,
                rotations[side],
                side >= 4 && rotations[side] == 0,
                color[0] * shade,
                color[1] * shade,
                color[2] * shade);
            return;
        }
        boolean untinted = block == Blocks.grass && side != 1;
        VanillaGhostGeometry.boundedFace(
            output,
            side,
            icon,
            0L,
            0L,
            0L,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ,
            untinted ? shade : color[0] * shade,
            untinted ? shade : color[1] * shade,
            untinted ? shade : color[2] * shade);
        if (side >= 2 && Minecraft.isFancyGraphicsEnabled() && "grass_side".equals(icon.getIconName())) {
            VanillaGhostGeometry.boundedFace(
                output,
                side,
                BlockGrass.getIconSideOverlay(),
                0L,
                0L,
                0L,
                minX,
                minY,
                minZ,
                maxX,
                maxY,
                maxZ,
                color[0] * shade,
                color[1] * shade,
                color[2] * shade);
        }
    }
}
