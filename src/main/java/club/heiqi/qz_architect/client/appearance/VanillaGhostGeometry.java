package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.util.IIcon;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 原版模型贡献者共用的四边形构造，输出当前单格局部坐标。 */
@SideOnly(Side.CLIENT)
final class VanillaGhostGeometry {

    private static final float[] SHADE = { .5F, 1F, .8F, .8F, .6F, .6F };
    private static final int[][][] FACE_CORNERS = { { { 0, 0, 1 }, { 0, 0, 0 }, { 1, 0, 0 }, { 1, 0, 1 } },
        { { 1, 1, 1 }, { 1, 1, 0 }, { 0, 1, 0 }, { 0, 1, 1 } }, { { 0, 1, 0 }, { 1, 1, 0 }, { 1, 0, 0 }, { 0, 0, 0 } },
        { { 0, 1, 1 }, { 0, 0, 1 }, { 1, 0, 1 }, { 1, 1, 1 } }, { { 0, 1, 1 }, { 0, 1, 0 }, { 0, 0, 0 }, { 0, 0, 1 } },
        { { 1, 0, 1 }, { 1, 0, 0 }, { 1, 1, 0 }, { 1, 1, 1 } } };

    private VanillaGhostGeometry() {}

    static float shade(int side) {
        return SHADE[side];
    }

    static void box(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata, double minX,
        double minY, double minZ, double maxX, double maxY, double maxZ) {
        IIcon[] icons = new IIcon[6];
        for (int side = 0; side < icons.length; side++) icons[side] = block.getIcon(side, metadata);
        box(context, output, icons, minX, minY, minZ, maxX, maxY, maxZ);
    }

    static void box(ModelContext context, AppearanceMesh.Builder output, IIcon icon, double minX, double minY,
        double minZ, double maxX, double maxY, double maxZ) {
        for (int side = 0; side < 6; side++) face(context, output, icon, side, minX, minY, minZ, maxX, maxY, maxZ);
    }

    static void box(ModelContext context, AppearanceMesh.Builder output, IIcon[] icons, double minX, double minY,
        double minZ, double maxX, double maxY, double maxZ) {
        if (icons == null || icons.length != 6)
            throw new IllegalArgumentException("A ghost box requires six face icons");
        for (int side = 0; side < 6; side++)
            face(context, output, icons[side], side, minX, minY, minZ, maxX, maxY, maxZ);
    }

    static void face(ModelContext context, AppearanceMesh.Builder output, IIcon icon, int side, double minX,
        double minY, double minZ, double maxX, double maxY, double maxZ) {
        face(context, output, icon, side, 0, minX, minY, minZ, maxX, maxY, maxZ, 0);
    }

    static void face(ModelContext context, AppearanceMesh.Builder output, IIcon icon, int side, int rotation,
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double yOffset) {
        requireIcon(icon);
        float shade = SHADE[side];
        double originX = 0L;
        double originY = (0L) + yOffset;
        double originZ = 0L;
        if (rotation != 0) {
            blockFace(
                output,
                side,
                icon,
                originX,
                originY,
                originZ,
                minX,
                minY,
                minZ,
                maxX,
                maxY,
                maxZ,
                rotation,
                false,
                shade,
                shade,
                shade);
            return;
        }
        boundedFace(
            output,
            side,
            icon,
            originX,
            originY,
            originZ,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ,
            shade,
            shade,
            shade);
    }

    /** 按盒边界映射 UV，反向面的取样区间仍属于本盒。 */
    static void boundedFace(AppearanceMesh.Builder output, int side, IIcon icon, double originX, double originY,
        double originZ, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, float red,
        float green, float blue) {
        requireIcon(icon);
        for (int[] corner : FACE_CORNERS[side]) {
            double x = corner[0] == 0 ? minX : maxX;
            double y = corner[1] == 0 ? minY : maxY;
            double z = corner[2] == 0 ? minZ : maxZ;
            // 非对称小件按自身盒边界翻转取样区间。
            double u = faceU(side, x, z, minX, maxX, minZ, maxZ);
            double v = side < 2 ? z : 1 - y;
            output.vertex(
                (float) (originX + x),
                (float) (originY + y),
                (float) (originZ + z),
                icon.getInterpolatedU(u * 16),
                icon.getInterpolatedV(v * 16),
                red,
                green,
                blue,
                1F);
        }
    }

    /** 整块纹理坐标的旋转面；床、活塞和柱状端面保留各自的翻转语义。 */
    static void blockFace(AppearanceMesh.Builder output, int side, IIcon icon, double originX, double originY,
        double originZ, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, int rotation,
        boolean flip, float red, float green, float blue) {
        requireIcon(icon);
        for (int[] corner : FACE_CORNERS[side]) {
            double x = corner[0] == 0 ? minX : maxX;
            double y = corner[1] == 0 ? minY : maxY;
            double z = corner[2] == 0 ? minZ : maxZ;
            double[] uv = blockFaceUv(side, rotation, x, y, z);
            if (flip && side >= 2) uv[0] = 1.0D - uv[0];
            output.vertex(
                (float) (originX + x),
                (float) (originY + y),
                (float) (originZ + z),
                icon.getInterpolatedU(uv[0] * 16.0D),
                icon.getInterpolatedV(uv[1] * 16.0D),
                red,
                green,
                blue,
                1.0F);
        }
    }

