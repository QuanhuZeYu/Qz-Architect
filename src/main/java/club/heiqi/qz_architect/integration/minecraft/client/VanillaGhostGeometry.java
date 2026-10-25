package club.heiqi.qz_architect.integration.minecraft.client;

import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import club.heiqi.qz_architect.blueprint.ghost.GhostModelContext;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.block.Block;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.util.IIcon;

/** 原版模型贡献者共用的四边形构造；坐标只在此处移入当前 16³ cell。 */
@SideOnly(Side.CLIENT)
final class VanillaGhostGeometry {
    private static final float[] SHADE = { .5F, 1F, .8F, .8F, .6F, .6F };
    private static final int[][][] FACE_CORNERS = {
        { { 0, 0, 1 }, { 0, 0, 0 }, { 1, 0, 0 }, { 1, 0, 1 } },
        { { 1, 1, 1 }, { 1, 1, 0 }, { 0, 1, 0 }, { 0, 1, 1 } },
        { { 0, 1, 0 }, { 1, 1, 0 }, { 1, 0, 0 }, { 0, 0, 0 } },
        { { 0, 1, 1 }, { 0, 0, 1 }, { 1, 0, 1 }, { 1, 1, 1 } },
        { { 0, 1, 1 }, { 0, 1, 0 }, { 0, 0, 0 }, { 0, 0, 1 } },
        { { 1, 0, 1 }, { 1, 0, 0 }, { 1, 1, 0 }, { 1, 1, 1 } }
    };
    private VanillaGhostGeometry() { }

    static void box(GhostModelContext context, GhostMesh.Builder output, Block block, int metadata,
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        IIcon[] icons = new IIcon[6];
        for (int side = 0; side < icons.length; side++) icons[side] = block.getIcon(side, metadata);
        box(context, output, icons, minX, minY, minZ, maxX, maxY, maxZ);
    }

    static void box(GhostModelContext context, GhostMesh.Builder output, IIcon icon,
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        for (int side = 0; side < 6; side++) face(context, output, icon, side, minX, minY, minZ, maxX, maxY, maxZ);
    }

    static void box(GhostModelContext context, GhostMesh.Builder output, IIcon[] icons,
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (icons == null || icons.length != 6) throw new IllegalArgumentException("A ghost box requires six face icons");
        for (int side = 0; side < 6; side++) face(context, output, icons[side], side, minX, minY, minZ, maxX, maxY, maxZ);
    }

    static void face(GhostModelContext context, GhostMesh.Builder output, IIcon icon, int side,
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        face(context, output, icon, side, 0, minX, minY, minZ, maxX, maxY, maxZ, 0);
    }

    static void face(GhostModelContext context, GhostMesh.Builder output, IIcon icon, int side, int rotation,
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double yOffset) {
        requireIcon(icon);
        float shade = SHADE[side];
        double originX = context.getLocalX() & 15L;
        double originY = (context.getLocalY() & 15L) + yOffset;
        double originZ = context.getLocalZ() & 15L;
        if (rotation != 0) {
            VanillaMechanicalGhostModels.appendFace(output, side, icon, originX, originY, originZ,
                minX, minY, minZ, maxX, maxY, maxZ, rotation, false, shade, shade, shade);
            return;
        }
        for (int[] corner : FACE_CORNERS[side]) {
            double x = corner[0] == 0 ? minX : maxX;
            double y = corner[1] == 0 ? minY : maxY;
            double z = corner[2] == 0 ? minZ : maxZ;
            // 反向面的贴图区间仍属于本 cuboid；非对称小件不能一律用 1-u 翻转。
            double u = faceU(side, x, z, minX, maxX, minZ, maxZ);
            double v = side < 2 ? z : 1 - y;
            output.vertex((float) (originX + x), (float) (originY + y), (float) (originZ + z),
                icon.getInterpolatedU(u * 16), icon.getInterpolatedV(v * 16), shade, shade, shade, 1F);
        }
    }

    private static double faceU(int side, double x, double z, double minX, double maxX, double minZ, double maxZ) {
        if (side == 2) return minX + maxX - x;
        if (side == 4) return z;
        if (side == 5) return minZ + maxZ - z;
        return x;
    }

    static void quad(GhostModelContext context, GhostMesh.Builder output, IIcon icon,
        double[][] points, boolean bothSides) {
        quad(context, output, icon, points, new double[][] { { 0, 1 }, { 1, 1 }, { 1, 0 }, { 0, 0 } },
            0xFFFFFF, bothSides);
    }

    static void quad(GhostModelContext context, GhostMesh.Builder output, IIcon icon,
        double[][] points, double[][] uv, int rgb, boolean bothSides) {
        requireIcon(icon);
        if (points.length != 4 || uv.length != 4) throw new IllegalArgumentException("A ghost face requires four vertices");
        float[] color = color(rgb);
        for (int vertex = 0; vertex < 4; vertex++) vertex(context, output, icon, points, uv, color, vertex);
        if (bothSides) for (int vertex = 3; vertex >= 0; vertex--) vertex(context, output, icon, points, uv, color, vertex);
    }

    private static void vertex(GhostModelContext context, GhostMesh.Builder output, IIcon icon,
        double[][] points, double[][] uv, float[] color, int vertex) {
        output.vertex((float) ((context.getLocalX() & 15L) + points[vertex][0]),
            (float) ((context.getLocalY() & 15L) + points[vertex][1]),
            (float) ((context.getLocalZ() & 15L) + points[vertex][2]),
            icon.getInterpolatedU(uv[vertex][0] * 16), icon.getInterpolatedV(uv[vertex][1] * 16),
            color[0], color[1], color[2], 1F);
    }

    private static float[] color(int rgb) {
        float r = (rgb >> 16 & 255) / 255F;
        float g = (rgb >> 8 & 255) / 255F;
        float b = (rgb & 255) / 255F;
        if (EntityRenderer.anaglyphEnable) return new float[] { (r * 30 + g * 59 + b * 11) / 100,
            (r * 30 + g * 70) / 100, (r * 30 + b * 70) / 100 };
        return new float[] { r, g, b };
    }

    static void rotateY(GhostModelContext context, GhostMesh.Builder output, GhostMesh mesh, int quarterTurns) {
        int turns = Math.floorMod(quarterTurns, 4);
        double originX = (context.getLocalX() & 15L) + .5;
        double originZ = (context.getLocalZ() & 15L) + .5;
        for (int vertex = 0; vertex < mesh.getVertexCount(); vertex++) {
            double x = mesh.get(vertex, 0) - originX;
            double z = mesh.get(vertex, 2) - originZ;
            for (int turn = 0; turn < turns; turn++) {
                double oldX = x;
                x = -z;
                z = oldX;
            }
            output.vertex((float) (x + originX), mesh.get(vertex, 1), (float) (z + originZ),
                mesh.get(vertex, 3), mesh.get(vertex, 4), mesh.get(vertex, 5), mesh.get(vertex, 6),
                mesh.get(vertex, 7), mesh.get(vertex, 8));
        }
    }

    private static void requireIcon(IIcon icon) {
        if (icon == null) throw new IllegalArgumentException("Required ghost model texture is unavailable");
    }
}
