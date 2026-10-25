package club.heiqi.qz_architect.integration.minecraft.client;

import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import club.heiqi.qz_architect.blueprint.ghost.GhostModelContext;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.block.Block;
import net.minecraft.block.BlockBed;
import net.minecraft.block.BlockLever;
import net.minecraft.block.BlockPistonBase;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.init.Blocks;
import net.minecraft.util.Direction;
import net.minecraft.util.IIcon;
import net.minecraft.util.MathHelper;

/** Pure-quad adapters for vanilla mechanical render types. */
@SideOnly(Side.CLIENT)
final class VanillaMechanicalGhostModels {

    // 全息不透明度由绘制阶段统一调制；几何缓存只保存模型自身的 alpha。
    private static final float GHOST_ALPHA = 1.0F;
    private static final int[] OFFSET_X = { 0, 0, 0, 0, -1, 1 };
    private static final int[] OFFSET_Y = { -1, 1, 0, 0, 0, 0 };
    private static final int[] OFFSET_Z = { 0, 0, -1, 1, 0, 0 };

    private VanillaMechanicalGhostModels() {}

    static boolean appendLever(
        GhostModelContext context,
        GhostMesh.Builder output,
        BlueprintBlockAccess access,
        BlockLever lever,
        int metadata) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        int orientation = metadata & 7;
        double[] oldBounds = bounds(lever);
        try {
            lever.setBlockBoundsBasedOnState(access, x, y, z);
            double[] base = leverBaseBounds(orientation);
            IIcon stone = Blocks.cobblestone.getBlockTextureFromSide(1);
            IIcon handle = lever.getBlockTextureFromSide(0);
            if (stone == null || handle == null) return false;
            float[] color = color(lever, access, x, y, z);
            appendCuboid(output, lever, access, x, y, z, base, stone, color, null);
            appendLeverHandle(output, handle, x & 15, y & 15, z & 15, orientation, (metadata & 8) != 0);
            return true;
        } finally {
            restoreBounds(lever, oldBounds);
        }
    }

    static boolean appendBed(
        GhostModelContext context,
        GhostMesh.Builder output,
        BlueprintBlockAccess access,
        BlockBed bed,
        int metadata) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        double[] oldBounds = bounds(bed);
        try {
            bed.setBlockBoundsBasedOnState(access, x, y, z);
            double minX = bed.getBlockBoundsMinX();
            double minY = bed.getBlockBoundsMinY();
            double minZ = bed.getBlockBoundsMinZ();
            double maxX = bed.getBlockBoundsMaxX();
            double maxY = bed.getBlockBoundsMaxY();
            double maxZ = bed.getBlockBoundsMaxZ();
            if (!validBounds(minX, minY, minZ, maxX, maxY, maxZ)) return false;
            int direction = bed.getBedDirection(access, x, y, z);
            if (direction < 0 || direction > 3) return false;
            boolean foot = bed.isBedFoot(access, x, y, z);
            IIcon bottom = bed.getIcon(access, x, y, z, 0);
            IIcon top = bed.getIcon(access, x, y, z, 1);
            if (bottom == null || top == null) return false;
            double cellX = x & 15;
            double cellY = y & 15;
            double cellZ = z & 15;

            appendFace(output, 0, bottom, cellX, cellY, cellZ,
                minX, minY + 0.1875D, minZ, maxX, maxY, maxZ, 0, false, 0.5F, 0.5F, 0.5F);
            appendBedTop(output, top, cellX, cellY, cellZ, minX, minZ, maxX, maxY, maxZ, direction);

            int omittedSide = Direction.directionToFacing[direction];
            if (foot) omittedSide = Direction.directionToFacing[Direction.rotateOpposite[direction]];
            int flippedSide = 4;
            if (direction == 0) flippedSide = 5;
            else if (direction == 1) flippedSide = 3;
            else if (direction == 3) flippedSide = 2;
            for (int side = 2; side < 6; side++) {
                if (side == omittedSide || !visible(bed, access, x, y, z, side)) continue;
                IIcon icon = bed.getIcon(access, x, y, z, side);
                if (icon == null) return false;
                float shade = side < 4 ? 0.8F : 0.6F;
                appendFace(output, side, icon, cellX, cellY, cellZ,
                    minX, minY, minZ, maxX, maxY, maxZ, 0, side == flippedSide, shade, shade, shade);
            }
            return true;
        } finally {
            restoreBounds(bed, oldBounds);
        }
    }

    static boolean appendPistonBase(
        GhostModelContext context,
        GhostMesh.Builder output,
        BlueprintBlockAccess access,
        BlockPistonBase piston,
        int metadata) {
        if (BlockPistonBase.isExtended(metadata)) return false;
        int orientation = BlockPistonBase.getPistonOrientation(metadata);
        if (orientation < 0 || orientation > 5) return false;
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        double[] oldBounds = bounds(piston);
        try {
            piston.func_150070_b(0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F);
            int[] rotations = pistonRotations(orientation);
            float[] color = color(piston, access, x, y, z);
            appendCuboid(output, piston, access, x, y, z,
                new double[] { 0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D }, null, color, rotations);
            return true;
        } finally {
            restoreBounds(piston, oldBounds);
        }
    }

    private static void appendLeverHandle(
        GhostMesh.Builder output,
        IIcon icon,
        int x,
        int y,
        int z,
        int orientation,
        boolean powered) {
        double[][] vertices = {
            { -0.0625D, 0.0D, -0.0625D }, { 0.0625D, 0.0D, -0.0625D },
            { 0.0625D, 0.0D, 0.0625D }, { -0.0625D, 0.0D, 0.0625D },
            { -0.0625D, 0.625D, -0.0625D }, { 0.0625D, 0.625D, -0.0625D },
            { 0.0625D, 0.625D, 0.0625D }, { -0.0625D, 0.625D, 0.0625D }
        };
        float angle = powered ? (float) Math.PI * 2.0F / 9.0F : -(float) Math.PI * 2.0F / 9.0F;
        for (double[] vertex : vertices) {
            vertex[2] += powered ? -0.0625D : 0.0625D;
            rotateX(vertex, angle);
            if (orientation == 0 || orientation == 7) rotateZ(vertex, (float) Math.PI);
            if (orientation == 6 || orientation == 0) rotateY(vertex, (float) Math.PI / 2.0F);
            if (orientation > 0 && orientation < 5) {
                vertex[1] -= 0.375D;
                rotateX(vertex, (float) Math.PI / 2.0F);
                if (orientation == 3) rotateY(vertex, (float) Math.PI);
                else if (orientation == 2) rotateY(vertex, (float) Math.PI / 2.0F);
                else if (orientation == 1) rotateY(vertex, -(float) Math.PI / 2.0F);
                translate(vertex, x + 0.5D, y + 0.5D, z + 0.5D);
            } else if (orientation != 0 && orientation != 7) {
                translate(vertex, x + 0.5D, y + 0.125D, z + 0.5D);
            } else {
                translate(vertex, x + 0.5D, y + 0.875D, z + 0.5D);
            }
        }

        int[][] faces = {
            { 0, 1, 2, 3 }, { 7, 6, 5, 4 }, { 1, 0, 4, 5 },
            { 2, 1, 5, 6 }, { 3, 2, 6, 7 }, { 0, 3, 7, 4 }
        };
        for (int side = 0; side < faces.length; side++) {
            float minU = icon.getInterpolatedU(7.0D);
            float minV = icon.getInterpolatedV(6.0D);
            float maxU = icon.getInterpolatedU(9.0D);
            float maxV = side < 2 ? icon.getInterpolatedV(8.0D) : icon.getMaxV();
            int[] face = faces[side];
            handleVertex(output, vertices[face[0]], minU, maxV);
            handleVertex(output, vertices[face[1]], maxU, maxV);
            handleVertex(output, vertices[face[2]], maxU, minV);
            handleVertex(output, vertices[face[3]], minU, minV);
        }
    }

    private static void appendBedTop(
        GhostMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        double minX,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        int direction) {
        float minU = icon.getMinU();
        float maxU = icon.getMaxU();
        float minV = icon.getMinV();
        float maxV = icon.getMaxV();
        float u0 = minU;
        float u1 = maxU;
        float v0 = minV;
        float v1 = minV;
        float u2 = minU;
        float u3 = maxU;
        float v2 = maxV;
        float v3 = maxV;
        if (direction == 0) {
            u1 = minU;
            v0 = maxV;
            u2 = maxU;
            v3 = minV;
        } else if (direction == 2) {
            u0 = maxU;
            v1 = maxV;
            u3 = minU;
            v2 = minV;
        } else if (direction == 3) {
            u0 = maxU;
            v1 = maxV;
            u3 = minU;
            v2 = minV;
            u1 = minU;
            v0 = maxV;
            u2 = maxU;
            v3 = minV;
        }
        vertex(output, x + maxX, y + maxY, z + maxZ, u2, v2, 1.0F, 1.0F, 1.0F);
        vertex(output, x + maxX, y + maxY, z + minZ, u0, v0, 1.0F, 1.0F, 1.0F);
        vertex(output, x + minX, y + maxY, z + minZ, u1, v1, 1.0F, 1.0F, 1.0F);
        vertex(output, x + minX, y + maxY, z + maxZ, u3, v3, 1.0F, 1.0F, 1.0F);
    }

    private static void appendCuboid(
        GhostMesh.Builder output,
        Block block,
        BlueprintBlockAccess access,
        int x,
        int y,
        int z,
        double[] box,
        IIcon override,
        float[] color,
        int[] rotations) {
        float[] shades = { 0.5F, 1.0F, 0.8F, 0.8F, 0.6F, 0.6F };
        for (int side = 0; side < 6; side++) {
            if (!visible(block, access, x, y, z, side)) continue;
            IIcon icon = override == null ? block.getIcon(access, x, y, z, side) : override;
            if (icon == null) throw new IllegalArgumentException("Mechanical ghost icon is missing");
            float shade = shades[side];
            appendFace(output, side, icon, x & 15, y & 15, z & 15,
                box[0], box[1], box[2], box[3], box[4], box[5],
                rotations == null ? 0 : rotations[side], false,
                color[0] * shade, color[1] * shade, color[2] * shade);
        }
    }

    /** 共用面几何与 UV 映射；rotation 按各面的局部坐标解释。 */
    static void appendFace(
        GhostMesh.Builder output,
        int side,
        IIcon icon,
        double x,
        double y,
        double z,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        int rotation,
        boolean flip,
        float red,
        float green,
        float blue) {
        double[][] points;
        if (side == 0) points = new double[][] {
            { minX, minY, maxZ }, { minX, minY, minZ }, { maxX, minY, minZ }, { maxX, minY, maxZ }
        };
        else if (side == 1) points = new double[][] {
            { maxX, maxY, maxZ }, { maxX, maxY, minZ }, { minX, maxY, minZ }, { minX, maxY, maxZ }
        };
        else if (side == 2) points = new double[][] {
            { minX, maxY, minZ }, { maxX, maxY, minZ }, { maxX, minY, minZ }, { minX, minY, minZ }
        };
        else if (side == 3) points = new double[][] {
            { minX, maxY, maxZ }, { minX, minY, maxZ }, { maxX, minY, maxZ }, { maxX, maxY, maxZ }
        };
        else if (side == 4) points = new double[][] {
            { minX, maxY, maxZ }, { minX, maxY, minZ }, { minX, minY, minZ }, { minX, minY, maxZ }
        };
        else points = new double[][] {
            { maxX, minY, maxZ }, { maxX, minY, minZ }, { maxX, maxY, minZ }, { maxX, maxY, maxZ }
        };
        for (double[] point : points) {
            double[] uv = faceUv(side, rotation, point[0], point[1], point[2]);
            if (flip && side >= 2) uv[0] = 1.0D - uv[0];
            vertex(output, x + point[0], y + point[1], z + point[2],
                icon.getInterpolatedU(uv[0] * 16.0D), icon.getInterpolatedV(uv[1] * 16.0D), red, green, blue);
        }
    }

    private static double[] faceUv(int side, int rotation, double x, double y, double z) {
        double u;
        double v;
        if (side == 0) {
            u = x;
            v = z;
            if (rotation == 1) return new double[] { 1.0D - z, x };
            if (rotation == 2) return new double[] { z, 1.0D - x };
        } else if (side == 1) {
            u = x;
            v = z;
            if (rotation == 1) return new double[] { z, 1.0D - x };
            if (rotation == 2) return new double[] { 1.0D - z, x };
        } else if (side == 2) {
            u = 1.0D - x;
            v = 1.0D - y;
            if (rotation == 1) return new double[] { y, x };
            if (rotation == 2) return new double[] { 1.0D - y, 1.0D - x };
        } else if (side == 3) {
            u = x;
            v = 1.0D - y;
            if (rotation == 1) return new double[] { 1.0D - y, 1.0D - x };
            if (rotation == 2) return new double[] { y, x };
        } else if (side == 4) {
            u = 1.0D - z;
            v = 1.0D - y;
            if (rotation == 1) return new double[] { 1.0D - y, 1.0D - z };
            if (rotation == 2) return new double[] { y, z };
        } else {
            u = z;
            v = 1.0D - y;
            if (rotation == 1) return new double[] { y, z };
            if (rotation == 2) return new double[] { 1.0D - y, z };
        }
        return rotation == 3 ? new double[] { 1.0D - u, 1.0D - v } : new double[] { u, v };
    }

    private static double[] leverBaseBounds(int orientation) {
        if (orientation == 5) return new double[] { 0.3125D, 0.0D, 0.25D, 0.6875D, 0.1875D, 0.75D };
        if (orientation == 6) return new double[] { 0.25D, 0.0D, 0.3125D, 0.75D, 0.1875D, 0.6875D };
        if (orientation == 4) return new double[] { 0.3125D, 0.25D, 0.8125D, 0.6875D, 0.75D, 1.0D };
        if (orientation == 3) return new double[] { 0.3125D, 0.25D, 0.0D, 0.6875D, 0.75D, 0.1875D };
        if (orientation == 2) return new double[] { 0.8125D, 0.25D, 0.3125D, 1.0D, 0.75D, 0.6875D };
        if (orientation == 1) return new double[] { 0.0D, 0.25D, 0.3125D, 0.1875D, 0.75D, 0.6875D };
        if (orientation == 0) return new double[] { 0.25D, 0.8125D, 0.3125D, 0.75D, 1.0D, 0.6875D };
        return new double[] { 0.3125D, 0.8125D, 0.25D, 0.6875D, 1.0D, 0.75D };
    }

    private static int[] pistonRotations(int orientation) {
        int[] rotations = new int[6];
        if (orientation == 0) {
            rotations[2] = rotations[3] = rotations[4] = rotations[5] = 3;
        } else if (orientation == 2) {
            rotations[4] = 2;
            rotations[5] = 1;
        } else if (orientation == 3) {
            rotations[0] = rotations[1] = 3;
            rotations[4] = 1;
            rotations[5] = 2;
        } else if (orientation == 4) {
            rotations[0] = 1;
            rotations[1] = 2;
            rotations[2] = 1;
            rotations[3] = 2;
        } else if (orientation == 5) {
            rotations[0] = 2;
            rotations[1] = 1;
            rotations[2] = 2;
            rotations[3] = 1;
        }
        return rotations;
    }

    private static boolean visible(Block block, BlueprintBlockAccess access, int x, int y, int z, int side) {
        return block.shouldSideBeRendered(access, x + OFFSET_X[side], y + OFFSET_Y[side], z + OFFSET_Z[side], side);
    }

    private static float[] color(Block block, BlueprintBlockAccess access, int x, int y, int z) {
        int color = block.colorMultiplier(access, x, y, z);
        float red = (color >> 16 & 255) / 255.0F;
        float green = (color >> 8 & 255) / 255.0F;
        float blue = (color & 255) / 255.0F;
        if (EntityRenderer.anaglyphEnable) {
            float convertedRed = (red * 30.0F + green * 59.0F + blue * 11.0F) / 100.0F;
            float convertedGreen = (red * 30.0F + green * 70.0F) / 100.0F;
            float convertedBlue = (red * 30.0F + blue * 70.0F) / 100.0F;
            red = convertedRed;
            green = convertedGreen;
            blue = convertedBlue;
        }
        return new float[] { red, green, blue };
    }

    private static double[] bounds(Block block) {
        return new double[] {
            block.getBlockBoundsMinX(), block.getBlockBoundsMinY(), block.getBlockBoundsMinZ(),
            block.getBlockBoundsMaxX(), block.getBlockBoundsMaxY(), block.getBlockBoundsMaxZ()
        };
    }

    private static boolean validBounds(
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ) {
        return finite(minX) && finite(minY) && finite(minZ)
            && finite(maxX) && finite(maxY) && finite(maxZ)
            && minX >= 0.0D && minY >= 0.0D && minZ >= 0.0D
            && maxX <= 1.0D && maxY <= 1.0D && maxZ <= 1.0D
            && minX < maxX && minY < maxY && minZ < maxZ;
    }

    private static boolean finite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }

    private static void restoreBounds(Block block, double[] bounds) {
        block.setBlockBounds((float) bounds[0], (float) bounds[1], (float) bounds[2],
            (float) bounds[3], (float) bounds[4], (float) bounds[5]);
    }

    private static void rotateX(double[] point, float angle) {
        float cosine = MathHelper.cos(angle);
        float sine = MathHelper.sin(angle);
        double y = point[1] * cosine + point[2] * sine;
        double z = point[2] * cosine - point[1] * sine;
        point[1] = y;
        point[2] = z;
    }

    private static void rotateY(double[] point, float angle) {
        float cosine = MathHelper.cos(angle);
        float sine = MathHelper.sin(angle);
        double x = point[0] * cosine + point[2] * sine;
        double z = point[2] * cosine - point[0] * sine;
        point[0] = x;
        point[2] = z;
    }

    private static void rotateZ(double[] point, float angle) {
        float cosine = MathHelper.cos(angle);
        float sine = MathHelper.sin(angle);
        double x = point[0] * cosine + point[1] * sine;
        double y = point[1] * cosine - point[0] * sine;
        point[0] = x;
        point[1] = y;
    }

    private static void translate(double[] point, double x, double y, double z) {
        point[0] += x;
        point[1] += y;
        point[2] += z;
    }

    private static void handleVertex(GhostMesh.Builder output, double[] point, float u, float v) {
        vertex(output, point[0], point[1], point[2], u, v, 1.0F, 1.0F, 1.0F);
    }

    private static void vertex(
        GhostMesh.Builder output,
        double x,
        double y,
        double z,
        float u,
        float v,
        float red,
        float green,
        float blue) {
        output.vertex((float) x, (float) y, (float) z, u, v, red, green, blue, GHOST_ALPHA);
    }
}
