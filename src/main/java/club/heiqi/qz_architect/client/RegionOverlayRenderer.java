package club.heiqi.qz_architect.client;

import java.nio.DoubleBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;

/** 框选与实例共用的空间体积绘制：半透明面、带暗描边的轮廓和遮挡虚线。 */
final class RegionOverlayRenderer implements Runnable {

    private final Geometry[] geometry;
    private double minX, minY, minZ, cx, cy, cz;
    private float scale;

    RegionOverlayRenderer(Geometry... geometry) {
        this.geometry = geometry;
    }

    void origin(double x, double y, double z) {
        minX = x;
        minY = y;
        minZ = z;
    }

    static void face(Vertices target, int axis, double fixed, double a, double b, double ea, double eb) {
        point(target, axis, fixed, a, b);
        point(target, axis, fixed, ea, b);
        point(target, axis, fixed, ea, eb);
        point(target, axis, fixed, a, eb);
    }

    static void point(Vertices target, int axis, double fixed, double a, double b) {
        if (axis == 0) target.put(fixed, a, b);
        else if (axis == 1) target.put(a, fixed, b);
        else target.put(a, b, fixed);
    }

    static void edges(Vertices target, double x, double y, double z, double ex, double ey, double ez) {
        for (int axis = 0; axis < 3; axis++) for (int bits = 0; bits < 4; bits++) for (int end = 0; end < 2; end++) {
            double px = (axis == 0 ? end : bits & 1) == 0 ? x : ex;
            double py = (axis == 1 ? end : axis == 0 ? bits & 1 : (bits >> 1) & 1) == 0 ? y : ey;
            double pz = (axis == 2 ? end : (bits >> 1) & 1) == 0 ? z : ez;
            target.put(px, py, pz);
        }
    }

    void camera(double x, double y, double z, float widthScale) {
        cx = x;
        cy = y;
        cz = z;
        scale = widthScale;
    }

