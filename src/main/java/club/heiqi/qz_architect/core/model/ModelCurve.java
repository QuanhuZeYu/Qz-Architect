package club.heiqi.qz_architect.core.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 路面和预览共用落格结果；采样沿落格前的折线量弧长，按连续切线侧偏和定向。 */
public final class ModelCurve {
    public enum Form { POLYLINE, SMOOTH, ARC }

    static final int MAX_VERTICES = RoadFootprint.MAX_POINTS * 64 + 1;

    static final class Vertex {
        final double x, y, z, tx, tz;

        Vertex(double x, double y, double z, double tx, double tz) {
            if (!(x >= Integer.MIN_VALUE && x <= Integer.MAX_VALUE
                && y >= Integer.MIN_VALUE && y <= Integer.MAX_VALUE
                && z >= Integer.MIN_VALUE && z <= Integer.MAX_VALUE)) {
                throw new IllegalArgumentException("路径坐标超出范围");
            }
            this.x = x;
            this.y = y;
            this.z = z;
            double length = Math.hypot(tx, tz);
            this.tx = length == 0 ? 0 : tx / length;
            this.tz = length == 0 ? 0 : tz / length;
        }

        boolean same(Vertex other) {
            return x == other.x && y == other.y && z == other.z;
        }
    }

    final List<Vertex> vertices;
    final boolean closed;
    private final boolean arc;

    private ModelCurve(List<Vertex> vertices) {
        this(vertices, false);
    }

    private ModelCurve(List<Vertex> vertices, boolean arc) {
        this.arc = arc;
        this.vertices = Collections.unmodifiableList(vertices);
        int last = vertices.size() - 1;
        closed = last >= 2 && vertices.get(0).same(vertices.get(last));
    }

    public boolean isArc() {
        return arc;
    }

    public static ModelCurve route(List<long[]> points, int form, boolean closed) {
        if (form < 0 || form >= Form.values().length) throw new IllegalArgumentException("路径形式无效");
        if (points.size() > RoadFootprint.MAX_POINTS) throw new IllegalArgumentException("路径控制点过多");
        ModelCurve controls = polyline(points, closed);
        if (form == Form.ARC.ordinal()) return controls.arc();
        if (points.size() < 2) throw new IllegalArgumentException("请在世界中布设路径");
        return form == Form.SMOOTH.ordinal() ? controls.interpolate(0) : controls;
    }

    static ModelCurve polyline(List<long[]> points, boolean close) {
        List<Vertex> result = new ArrayList<>(points.size() + 1);
        for (long[] p : points) {
            if (p == null || p.length < 3) throw new IllegalArgumentException("路径点缺少坐标");
            result.add(new Vertex(p[0], p[1], p[2], 0, 0));
        }
        if (close && result.size() >= 3 && !result.get(0).same(result.get(result.size() - 1))) {
            result.add(result.get(0));
        }
        return new ModelCurve(result);
    }

    public List<long[]> grid() {
        List<long[]> result = new ArrayList<>();
        long[] previous = null;
        for (Vertex v : vertices) {
            long[] point = { Math.round(v.x), Math.round(v.y), Math.round(v.z) };
            if (!Arrays.equals(previous, point)) result.add(point);
            previous = point;
        }
        return result;
    }

    ModelCurve smooth(int steps) {
        if (steps < 1 || steps > 64) throw new IllegalArgumentException("曲线分段应为 1 到 64");
        return interpolate(steps);
    }

    // Catmull–Rom 逐段经过控制点，闭合时跨接缝取邻点。独立平滑节点沿用手动分段。
    private ModelCurve interpolate(int steps) {
        if (steps == 1 || vertices.size() < 3) return this;
        List<Vertex> result = new ArrayList<>();
        int last = vertices.size() - 1;
        for (int i = 1; i <= last; i++) {
            Vertex a = vertices.get(i > 1 ? i - 2 : closed ? last - 1 : 0);
            Vertex b = vertices.get(i - 1);
            Vertex c = vertices.get(i);
            Vertex d = vertices.get(i < last ? i + 1 : closed ? 1 : last);
            double length = Math.hypot(Math.hypot(c.x - b.x, c.z - b.z), c.y - b.y);
            int count = steps == 0 ? Math.max(8, Math.min(64, (int) Math.ceil(length * 2))) : steps;
            if (result.size() + count >= MAX_VERTICES) throw new IllegalArgumentException("曲线过密，请减少分段");
            for (int j = 0; j < count; j++) {
                double t = (double) j / count;
                result.add(new Vertex(value(a.x, b.x, c.x, d.x, t), value(a.y, b.y, c.y, d.y, t),
                    value(a.z, b.z, c.z, d.z, t), tangent(a.x, b.x, c.x, d.x, t), tangent(a.z, b.z, c.z, d.z, t)));
            }
        }
        Vertex end = vertices.get(last);
        Vertex previous = vertices.get(last - 1);
        result.add(closed ? result.get(0) : new Vertex(end.x, end.y, end.z, end.x - previous.x, end.z - previous.z));
        return new ModelCurve(result);
    }

