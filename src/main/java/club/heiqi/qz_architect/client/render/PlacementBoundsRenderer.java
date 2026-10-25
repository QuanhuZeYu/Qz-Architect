package club.heiqi.qz_architect.client.render;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/**
 * 放置预览的范围标记：淡边线连接亮角标，不铺面、不承载扫描动画。
 * UILib 的 PaintCommand 面向二维 scene；世界深度与相机坐标沿用 Architect 的渲染入口。
 */
@SideOnly(Side.CLIENT)
public final class PlacementBoundsRenderer {

    // 只对显示几何外扩，避开与方块表面的共面竞争；放置、裁剪与扫描仍使用原始 bounds。
    private static final double SURFACE_OFFSET = 0.002D;
    private static final double MAX_CORNER_LENGTH = 0.5D;
    private static final float EDGE_ALPHA = 0.32F;
    private static final float CORNER_ALPHA = 0.95F;

    private PlacementBoundsRenderer() {}

    /** 在 ghost 深度写入之后调用；固定管线降级与正常 shader 路径共用此范围框。 */
    public static void render(
        RegionBounds bounds,
        double renderX,
        double renderY,
        double renderZ,
        float red,
        float green,
        float blue,
        float lineWidth) {
        double minX = bounds.minX() - renderX - SURFACE_OFFSET;
        double minY = bounds.minY() - renderY - SURFACE_OFFSET;
        double minZ = bounds.minZ() - renderZ - SURFACE_OFFSET;
        double maxX = bounds.maxX() + 1.0D - renderX + SURFACE_OFFSET;
        double maxY = bounds.maxY() + 1.0D - renderY + SURFACE_OFFSET;
        double maxZ = bounds.maxZ() + 1.0D - renderZ + SURFACE_OFFSET;

        renderRelativeBox(minX, minY, minZ, maxX, maxY, maxZ, red, green, blue, true, false, lineWidth);
    }

    /** 通用世界框的 max 是包含末格的方块坐标；单格必须传 min == max。 */
    public static void renderBox(
        int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
        double renderX, double renderY, double renderZ,
        float red, float green, float blue, boolean fill, float lineWidth) {
        renderRelativeBox(minX - renderX - SURFACE_OFFSET, minY - renderY - SURFACE_OFFSET,
            minZ - renderZ - SURFACE_OFFSET, maxX + 1.0D - renderX + SURFACE_OFFSET,
            maxY + 1.0D - renderY + SURFACE_OFFSET, maxZ + 1.0D - renderZ + SURFACE_OFFSET,
            red, green, blue, false, fill, lineWidth);
    }

    private static void renderRelativeBox(
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
        float red, float green, float blue, boolean corners, boolean fill, float lineWidth) {
        boolean supportsPrograms = GLContext.getCapabilities().OpenGL20;
        int previousProgram = supportsPrograms ? GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) : 0;
        int previousTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            // program 不在 attrib 栈内；也必须隔离 lightmap，避免线条被上一个 pass 的纹理染色。
            if (supportsPrograms) GL20.glUseProgram(0);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
            GL11.glDisable(GL11.GL_LINE_STIPPLE);
            GL11.glDisable(GL11.GL_LINE_SMOOTH);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDepthMask(false);
            GL11.glColorMask(true, true, true, true);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glLineWidth(lineWidth);

            if (fill) {
                GL11.glColor4f(red, green, blue, 0.10F);
                drawFaces(minX, minY, minZ, maxX, maxY, maxZ);
            }
            if (corners) {
                GL11.glColor4f(red, green, blue, EDGE_ALPHA);
                drawEdges(minX, minY, minZ, maxX, maxY, maxZ, false, false);
                GL11.glColor4f(red, green, blue, CORNER_ALPHA);
                drawEdges(minX, minY, minZ, maxX, maxY, maxZ, true, false);
            } else {
                GL11.glColor4f(red, green, blue, 0.90F);
                drawEdges(minX, minY, minZ, maxX, maxY, maxZ, false, true);
            }
        } finally {
            try {
                if (supportsPrograms) GL20.glUseProgram(previousProgram);
            } finally {
                try {
                    GL13.glActiveTexture(previousTexture);
                } finally {
                    GL11.glPopAttrib();
                }
            }
        }
    }

    private static void drawFaces(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        GL11.glBegin(GL11.GL_QUADS);
        try {
            quad(minX, minY, minZ, maxX, minY, minZ, maxX, minY, maxZ, minX, minY, maxZ);
            quad(minX, maxY, minZ, minX, maxY, maxZ, maxX, maxY, maxZ, maxX, maxY, minZ);
            quad(minX, minY, minZ, minX, maxY, minZ, maxX, maxY, minZ, maxX, minY, minZ);
            quad(minX, minY, maxZ, maxX, minY, maxZ, maxX, maxY, maxZ, minX, maxY, maxZ);
            quad(minX, minY, minZ, minX, minY, maxZ, minX, maxY, maxZ, minX, maxY, minZ);
            quad(maxX, minY, minZ, maxX, maxY, minZ, maxX, maxY, maxZ, maxX, minY, maxZ);
        } finally {
            GL11.glEnd();
        }
    }

    private static void quad(
        double x0, double y0, double z0, double x1, double y1, double z1,
        double x2, double y2, double z2, double x3, double y3, double z3) {
        GL11.glVertex3d(x0, y0, z0);
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
        GL11.glVertex3d(x3, y3, z3);
    }

    private static void drawEdges(
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ,
        boolean corners, boolean whole) {
        GL11.glBegin(GL11.GL_LINES);
        try {
            for (int xSide = 0; xSide < 2; xSide++) {
                double x = xSide == 0 ? minX : maxX;
                for (int ySide = 0; ySide < 2; ySide++) {
                    double y = ySide == 0 ? minY : maxY;
                    for (int zSide = 0; zSide < 2; zSide++) {
                        double z = zSide == 0 ? minZ : maxZ;
                        if (xSide == 0) drawEdge(x, y, z, maxX, y, z, corners, whole);
                        if (ySide == 0) drawEdge(x, y, z, x, maxY, z, corners, whole);
                        if (zSide == 0) drawEdge(x, y, z, x, y, maxZ, corners, whole);
                    }
                }
            }
        } finally {
            GL11.glEnd();
        }
    }

    private static void drawEdge(
        double x0, double y0, double z0,
        double x1, double y1, double z1,
        boolean corners, boolean whole) {
        if (whole) {
            GL11.glVertex3d(x0, y0, z0);
            GL11.glVertex3d(x1, y1, z1);
            return;
        }
        // 每条边只沿一个轴正向延伸；两端各占至多四分之一，短边仍留出清晰的中段。
        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;
        double fraction = Math.min(0.25D, MAX_CORNER_LENGTH / (dx + dy + dz));
        double ax = x0 + dx * fraction;
        double ay = y0 + dy * fraction;
        double az = z0 + dz * fraction;
        double bx = x1 - dx * fraction;
        double by = y1 - dy * fraction;
        double bz = z1 - dz * fraction;
        // 中段与角标分段提交，避免先画整条边再叠角标带来的重复混色。
        if (corners) {
            GL11.glVertex3d(x0, y0, z0);
            GL11.glVertex3d(ax, ay, az);
            GL11.glVertex3d(bx, by, bz);
            GL11.glVertex3d(x1, y1, z1);
        } else {
            GL11.glVertex3d(ax, ay, az);
            GL11.glVertex3d(bx, by, bz);
        }
    }
}