    /** 由 PreviewBackend.StateScope 包裹；client array 与矩阵也在自身作用域恢复。 */
    @Override
    public void run() {
        int binding = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING),
            texture = GL11.glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_LINE_SMOOTH);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL14.glBlendFuncSeparate(
                GL11.GL_SRC_ALPHA,
                GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE,
                GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glTranslated(minX - cx, minY - cy, minZ - cz);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            int units = GL11.glGetInteger(GL13.GL_MAX_TEXTURE_UNITS);
            for (int unit = 0; unit < units; unit++) {
                GL13.glClientActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            }
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
            GL11.glDisableClientState(GL11.GL_INDEX_ARRAY);
            GL11.glDisableClientState(GL11.GL_EDGE_FLAG_ARRAY);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_LINE);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDisable(GL11.GL_LINE_STIPPLE);
            for (Geometry part : geometry) {
                part.style.color(part.style.fillAlpha);
                part.fill.draw(GL11.GL_QUADS);
            }
            // 遮挡填面归实例样式，绘制保留深度测试并关闭深度写入；框选沿用零遮挡面透明度。
            GL11.glDepthFunc(GL11.GL_GREATER);
            for (Geometry part : geometry) if (part.style.hiddenFillAlpha > 0) {
                part.style.color(part.style.hiddenFillAlpha);
                part.fill.draw(GL11.GL_QUADS);
            }
            for (Geometry part : geometry) {
                GL11.glDepthFunc(GL11.GL_GREATER);
                GL11.glEnable(GL11.GL_LINE_STIPPLE);
                GL11.glLineStipple(Math.max(1, Math.round(scale)), part.style.hiddenPattern);
                GL11.glLineWidth(2.5f * scale);
                GL11.glColor4f(.025f, .03f, .035f, .5f);
                part.edges.draw(GL11.GL_LINES);
                GL11.glLineWidth(1.2f * scale);
                part.style.color(.6f);
                part.edges.draw(GL11.GL_LINES);
                GL11.glDepthFunc(GL11.GL_LEQUAL);
                lineStyle(part.style);
                GL11.glLineWidth(3.5f * scale);
                GL11.glColor4f(.025f, .03f, .035f, .9f);
                part.edges.draw(GL11.GL_LINES);
                GL11.glLineWidth(1.8f * scale);
                part.style.color(.95f);
                part.edges.draw(GL11.GL_LINES);
                GL11.glLineWidth(scale);
                part.style.color(.4f);
                part.grid.draw(GL11.GL_LINES);
            }
        } finally {
            try {
                GL11.glPopMatrix();
            } finally {
                try {
                    GL11.glPopClientAttrib();
                } finally {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, binding);
                    GL13.glClientActiveTexture(texture);
                }
            }
        }
    }

    private void lineStyle(Style style) {
        if (style.pattern == (short) 0xFFFF) GL11.glDisable(GL11.GL_LINE_STIPPLE);
        else {
            GL11.glEnable(GL11.GL_LINE_STIPPLE);
            GL11.glLineStipple(Math.max(1, Math.round(scale)), style.pattern);
        }
    }

    static final class Style {

        final float red, green, blue, fillAlpha, hiddenFillAlpha;
        final short pattern, hiddenPattern;

        Style(float red, float green, float blue, float fillAlpha, short pattern) {
            this(red, green, blue, fillAlpha, 0, pattern);
        }

        Style(float red, float green, float blue, float fillAlpha, float hiddenFillAlpha, short pattern) {
            this.red = red;
            this.green = green;
            this.blue = blue;
            this.fillAlpha = fillAlpha;
            this.hiddenFillAlpha = hiddenFillAlpha;
            this.pattern = pattern;
            hiddenPattern = pattern == (short) 0xFFFF ? (short) 0x00FF
                : pattern == (short) 0x1111 ? (short) 0x0101 : (short) 0x0303;
        }

        void color(float alpha) {
            GL11.glColor4f(red, green, blue, alpha);
        }
    }

    static final class Geometry {

        final Style style;
        final Vertices fill = new Vertices(), edges = new Vertices(), grid = new Vertices();

        Geometry(Style style) {
            this.style = style;
        }

        void box(double sx, double sy, double sz) {
            clear(true);
            edges(edges, -.002, -.002, -.002, sx + .002, sy + .002, sz + .002);
            face(fill, 0, 0, 0, 0, sy, sz);
            face(fill, 0, sx, 0, 0, sy, sz);
            face(fill, 1, 0, 0, 0, sx, sz);
            face(fill, 1, sy, 0, 0, sx, sz);
            face(fill, 2, 0, 0, 0, sx, sy);
            face(fill, 2, sz, 0, 0, sx, sy);
            finish(true);
        }

        /** 六面格网按轴稀疏化，每面每方向最多 15 条内部线。 */
        void surfaceGrid(double sx, double sy, double sz) {
            grid.clear();
            gridFaces(0, sx, sy, sz);
            gridFaces(1, sy, sx, sz);
            gridFaces(2, sz, sx, sy);
            grid.finish();
        }

        private void gridFaces(int axis, double extent, double a, double b) {
            // 间距从四格起按二次幂放大；格网随变换或尺寸失效重建，相机移动复用缓存。
            double stepA = gridStep(a), stepB = gridStep(b);
            for (int side = 0; side < 2; side++) {
                double fixed = side == 0 ? -.002 : extent + .002;
                for (int i = 1; i < 16; i++) {
                    double position = i * stepA;
                    if (position >= a) break;
                    point(grid, axis, fixed, position, 0);
                    point(grid, axis, fixed, position, b);
                }
                for (int i = 1; i < 16; i++) {
                    double position = i * stepB;
                    if (position >= b) break;
                    point(grid, axis, fixed, 0, position);
                    point(grid, axis, fixed, a, position);
                }
            }
        }

        private static double gridStep(double extent) {
            double step = 4;
            while (step < extent / 16) step *= 2;
            return step;
        }

        void clear(boolean volumes) {
            if (volumes) {
                fill.clear();
                edges.clear();
            }
            grid.clear();
        }

        void finish(boolean volumes) {
            if (volumes) {
                fill.finish();
                edges.finish();
            }
            grid.finish();
        }
    }

    /** 准备阶段复用 CPU 存储，容量增长时扩容；世界 render 直接读取已完成缓冲。 */
    static final class Vertices {

        private DoubleBuffer data = BufferUtils.createDoubleBuffer(256);

        void clear() {
            data.clear();
        }

        void put(double x, double y, double z) {
            if (data.remaining() < 3) {
                DoubleBuffer grown = BufferUtils.createDoubleBuffer(data.capacity() * 2);
                data.flip();
                grown.put(data);
                data = grown;
            }
            data.put(x)
                .put(y)
                .put(z);
        }

        void finish() {
            data.flip();
        }

        void draw(int mode) {
            if (data.hasRemaining()) {
                GL11.glVertexPointer(3, 0, data);
                GL11.glDrawArrays(mode, 0, data.remaining() / 3);
            }
        }
    }
}