    private static double value(double a, double b, double c, double d, double t) {
        double u = 2 * a - 5 * b + 4 * c - d;
        double v = -a + 3 * b - 3 * c + d;
        return b + 0.5 * t * (c - a + t * (u + t * v));
    }

    private static double tangent(double a, double b, double c, double d, double t) {
        double u = 2 * a - 5 * b + 4 * c - d;
        double v = -a + 3 * b - 3 * c + d;
        return c - a + t * (2 * u + 3 * t * v);
    }

    private ModelCurve arc() {
        if (closed && vertices.size() == 3) throw new IllegalArgumentException("圆弧的起点和终点不能重合");
        if (vertices.size() != (closed ? 4 : 3)) {
            throw new IllegalArgumentException("圆弧需要三个点：起点、经过点、终点");
        }
        Vertex a = vertices.get(0);
        Vertex b = vertices.get(1);
        Vertex c = vertices.get(2);
        // 三点约束俯视圆弧；每个弧段按转角插值高度，闭合时最后一段回到首点高度。
        // 相对起点求圆心，避免大世界坐标平方相减。三点顺序决定走大弧还是小弧。
        double bx = b.x - a.x, bz = b.z - a.z;
        double cx = c.x - a.x, cz = c.z - a.z;
        double maxChord = 4 * RoadFootprint.MAX_SPAN;
        if (Math.hypot(bx, bz) > maxChord || Math.hypot(cx - bx, cz - bz) > maxChord) {
            throw new IllegalArgumentException("圆弧过长");
        }
        double cross = bx * cz - bz * cx;
        if (cross == 0) throw new IllegalArgumentException("圆弧的三个点不能重合或共线");
        double bb = bx * bx + bz * bz;
        double cc = cx * cx + cz * cz;
        double ox = (bb * cz - cc * bz) / (2 * cross);
        double oz = (cc * bx - bb * cx) / (2 * cross);
        double radius = Math.hypot(ox, oz);
        if (radius > (double) RoadFootprint.MAX_SPAN * RoadFootprint.MAX_SPAN) {
            throw new IllegalArgumentException("圆弧半径过大，请调整经过点");
        }
        List<Vertex> result = new ArrayList<>();
        double sign = Math.signum(cross);
        double centerX = a.x + ox, centerZ = a.z + oz;
        for (int i = 1; i < vertices.size(); i++) {
            Vertex p = vertices.get(i - 1);
            Vertex q = vertices.get(i);
            double from = StrictMath.atan2(p.z - centerZ, p.x - centerX);
            double to = StrictMath.atan2(q.z - centerZ, q.x - centerX);
            double sweep = sign * (to - from);
            if (sweep <= 0) sweep += 2 * Math.PI;
            if (sweep * radius > maxChord) throw new IllegalArgumentException("圆弧过长");
            // 分开细分两段弧，保留精确经过点；弦高控制在 1/64 格以内。
            int count = (int) Math.ceil(sweep * Math.max(16, Math.sqrt(8 * radius)));
            if (result.size() + count >= MAX_VERTICES) throw new IllegalArgumentException("圆弧分段过多");
            result.add(new Vertex(p.x, p.y, p.z, sign * (centerZ - p.z), sign * (p.x - centerX)));
            for (int j = 1; j < count; j++) {
                double angle = from + sign * sweep * j / count;
                double x = radius * StrictMath.cos(angle), z = radius * StrictMath.sin(angle);
                double y = p.y + (q.y - p.y) * j / count;
                result.add(new Vertex(centerX + x, y, centerZ + z, -sign * z, sign * x));
            }
        }
        result.add(closed ? result.get(0) : new Vertex(c.x, c.y, c.z, sign * (centerZ - c.z), sign * (c.x - centerX)));
        return new ModelCurve(result, true);
    }
}