    private static double[] blockFaceUv(int side, int rotation, double x, double y, double z) {
        if (rotation == 1) return quarterTurnUv(side, x, y, z);
        if (rotation == 2) return reverseQuarterTurnUv(side, x, y, z);
        double u;
        switch (side) {
            case 2:
                u = 1.0D - x;
                break;
            case 4:
                u = 1.0D - z;
                break;
            case 5:
                u = z;
                break;
            default:
                u = x;
        }
        double v = side < 2 ? z : 1.0D - y;
        return rotation == 3 ? new double[] { 1.0D - u, 1.0D - v } : new double[] { u, v };
    }

    private static double[] quarterTurnUv(int side, double x, double y, double z) {
        switch (side) {
            case 0:
                return new double[] { 1.0D - z, x };
            case 1:
                return new double[] { z, 1.0D - x };
            case 2:
                return new double[] { y, x };
            case 3:
                return new double[] { 1.0D - y, 1.0D - x };
            case 4:
                return new double[] { 1.0D - y, 1.0D - z };
            default:
                return new double[] { y, z };
        }
    }

    private static double[] reverseQuarterTurnUv(int side, double x, double y, double z) {
        switch (side) {
            case 0:
                return new double[] { z, 1.0D - x };
            case 1:
                return new double[] { 1.0D - z, x };
            case 2:
                return new double[] { 1.0D - y, 1.0D - x };
            case 3:
                return new double[] { y, x };
            case 4:
                return new double[] { y, z };
            default:
                return new double[] { 1.0D - y, z };
        }
    }

    private static double faceU(int side, double x, double z, double minX, double maxX, double minZ, double maxZ) {
        if (side == 2) return minX + maxX - x;
        if (side == 4) return z;
        if (side == 5) return minZ + maxZ - z;
        return x;
    }

    static void quad(ModelContext context, AppearanceMesh.Builder output, IIcon icon, double[][] points,
        boolean bothSides) {
        quad(
            context,
            output,
            icon,
            points,
            new double[][] { { 0, 1 }, { 1, 1 }, { 1, 0 }, { 0, 0 } },
            0xFFFFFF,
            bothSides);
    }

    static void quad(ModelContext context, AppearanceMesh.Builder output, IIcon icon, double[][] points, double[][] uv,
        int rgb, boolean bothSides) {
        requireIcon(icon);
        if (points.length != 4 || uv.length != 4)
            throw new IllegalArgumentException("A ghost face requires four vertices");
        float[] color = color(rgb);
        for (int vertex = 0; vertex < 4; vertex++) vertex(context, output, icon, points, uv, color, vertex);
        if (bothSides)
            for (int vertex = 3; vertex >= 0; vertex--) vertex(context, output, icon, points, uv, color, vertex);
    }

    private static void vertex(ModelContext context, AppearanceMesh.Builder output, IIcon icon, double[][] points,
        double[][] uv, float[] color, int vertex) {
        output.vertex(
            (float) ((0L) + points[vertex][0]),
            (float) ((0L) + points[vertex][1]),
            (float) ((0L) + points[vertex][2]),
            icon.getInterpolatedU(uv[vertex][0] * 16),
            icon.getInterpolatedV(uv[vertex][1] * 16),
            color[0],
            color[1],
            color[2],
            1F);
    }

    static float[] color(int rgb) {
        float r = (rgb >> 16 & 255) / 255F;
        float g = (rgb >> 8 & 255) / 255F;
        float b = (rgb & 255) / 255F;
        if (Minecraft.getMinecraft().gameSettings.anaglyph)
            return new float[] { (r * 30 + g * 59 + b * 11) / 100, (r * 30 + g * 70) / 100, (r * 30 + b * 70) / 100 };
        return new float[] { r, g, b };
    }

    static void rotateY(ModelContext context, AppearanceMesh.Builder output, AppearanceMesh mesh, int quarterTurns) {
        int turns = Math.floorMod(quarterTurns, 4);
        double originX = (0L) + .5;
        double originZ = (0L) + .5;
        for (int vertex = 0; vertex < mesh.getVertexCount(); vertex++) {
            double x = mesh.get(vertex, 0) - originX;
            double z = mesh.get(vertex, 2) - originZ;
            for (int turn = 0; turn < turns; turn++) {
                double oldX = x;
                x = -z;
                z = oldX;
            }
            output.vertex(
                (float) (x + originX),
                mesh.get(vertex, 1),
                (float) (z + originZ),
                mesh.get(vertex, 3),
                mesh.get(vertex, 4),
                mesh.get(vertex, 5),
                mesh.get(vertex, 6),
                mesh.get(vertex, 7),
                mesh.get(vertex, 8));
        }
    }

    static boolean validBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return Double.isFinite(minX) && Double.isFinite(minY)
            && Double.isFinite(minZ)
            && Double.isFinite(maxX)
            && Double.isFinite(maxY)
            && Double.isFinite(maxZ)
            && minX >= 0
            && minY >= 0
            && minZ >= 0
            && maxX <= 1
            && maxY <= 1
            && maxZ <= 1
            && minX < maxX
            && minY < maxY
            && minZ < maxZ;
    }

    private static void requireIcon(IIcon icon) {
        if (icon == null) throw new IllegalArgumentException("Required ghost model texture is unavailable");
    }
}
