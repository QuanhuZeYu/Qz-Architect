package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.block.BlockBed;
import net.minecraft.block.BlockLever;
import net.minecraft.block.BlockPistonBase;
import net.minecraft.init.Blocks;
import net.minecraft.util.Direction;
import net.minecraft.util.IIcon;
import net.minecraft.util.MathHelper;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 原版机械部件的自有四边形模型。 */
@SideOnly(Side.CLIENT)
final class VanillaMechanicalGhostModels {

    private static final float GHOST_ALPHA = 1.0F;
    private static final int[] OFFSET_X = { 0, 0, 0, 0, -1, 1 };
    private static final int[] OFFSET_Y = { -1, 1, 0, 0, 0, 0 };
    private static final int[] OFFSET_Z = { 0, 0, -1, 1, 0, 0 };

    private VanillaMechanicalGhostModels() {}

    enum Model {

        LEVER,
        BED,
        PISTON;

        boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block,
            int metadata) {
            switch (this) {
                case LEVER:
                    return appendLever(context, output, access, (BlockLever) block, metadata);
                case BED:
                    return appendBed(context, output, access, (BlockBed) block, metadata);
                case PISTON:
                    return appendPistonBase(context, output, access, (BlockPistonBase) block, metadata);
                default:
                    throw new IllegalStateException("Unknown mechanical ghost model");
            }
        }
    }

    static Model select(Block block) {
        switch (block.getRenderType()) {
            case 12:
                return block instanceof BlockLever ? Model.LEVER : null;
            case 14:
                return block instanceof BlockBed ? Model.BED : null;
            case 16:
                return block instanceof BlockPistonBase ? Model.PISTON : null;
            default:
                return null;
        }
    }

    static boolean appendLever(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        BlockLever lever, int metadata) {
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
            appendLeverHandle(output, handle, 0, 0, 0, orientation, (metadata & 8) != 0);
            return true;
        } finally {
            restoreBounds(lever, oldBounds);
        }
    }

    static boolean appendBed(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, BlockBed bed,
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
            if (!VanillaGhostGeometry.validBounds(minX, minY, minZ, maxX, maxY, maxZ)) return false;
            int direction = bed.getBedDirection(access, x, y, z);
            if (direction < 0 || direction > 3) return false;
            boolean foot = bed.isBedFoot(access, x, y, z);
            IIcon bottom = bed.getIcon(access, x, y, z, 0);
            IIcon top = bed.getIcon(access, x, y, z, 1);
            if (bottom == null || top == null) return false;
            double cellX = 0;
            double cellY = 0;
            double cellZ = 0;

            VanillaGhostGeometry.blockFace(
                output,
                0,
                bottom,
                cellX,
                cellY,
                cellZ,
                minX,
                minY + 0.1875D,
                minZ,
                maxX,
                maxY,
                maxZ,
                0,
                false,
                0.5F,
                0.5F,
                0.5F);
            appendBedTop(output, top, cellX, cellY, cellZ, minX, minZ, maxX, maxY, maxZ, direction);

            int omittedSide = Direction.directionToFacing[direction];
            if (foot) omittedSide = Direction.directionToFacing[Direction.rotateOpposite[direction]];
            int flippedSide = bedFlippedSide(direction);
            for (int side = 2; side < 6; side++) {
                if (side == omittedSide || !visible(bed, access, x, y, z, side)) continue;
                IIcon icon = bed.getIcon(access, x, y, z, side);
                if (icon == null) return false;
                float shade = side < 4 ? 0.8F : 0.6F;
                VanillaGhostGeometry.blockFace(
                    output,
                    side,
                    icon,
                    cellX,
                    cellY,
                    cellZ,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    0,
                    side == flippedSide,
                    shade,
                    shade,
                    shade);
            }
            return true;
        } finally {
            restoreBounds(bed, oldBounds);
        }
    }

    static boolean appendPistonBase(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        BlockPistonBase piston, int metadata) {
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
            appendCuboid(
                output,
                piston,
                access,
                x,
                y,
                z,
                new double[] { 0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D },
                null,
                color,
                rotations);
            return true;
        } finally {
            restoreBounds(piston, oldBounds);
        }
    }

    private static void appendLeverHandle(AppearanceMesh.Builder output, IIcon icon, int x, int y, int z,
        int orientation, boolean powered) {
        double[][] vertices = { { -0.0625D, 0.0D, -0.0625D }, { 0.0625D, 0.0D, -0.0625D }, { 0.0625D, 0.0D, 0.0625D },
            { -0.0625D, 0.0D, 0.0625D }, { -0.0625D, 0.625D, -0.0625D }, { 0.0625D, 0.625D, -0.0625D },
            { 0.0625D, 0.625D, 0.0625D }, { -0.0625D, 0.625D, 0.0625D } };
        positionLeverHandle(vertices, x, y, z, orientation, powered);

        int[][] faces = { { 0, 1, 2, 3 }, { 7, 6, 5, 4 }, { 1, 0, 4, 5 }, { 2, 1, 5, 6 }, { 3, 2, 6, 7 },
            { 0, 3, 7, 4 } };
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

    private static void positionLeverHandle(double[][] vertices, int x, int y, int z, int orientation,
        boolean powered) {
        float angle = powered ? (float) Math.PI * 2.0F / 9.0F : -(float) Math.PI * 2.0F / 9.0F;
        for (double[] vertex : vertices) {
            vertex[2] += powered ? -0.0625D : 0.0625D;
            rotateX(vertex, angle);
            positionLeverVertex(vertex, x, y, z, orientation);
        }
    }

    private static void positionLeverVertex(double[] vertex, int x, int y, int z, int orientation) {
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

    private static int bedFlippedSide(int direction) {
        switch (direction) {
            case 0:
                return 5;
            case 1:
                return 3;
            case 3:
                return 2;
            default:
                return 4;
        }
    }

    private static void appendBedTop(AppearanceMesh.Builder output, IIcon icon, double x, double y, double z,
        double minX, double minZ, double maxX, double maxY, double maxZ, int direction) {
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

    private static void appendCuboid(AppearanceMesh.Builder output, Block block, BlockAccess access, int x, int y,
        int z, double[] box, IIcon override, float[] color, int[] rotations) {
        float[] shades = { 0.5F, 1.0F, 0.8F, 0.8F, 0.6F, 0.6F };
        for (int side = 0; side < 6; side++) {
            if (!visible(block, access, x, y, z, side)) continue;
            IIcon icon = override == null ? block.getIcon(access, x, y, z, side) : override;
            if (icon == null) throw new IllegalArgumentException("Mechanical ghost icon is missing");
            float shade = shades[side];
            VanillaGhostGeometry.blockFace(
                output,
                side,
                icon,
                0,
                0,
                0,
                box[0],
                box[1],
                box[2],
                box[3],
                box[4],
                box[5],
                rotations == null ? 0 : rotations[side],
                false,
                color[0] * shade,
                color[1] * shade,
                color[2] * shade);
        }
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

    private static boolean visible(Block block, BlockAccess access, int x, int y, int z, int side) {
        return access.visible(block, x + OFFSET_X[side], y + OFFSET_Y[side], z + OFFSET_Z[side], side);
    }

    private static float[] color(Block block, BlockAccess access, int x, int y, int z) {
        return VanillaGhostGeometry.color(block.colorMultiplier(access, x, y, z));
    }

    private static double[] bounds(Block block) {
        return new double[] { block.getBlockBoundsMinX(), block.getBlockBoundsMinY(), block.getBlockBoundsMinZ(),
            block.getBlockBoundsMaxX(), block.getBlockBoundsMaxY(), block.getBlockBoundsMaxZ() };
    }

    private static void restoreBounds(Block block, double[] bounds) {
        block.setBlockBounds(
            (float) bounds[0],
            (float) bounds[1],
            (float) bounds[2],
            (float) bounds[3],
            (float) bounds[4],
            (float) bounds[5]);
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

    private static void handleVertex(AppearanceMesh.Builder output, double[] point, float u, float v) {
        vertex(output, point[0], point[1], point[2], u, v, 1.0F, 1.0F, 1.0F);
    }

    private static void vertex(AppearanceMesh.Builder output, double x, double y, double z, float u, float v, float red,
        float green, float blue) {
        output.vertex((float) x, (float) y, (float) z, u, v, red, green, blue, GHOST_ALPHA);
    }
}
