package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockPane;
import net.minecraft.block.BlockStainedGlassPane;
import net.minecraft.block.BlockWall;
import net.minecraft.util.IIcon;
import net.minecraftforge.common.util.ForgeDirection;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 按蓝图邻接生成原版连接方块的自有四边形。 */
@SideOnly(Side.CLIENT)
final class VanillaConnectedGhostModels {

    private static final float ALPHA = 1.0F;

    private VanillaConnectedGhostModels() {}

    enum Model {

        FENCE,
        PANE,
        WALL,
        STAINED_PANE;

        boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block) {
            switch (this) {
                case FENCE:
                    return appendFence(context, output, access, (BlockFence) block);
                case PANE:
                    return appendPane(context, output, access, (BlockPane) block);
                case WALL:
                    return appendWall(context, output, access, (BlockWall) block);
                case STAINED_PANE:
                    return appendStainedGlassPane(context, output, access, (BlockPane) block);
                default:
                    throw new IllegalStateException("Unknown connected ghost model");
            }
        }
    }

    static Model select(Block block) {
        switch (block.getRenderType()) {
            case 11:
                return block instanceof BlockFence ? Model.FENCE : null;
            case 18:
                return block instanceof BlockPane ? Model.PANE : null;
            case 32:
                return block instanceof BlockWall ? Model.WALL : null;
            case 41:
                return block instanceof BlockPane ? Model.STAINED_PANE : null;
            default:
                return null;
        }
    }

    static boolean appendFence(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        BlockFence fence) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        Bounds old = new Bounds(fence);
        try {
            if (!cuboid(output, access, fence, x, y, z, .375D, 0D, .375D, .625D, 1D, .625D, false)) return false;
            boolean west = fence.canConnectFenceTo(access, x - 1, y, z);
            boolean east = fence.canConnectFenceTo(access, x + 1, y, z);
            boolean north = fence.canConnectFenceTo(access, x, y, z - 1);
            boolean south = fence.canConnectFenceTo(access, x, y, z + 1);
            boolean alongX = west || east;
            boolean alongZ = north || south;
            if (!alongX && !alongZ) alongX = true;
            double minX = west ? 0D : .4375D;
            double maxX = east ? 1D : .5625D;
            double minZ = north ? 0D : .4375D;
            double maxZ = south ? 1D : .5625D;
            if (alongX) {
                if (!cuboid(output, access, fence, x, y, z, minX, .75D, .4375D, maxX, .9375D, .5625D, true))
                    return false;
                if (!cuboid(output, access, fence, x, y, z, minX, .375D, .4375D, maxX, .5625D, .5625D, true))
                    return false;
            }
            if (alongZ) {
                if (!cuboid(output, access, fence, x, y, z, .4375D, .75D, minZ, .5625D, .9375D, maxZ, true))
                    return false;
                if (!cuboid(output, access, fence, x, y, z, .4375D, .375D, minZ, .5625D, .5625D, maxZ, true))
                    return false;
            }
            return true;
        } finally {
            old.restore(fence);
        }
    }

    static boolean appendPane(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, BlockPane pane) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        IIcon face = pane.getIcon(0, access.getBlockMetadata(x, y, z));
        IIcon edge = pane.func_150097_e();
        if (face == null || edge == null) return false;
        float[] color = color(pane, access, x, y, z);
        boolean north = pane.canPaneConnectTo(access, x, y, z - 1, ForgeDirection.NORTH);
        boolean south = pane.canPaneConnectTo(access, x, y, z + 1, ForgeDirection.SOUTH);
        boolean west = pane.canPaneConnectTo(access, x - 1, y, z, ForgeDirection.WEST);
        boolean east = pane.canPaneConnectTo(access, x + 1, y, z, ForgeDirection.EAST);
        boolean isolated = !north && !south && !west && !east;
        boolean top = access.visible(pane, x, y + 1, z, 1);
        boolean bottom = access.visible(pane, x, y - 1, z, 0);
        double bx = 0;
        double by = 0;
        double bz = 0;

        if (west || east || isolated) {
            if (west && !east) {
                verticalX(output, face, bx, by, bz + .5D, 0D, .5D, 0D, 8D, color);
            } else if (!west && east) {
                verticalX(output, face, bx, by, bz + .5D, .5D, 1D, 8D, 16D, color);
            } else {
                verticalX(output, face, bx, by, bz + .5D, 0D, 1D, 0D, 16D, color);
            }
            if (!north && !south && west != east) {
                verticalEdgeZ(output, edge, bx + .5D, by, bz, color);
            }
            appendPaneCapsX(output, edge, access, x, y, z, bx, by, bz, west, east, isolated, top, bottom, color);
        }
        if (north || south || isolated) {
            if (north && !south) {
                verticalZ(output, face, bx + .5D, by, bz, 0D, .5D, 0D, 8D, color);
            } else if (!north && south) {
                verticalZ(output, face, bx + .5D, by, bz, .5D, 1D, 8D, 16D, color);
            } else {
                verticalZ(output, face, bx + .5D, by, bz, 0D, 1D, 0D, 16D, color);
            }
            if (!west && !east && north != south) {
                verticalEdgeX(output, edge, bx, by, bz + .5D, color);
            }
            appendPaneCapsZ(output, edge, access, x, y, z, bx, by, bz, north, south, isolated, top, bottom, color);
        }
        return true;
    }

    static boolean appendStainedGlassPane(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        BlockPane pane) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        int metadata = access.getBlockMetadata(x, y, z);
        IIcon face = pane.getIcon(0, metadata);
        IIcon edge = pane instanceof BlockStainedGlassPane ? ((BlockStainedGlassPane) pane).func_150104_b(metadata)
            : pane.func_150097_e();
        if (face == null || edge == null) return false;
        float[] color = color(pane, access, x, y, z);
        boolean north = pane.canPaneConnectTo(access, x, y, z - 1, ForgeDirection.NORTH);
        boolean south = pane.canPaneConnectTo(access, x, y, z + 1, ForgeDirection.SOUTH);
        boolean west = pane.canPaneConnectTo(access, x - 1, y, z, ForgeDirection.WEST);
        boolean east = pane.canPaneConnectTo(access, x + 1, y, z, ForgeDirection.EAST);
        boolean isolated = !north && !south && !west && !east;
        boolean renderNorth = north || isolated;
        boolean renderSouth = south || isolated;
        boolean renderWest = west || isolated;
        boolean renderEast = east || isolated;

        double[] xs = { 0D, .4375D, .5625D, 1D };
        double[] zs = { 0D, .4375D, .5625D, 1D };
        boolean[][] occupied = new boolean[3][3];
        occupied[1][1] = true;
        occupied[0][1] = renderWest;
        occupied[2][1] = renderEast;
        occupied[1][0] = renderNorth;
        occupied[1][2] = renderSouth;
        double bx = 0;
        double by = 0;
        double bz = 0;
        for (int ix = 0; ix < 3; ix++) {
            for (int iz = 0; iz < 3; iz++) {
                if (!occupied[ix][iz]) continue;
                double x0 = xs[ix];
                double x1 = xs[ix + 1];
                double z0 = zs[iz];
                double z1 = zs[iz + 1];
                if (iz == 0 || !occupied[ix][iz - 1]) {
                    stainedVerticalX(output, face, bx, by, bz + z0, x0, x1, true, color);
                }
                if (iz == 2 || !occupied[ix][iz + 1]) {
                    stainedVerticalX(output, face, bx, by, bz + z1, x0, x1, false, color);
                }
                if (ix == 0 || !occupied[ix - 1][iz]) {
                    stainedVerticalZ(output, face, bx + x0, by, bz, z0, z1, false, color);
                }
                if (ix == 2 || !occupied[ix + 1][iz]) {
                    stainedVerticalZ(output, face, bx + x1, by, bz, z0, z1, true, color);
                }
            }
        }
        stainedCaps(output, edge, bx, by, bz, renderWest, renderEast, renderNorth, renderSouth, color);
        return true;
    }

    static boolean appendWall(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, BlockWall wall) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        Bounds old = new Bounds(wall);
        try {
            boolean west = wall.canConnectWallTo(access, x - 1, y, z);
            boolean east = wall.canConnectWallTo(access, x + 1, y, z);
            boolean north = wall.canConnectWallTo(access, x, y, z - 1);
            boolean south = wall.canConnectWallTo(access, x, y, z + 1);
            boolean straightZ = north && south && !west && !east;
            boolean straightX = !north && !south && west && east;
            if ((straightZ || straightX) && access.isAirBlock(x, y + 1, z)) {
                return straightZ ? cuboid(output, access, wall, x, y, z, .3125D, 0D, 0D, .6875D, .8125D, 1D, false)
                    : cuboid(output, access, wall, x, y, z, 0D, 0D, .3125D, 1D, .8125D, .6875D, false);
            }
            if (!cuboid(output, access, wall, x, y, z, .25D, 0D, .25D, .75D, 1D, .75D, false)) return false;
            if (west && !cuboid(output, access, wall, x, y, z, 0D, 0D, .3125D, .25D, .8125D, .6875D, false))
                return false;
            if (east && !cuboid(output, access, wall, x, y, z, .75D, 0D, .3125D, 1D, .8125D, .6875D, false))
                return false;
            if (north && !cuboid(output, access, wall, x, y, z, .3125D, 0D, 0D, .6875D, .8125D, .25D, false))
                return false;
            return !south || cuboid(output, access, wall, x, y, z, .3125D, 0D, .75D, .6875D, .8125D, 1D, false);
        } finally {
            old.restore(wall);
        }
    }

    private static void appendPaneCapsX(AppearanceMesh.Builder out, IIcon icon, BlockAccess access, int x, int y, int z,
        double bx, double by, double bz, boolean west, boolean east, boolean isolated, boolean top, boolean bottom,
        float[] color) {
        if (isolated || west && east) {
            if (top) paneCapX(out, icon, bx, bx + 1D, by + 1.01D, bz, 16D, 0D, color);
            else {
                if (isDiagonalAir(access, x - 1, y + 1, z))
                    paneCapX(out, icon, bx, bx + .5D, by + 1.01D, bz, 8D, 16D, color);
                if (isDiagonalAir(access, x + 1, y + 1, z))
                    paneCapX(out, icon, bx + .5D, bx + 1D, by + 1.01D, bz, 0D, 8D, color);
            }
            if (bottom) paneCapX(out, icon, bx, bx + 1D, by - .01D, bz, 16D, 0D, color);
            else {
                if (isDiagonalAir(access, x - 1, y - 1, z))
                    paneCapX(out, icon, bx, bx + .5D, by - .01D, bz, 8D, 16D, color);
                if (isDiagonalAir(access, x + 1, y - 1, z))
                    paneCapX(out, icon, bx + .5D, bx + 1D, by - .01D, bz, 0D, 8D, color);
            }
        } else {
            double x0 = west ? bx : bx + .5D;
            double x1 = west ? bx + .5D : bx + 1D;
            int dx = west ? -1 : 1;
            double v0 = west ? 8D : 0D;
            double v1 = west ? 16D : 8D;
            if (top || isDiagonalAir(access, x + dx, y + 1, z))
                paneCapX(out, icon, x0, x1, by + 1.01D, bz, v0, v1, color);
            if (bottom || isDiagonalAir(access, x + dx, y - 1, z))
                paneCapX(out, icon, x0, x1, by - .01D, bz, v0, v1, color);
        }
    }

    private static void appendPaneCapsZ(AppearanceMesh.Builder out, IIcon icon, BlockAccess access, int x, int y, int z,
        double bx, double by, double bz, boolean north, boolean south, boolean isolated, boolean top, boolean bottom,
        float[] color) {
        if (isolated || north && south) {
            if (top) paneCapZFull(out, icon, bx, by + 1.005D, bz, bz + 1D, color);
            else {
                if (isDiagonalAir(access, x, y + 1, z - 1))
                    paneCapZ(out, icon, bx, by + 1.005D, bz, bz + .5D, true, color);
                if (isDiagonalAir(access, x, y + 1, z + 1))
                    paneCapZ(out, icon, bx, by + 1.005D, bz + .5D, bz + 1D, false, color);
            }
            if (bottom) paneCapZFull(out, icon, bx, by - .005D, bz, bz + 1D, color);
            else {
                if (isDiagonalAir(access, x, y - 1, z - 1))
                    paneCapZ(out, icon, bx, by - .005D, bz, bz + .5D, true, color);
                if (isDiagonalAir(access, x, y - 1, z + 1))
                    paneCapZ(out, icon, bx, by - .005D, bz + .5D, bz + 1D, false, color);
            }
        } else {
            double z0 = north ? bz : bz + .5D;
            double z1 = north ? bz + .5D : bz + 1D;
            int dz = north ? -1 : 1;
            if (top || isDiagonalAir(access, x, y + 1, z + dz))
                paneCapZ(out, icon, bx, by + 1.005D, z0, z1, north, color);
            if (bottom || isDiagonalAir(access, x, y - 1, z + dz))
                paneCapZ(out, icon, bx, by - .005D, z0, z1, north, color);
        }
    }

    private static boolean isDiagonalAir(BlockAccess access, int x, int y, int z) {
        return y > 0 && y < access.getHeight() && access.isAirBlock(x, y, z);
    }

    private static boolean cuboid(AppearanceMesh.Builder out, BlockAccess access, Block block, int x, int y, int z,
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ, boolean mirrorSides) {
        block.setBlockBounds((float) minX, (float) minY, (float) minZ, (float) maxX, (float) maxY, (float) maxZ);
        IIcon[] icons = new IIcon[6];
        for (int side = 0; side < 6; side++) {
            icons[side] = block.getIcon(access, x, y, z, side);
            if (icons[side] == null) return false;
        }
        float[] tint = color(block, access, x, y, z);
        double bx = 0;
        double by = 0;
        double bz = 0;
        if (access.visible(block, x, y - 1, z, 0))
            faceY(out, icons[0], bx, by + minY, bz, minX, minZ, maxX, maxZ, false, tint, .5F);
        if (access.visible(block, x, y + 1, z, 1))
            faceY(out, icons[1], bx, by + maxY, bz, minX, minZ, maxX, maxZ, true, tint, 1F);
        if (access.visible(block, x, y, z - 1, 2))
            faceZ(out, icons[2], bx, by, bz + minZ, minX, minY, maxX, maxY, false, mirrorSides, tint, .8F);
        if (access.visible(block, x, y, z + 1, 3))
            faceZ(out, icons[3], bx, by, bz + maxZ, minX, minY, maxX, maxY, true, false, tint, .8F);
        if (access.visible(block, x - 1, y, z, 4))
            faceX(out, icons[4], bx + minX, by, bz, minY, minZ, maxY, maxZ, false, false, tint, .6F);
        if (access.visible(block, x + 1, y, z, 5))
            faceX(out, icons[5], bx + maxX, by, bz, minY, minZ, maxY, maxZ, true, mirrorSides, tint, .6F);
        return true;
    }

    private static void verticalX(AppearanceMesh.Builder out, IIcon icon, double bx, double by, double z, double x0,
        double x1, double u0, double u1, float[] c) {
        quad(
            out,
            bx + x0,
            by + 1D,
            z,
            icon.getInterpolatedU(u0),
            icon.getMinV(),
            bx + x0,
            by,
            z,
            icon.getInterpolatedU(u0),
            icon.getMaxV(),
            bx + x1,
            by,
            z,
            icon.getInterpolatedU(u1),
            icon.getMaxV(),
            bx + x1,
            by + 1D,
            z,
            icon.getInterpolatedU(u1),
            icon.getMinV(),
            c,
            1F);
        quad(
            out,
            bx + x1,
            by + 1D,
            z,
            icon.getInterpolatedU(u0),
            icon.getMinV(),
            bx + x1,
            by,
            z,
            icon.getInterpolatedU(u0),
            icon.getMaxV(),
            bx + x0,
            by,
            z,
            icon.getInterpolatedU(u1),
            icon.getMaxV(),
            bx + x0,
            by + 1D,
            z,
            icon.getInterpolatedU(u1),
            icon.getMinV(),
            c,
            1F);
    }

    private static void verticalZ(AppearanceMesh.Builder out, IIcon icon, double x, double by, double bz, double z0,
        double z1, double u0, double u1, float[] c) {
        quad(
            out,
            x,
            by + 1D,
            bz + z0,
            icon.getInterpolatedU(u0),
            icon.getMinV(),
            x,
            by,
            bz + z0,
            icon.getInterpolatedU(u0),
            icon.getMaxV(),
            x,
            by,
            bz + z1,
            icon.getInterpolatedU(u1),
            icon.getMaxV(),
            x,
            by + 1D,
            bz + z1,
            icon.getInterpolatedU(u1),
            icon.getMinV(),
            c,
            1F);
        quad(
            out,
            x,
            by + 1D,
            bz + z1,
            icon.getInterpolatedU(u0),
            icon.getMinV(),
            x,
            by,
            bz + z1,
            icon.getInterpolatedU(u0),
            icon.getMaxV(),
            x,
            by,
            bz + z0,
            icon.getInterpolatedU(u1),
            icon.getMaxV(),
            x,
            by + 1D,
            bz + z0,
            icon.getInterpolatedU(u1),
            icon.getMinV(),
            c,
            1F);
    }

    private static void verticalEdgeZ(AppearanceMesh.Builder out, IIcon icon, double x, double by, double bz,
        float[] c) {
        verticalZ(out, icon, x, by, bz, .4375D, .5625D, 7D, 9D, c);
    }

    private static void verticalEdgeX(AppearanceMesh.Builder out, IIcon icon, double bx, double by, double z,
        float[] c) {
        verticalX(out, icon, bx, by, z, .4375D, .5625D, 7D, 9D, c);
    }

    private static void paneCapX(AppearanceMesh.Builder out, IIcon icon, double x0, double x1, double y, double bz,
        double v0, double v1, float[] c) {
        float u7 = icon.getInterpolatedU(7D), u9 = icon.getInterpolatedU(9D);
        float tv0 = icon.getInterpolatedV(v0), tv1 = icon.getInterpolatedV(v1);
        double z0 = bz + .4375D, z1 = bz + .5625D;
        quad(out, x0, y, z1, u9, tv0, x1, y, z1, u9, tv1, x1, y, z0, u7, tv1, x0, y, z0, u7, tv0, c, 1F);
        quad(out, x1, y, z1, u9, tv0, x0, y, z1, u9, tv1, x0, y, z0, u7, tv1, x1, y, z0, u7, tv0, c, 1F);
    }

    private static void paneCapZ(AppearanceMesh.Builder out, IIcon icon, double bx, double y, double z0, double z1,
        boolean north, float[] c) {
        float ux0 = icon.getInterpolatedU(north ? 9D : 7D);
        float ux1 = icon.getInterpolatedU(north ? 7D : 9D);
        float v0 = icon.getInterpolatedV(north ? 0D : 8D);
        float v1 = icon.getInterpolatedV(north ? 8D : 16D);
        double x0 = bx + .4375D, x1 = bx + .5625D;
        quad(out, x0, y, z0, ux0, v0, x0, y, z1, ux0, v1, x1, y, z1, ux1, v1, x1, y, z0, ux1, v0, c, 1F);
        quad(out, x0, y, z1, ux0, v0, x0, y, z0, ux0, v1, x1, y, z0, ux1, v1, x1, y, z1, ux1, v0, c, 1F);
    }

    private static void paneCapZFull(AppearanceMesh.Builder out, IIcon icon, double bx, double y, double z0, double z1,
        float[] c) {
        float u7 = icon.getInterpolatedU(7D), u9 = icon.getInterpolatedU(9D);
        float v0 = icon.getMinV(), v1 = icon.getMaxV();
        double x0 = bx + .4375D, x1 = bx + .5625D;
        quad(out, x1, y, z1, u9, v1, x1, y, z0, u9, v0, x0, y, z0, u7, v0, x0, y, z1, u7, v1, c, 1F);
        quad(out, x1, y, z0, u9, v1, x1, y, z1, u9, v0, x0, y, z1, u7, v0, x0, y, z0, u7, v1, c, 1F);
    }

    private static void stainedVerticalX(AppearanceMesh.Builder out, IIcon icon, double bx, double by, double z,
        double x0, double x1, boolean north, float[] c) {
        float u0 = icon.getInterpolatedU(x0 * 16D);
        float u1 = icon.getInterpolatedU(x1 * 16D);
        if (north) quad(
            out,
            bx + x1,
            by + .999D,
            z,
            u1,
            icon.getMinV(),
            bx + x1,
            by + .001D,
            z,
            u1,
            icon.getMaxV(),
            bx + x0,
            by + .001D,
            z,
            u0,
            icon.getMaxV(),
            bx + x0,
            by + .999D,
            z,
            u0,
            icon.getMinV(),
            c,
            1F);
        else quad(
            out,
            bx + x0,
            by + .999D,
            z,
            u0,
            icon.getMinV(),
            bx + x0,
            by + .001D,
            z,
            u0,
            icon.getMaxV(),
            bx + x1,
            by + .001D,
            z,
            u1,
            icon.getMaxV(),
            bx + x1,
            by + .999D,
            z,
            u1,
            icon.getMinV(),
            c,
            1F);
    }

    private static void stainedVerticalZ(AppearanceMesh.Builder out, IIcon icon, double x, double by, double bz,
        double z0, double z1, boolean east, float[] c) {
        float u0 = icon.getInterpolatedU(z0 * 16D);
        float u1 = icon.getInterpolatedU(z1 * 16D);
        if (east) quad(
            out,
            x,
            by + .999D,
            bz + z1,
            u1,
            icon.getMinV(),
            x,
            by + .001D,
            bz + z1,
            u1,
            icon.getMaxV(),
            x,
            by + .001D,
            bz + z0,
            u0,
            icon.getMaxV(),
            x,
            by + .999D,
            bz + z0,
            u0,
            icon.getMinV(),
            c,
            1F);
        else quad(
            out,
            x,
            by + .999D,
            bz + z0,
            u0,
            icon.getMinV(),
            x,
            by + .001D,
            bz + z0,
            u0,
            icon.getMaxV(),
            x,
            by + .001D,
            bz + z1,
            u1,
            icon.getMaxV(),
            x,
            by + .999D,
            bz + z1,
            u1,
            icon.getMinV(),
            c,
            1F);
    }

    private static void stainedCaps(AppearanceMesh.Builder out, IIcon icon, double bx, double by, double bz,
        boolean west, boolean east, boolean north, boolean south, float[] c) {
        stainedCapZ(out, icon, bx + .4375D, bx + .5625D, by, bz + .4375D, bz + .5625D, 7D, 9D, c);
        if (west) stainedCapX(out, icon, bx, bx + .4375D, by, bz + .4375D, bz + .5625D, 0D, 7D, 0D, 7D, c);
        if (east) stainedCapX(out, icon, bx + .5625D, bx + 1D, by, bz + .4375D, bz + .5625D, 9D, 0D, 9D, 16D, c);
        if (north) stainedCapZ(out, icon, bx + .4375D, bx + .5625D, by, bz, bz + .4375D, 0D, 7D, c);
        if (south) stainedCapZ(out, icon, bx + .4375D, bx + .5625D, by, bz + .5625D, bz + 1D, 9D, 16D, c);
    }

    private static void stainedCapX(AppearanceMesh.Builder out, IIcon icon, double x0, double x1, double by, double z0,
        double z1, double topV0, double topV1, double bottomV0, double bottomV1, float[] c) {
        float u7 = icon.getInterpolatedU(7D), u9 = icon.getInterpolatedU(9D);
        float tv0 = icon.getInterpolatedV(topV0), tv1 = icon.getInterpolatedV(topV1);
        float bv0 = icon.getInterpolatedV(bottomV0), bv1 = icon.getInterpolatedV(bottomV1);
        quad(
            out,
            x0,
            by + .999D,
            z1,
            u9,
            tv0,
            x1,
            by + .999D,
            z1,
            u9,
            tv1,
            x1,
            by + .999D,
            z0,
            u7,
            tv1,
            x0,
            by + .999D,
            z0,
            u7,
            tv0,
            c,
            1F);
        quad(
            out,
            x1,
            by + .001D,
            z1,
            u7,
            bv1,
            x0,
            by + .001D,
            z1,
            u7,
            bv0,
            x0,
            by + .001D,
            z0,
            u9,
            bv0,
            x1,
            by + .001D,
            z0,
            u9,
            bv1,
            c,
            1F);
    }

    private static void stainedCapZ(AppearanceMesh.Builder out, IIcon icon, double x0, double x1, double by, double z0,
        double z1, double v0, double v1, float[] c) {
        float u7 = icon.getInterpolatedU(7D), u9 = icon.getInterpolatedU(9D);
        float tv0 = icon.getInterpolatedV(v0), tv1 = icon.getInterpolatedV(v1);
        quad(
            out,
            x1,
            by + .999D,
            z0,
            u9,
            tv0,
            x0,
            by + .999D,
            z0,
            u7,
            tv0,
            x0,
            by + .999D,
            z1,
            u7,
            tv1,
            x1,
            by + .999D,
            z1,
            u9,
            tv1,
            c,
            1F);
        quad(
            out,
            x0,
            by + .001D,
            z0,
            u7,
            tv0,
            x1,
            by + .001D,
            z0,
            u9,
            tv0,
            x1,
            by + .001D,
            z1,
            u9,
            tv1,
            x0,
            by + .001D,
            z1,
            u7,
            tv1,
            c,
            1F);
    }

    private static void faceY(AppearanceMesh.Builder out, IIcon icon, double bx, double y, double bz, double x0,
        double z0, double x1, double z1, boolean top, float[] c, float shade) {
        float u0 = icon.getInterpolatedU(x0 * 16D), u1 = icon.getInterpolatedU(x1 * 16D);
        float v0 = icon.getInterpolatedV(z0 * 16D), v1 = icon.getInterpolatedV(z1 * 16D);
        if (top) quad(
            out,
            bx + x1,
            y,
            bz + z1,
            u1,
            v1,
            bx + x1,
            y,
            bz + z0,
            u1,
            v0,
            bx + x0,
            y,
            bz + z0,
            u0,
            v0,
            bx + x0,
            y,
            bz + z1,
            u0,
            v1,
            c,
            shade);
        else quad(
            out,
            bx + x0,
            y,
            bz + z1,
            u0,
            v1,
            bx + x0,
            y,
            bz + z0,
            u0,
            v0,
            bx + x1,
            y,
            bz + z0,
            u1,
            v0,
            bx + x1,
            y,
            bz + z1,
            u1,
            v1,
            c,
            shade);
    }

    private static void faceZ(AppearanceMesh.Builder out, IIcon icon, double bx, double by, double z, double x0,
        double y0, double x1, double y1, boolean south, boolean mirror, float[] c, float shade) {
        float u0 = icon.getInterpolatedU((mirror ? 1D - x1 : x0) * 16D);
        float u1 = icon.getInterpolatedU((mirror ? 1D - x0 : x1) * 16D);
        float v0 = icon.getInterpolatedV((1D - y1) * 16D), v1 = icon.getInterpolatedV((1D - y0) * 16D);
        if (south) quad(
            out,
            bx + x0,
            by + y1,
            z,
            u0,
            v0,
            bx + x0,
            by + y0,
            z,
            u0,
            v1,
            bx + x1,
            by + y0,
            z,
            u1,
            v1,
            bx + x1,
            by + y1,
            z,
            u1,
            v0,
            c,
            shade);
        else quad(
            out,
            bx + x0,
            by + y1,
            z,
            u1,
            v0,
            bx + x1,
            by + y1,
            z,
            u0,
            v0,
            bx + x1,
            by + y0,
            z,
            u0,
            v1,
            bx + x0,
            by + y0,
            z,
            u1,
            v1,
            c,
            shade);
    }

    private static void faceX(AppearanceMesh.Builder out, IIcon icon, double x, double by, double bz, double y0,
        double z0, double y1, double z1, boolean east, boolean mirror, float[] c, float shade) {
        float u0 = icon.getInterpolatedU((mirror ? 1D - z1 : z0) * 16D);
        float u1 = icon.getInterpolatedU((mirror ? 1D - z0 : z1) * 16D);
        float v0 = icon.getInterpolatedV((1D - y1) * 16D), v1 = icon.getInterpolatedV((1D - y0) * 16D);
        if (east) quad(
            out,
            x,
            by + y0,
            bz + z1,
            u0,
            v1,
            x,
            by + y0,
            bz + z0,
            u1,
            v1,
            x,
            by + y1,
            bz + z0,
            u1,
            v0,
            x,
            by + y1,
            bz + z1,
            u0,
            v0,
            c,
            shade);
        else quad(
            out,
            x,
            by + y1,
            bz + z1,
            u1,
            v0,
            x,
            by + y1,
            bz + z0,
            u0,
            v0,
            x,
            by + y0,
            bz + z0,
            u0,
            v1,
            x,
            by + y0,
            bz + z1,
            u1,
            v1,
            c,
            shade);
    }

    private static float[] color(Block block, BlockAccess access, int x, int y, int z) {
        return VanillaGhostGeometry.color(block.colorMultiplier(access, x, y, z));
    }

    private static void quad(AppearanceMesh.Builder out, double x0, double y0, double z0, float u0, float v0, double x1,
        double y1, double z1, float u1, float v1, double x2, double y2, double z2, float u2, float v2, double x3,
        double y3, double z3, float u3, float v3, float[] c, float shade) {
        vertex(out, x0, y0, z0, u0, v0, c, shade);
        vertex(out, x1, y1, z1, u1, v1, c, shade);
        vertex(out, x2, y2, z2, u2, v2, c, shade);
        vertex(out, x3, y3, z3, u3, v3, c, shade);
    }

    private static void vertex(AppearanceMesh.Builder out, double x, double y, double z, float u, float v, float[] c,
        float shade) {
        out.vertex((float) x, (float) y, (float) z, u, v, c[0] * shade, c[1] * shade, c[2] * shade, ALPHA);
    }

    private static final class Bounds {

        private final double minX;
        private final double minY;
        private final double minZ;
        private final double maxX;
        private final double maxY;
        private final double maxZ;

        private Bounds(Block block) {
            minX = block.getBlockBoundsMinX();
            minY = block.getBlockBoundsMinY();
            minZ = block.getBlockBoundsMinZ();
            maxX = block.getBlockBoundsMaxX();
            maxY = block.getBlockBoundsMaxY();
            maxZ = block.getBlockBoundsMaxZ();
        }

        private void restore(Block block) {
            block.setBlockBounds((float) minX, (float) minY, (float) minZ, (float) maxX, (float) maxY, (float) maxZ);
        }
    }
}
