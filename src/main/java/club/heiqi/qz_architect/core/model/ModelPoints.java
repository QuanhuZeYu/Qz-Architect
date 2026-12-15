package club.heiqi.qz_architect.core.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import club.heiqi.qz_architect.core.model.ModelCurve.Vertex;

/** 保留生成顺序和重复点。路径采样额外记录水平切线的最近四向，筛选或平移不重新推断方向。 */
public final class ModelPoints {

    public static final int MAX_POINTS = 65_536;

    private int[] coordinates;
    private byte[] tangents;
    private int size;

    private ModelPoints(int capacity) {
        if (capacity < 0 || capacity > MAX_POINTS) {
            throw new IllegalArgumentException("点数超出范围");
        }
        coordinates = new int[capacity * 3];
    }

    public int size() {
        return size;
    }

    public int x(int index) {
        return coordinates[offset(index)];
    }

    public int y(int index) {
        return coordinates[offset(index) + 1];
    }

    public int z(int index) {
        return coordinates[offset(index) + 2];
    }

    private int offset(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("点序号越界");
        }
        return index * 3;
    }

    byte turns(int index) {
        return tangents == null ? 0 : tangents[index];
    }

    private void add(int x, int y, int z) {
        add(x, y, z, (byte) 0);
    }

    private void add(int x, int y, int z, byte direction) {
        if (size == MAX_POINTS) {
            throw new IllegalArgumentException("点集超过上限：" + MAX_POINTS);
        }
        int offset = size * 3;
        if (offset == coordinates.length) {
            coordinates = Arrays.copyOf(coordinates, Math.min(MAX_POINTS * 3, Math.max(3, offset * 2)));
            if (tangents != null) tangents = Arrays.copyOf(tangents, coordinates.length / 3);
        }
        if (direction != 0) {
            if (tangents == null) tangents = new byte[coordinates.length / 3];
            tangents[size] = direction;
        }
        coordinates[offset] = x;
        coordinates[offset + 1] = y;
        coordinates[offset + 2] = z;
        size++;
    }

    /** 直接消费现场相对坐标，不经曲线插值、采样或去重。 */
    static ModelPoints site(List<long[]> points) {
        if (points.isEmpty()) throw new IllegalArgumentException("请在世界中布设点位");
        ModelPoints result = new ModelPoints(points.size());
        for (long[] p : points) {
            result.add(Math.toIntExact(p[0]), Math.toIntExact(p[1]), Math.toIntExact(p[2]));
        }
        return result;
    }

    public static ModelPoints grid(int nx, int nz, int stepX, int stepZ) {
        if (nx < 1 || nz < 1 || (long) nx * nz > MAX_POINTS) {
            throw new IllegalArgumentException("网格点数应在 1 到 " + MAX_POINTS + " 之间");
        }
        ModelPoints result = new ModelPoints(nx * nz);
        for (int z = 0; z < nz; z++) {
            for (int x = 0; x < nx; x++) {
                result.add(Math.multiplyExact(x, stepX), 0, Math.multiplyExact(z, stepZ));
            }
        }
        return result;
    }

    /** 从正 X 轴起，沿世界 Y 轴右手正向分布；取整后仍保留原点序。 */
    public static ModelPoints ring(int radius, int count) {
        if (radius < 0) {
            throw new IllegalArgumentException("圆环半径不能为负数");
        }
        ModelPoints result = new ModelPoints(count);
        for (int i = 0; i < count; i++) {
            double angle = i * 2.0 * Math.PI / count;
            int x = Geometry.integer(radius * StrictMath.cos(angle));
            int z = Geometry.integer(-radius * StrictMath.sin(angle));
            result.add(x, 0, z);
        }
        return result;
    }

    /** 只记录部分洗牌中被替换的下标。即使抽满整个区域也恰好抽 count 次。 */
    public static ModelPoints scatter(int width, int depth, int count, int seed) {
        long remaining = (long) width * depth;
        if (width <= 0 || depth <= 0 || count > remaining) {
            throw new IllegalArgumentException("散布区域不足或尺寸无效");
        }
        ModelPoints result = new ModelPoints(count);
        SplittableRandom random = new SplittableRandom(seed);
        Map<Long, Long> swaps = new HashMap<>();
        for (int i = 0; i < count; i++) {
            long pick = random.nextLong(remaining);
            long cell = swaps.getOrDefault(pick, pick);
            result.add((int) (cell % width), 0, (int) (cell / width));
            remaining--;
            if (pick != remaining) {
                swaps.put(pick, swaps.getOrDefault(remaining, remaining));
            }
            swaps.remove(remaining);
        }
        return result;
    }

    public ModelPoints offset(ModelField dx, ModelField dy, ModelField dz) {
        ModelPoints result = new ModelPoints(size);
        for (int i = 0; i < size; i++) {
            int x = x(i);
            int y = y(i);
            int z = z(i);
            result.add(Math.addExact(x, Geometry.integer(dx.value(x, y, z, i))),
                Math.addExact(y, Geometry.integer(dy.value(x, y, z, i))),
                Math.addExact(z, Geometry.integer(dz.value(x, y, z, i))), turns(i));
        }
        return result;
    }

    /** 选择字段用输入序号；下游读取筛选后连续的新序号。 */
    public ModelPoints filter(ModelField selection) {
        ModelPoints result = new ModelPoints(Math.min(16, size));
        for (int i = 0; i < size; i++) {
            int x = x(i);
            int y = y(i);
            int z = z(i);
            if (selection.value(x, y, z, i) != 0) {
                result.add(x, y, z, turns(i));
            }
        }
        return result;
    }

    public static ModelPoints path(List<long[]> points, int spacing, int side) {
        return path(points, spacing, side, 1);
    }

    /** 开路保留原有入段偏移和末端余量；闭环按整圈等分，首点只采一次。 */
    public static ModelPoints path(List<long[]> points, int spacing, int side, int period) {
        if (points.size() > MAX_POINTS) throw new IllegalArgumentException("路径点数过多");
        return path(ModelCurve.polyline(points, false), spacing, side, period);
    }

    static ModelPoints path(ModelCurve curve, int spacing, int side, int period) {
        if (spacing < 1) throw new IllegalArgumentException("路径采样间距须为正整数");
        if (period < 1 || period > MAX_POINTS) {
            throw new IllegalArgumentException("采样周期应在 1 到 " + MAX_POINTS + " 之间");
        }
        if (curve.closed) return loop(curve.vertices, spacing, side, period);
        ModelPoints result = new ModelPoints(16);
        Vertex previous = null;
        double next = 0;
        for (Vertex point : curve.vertices) {
            if (previous != null) {
                next = result.segment(previous, point, next, spacing, side);
            }
            previous = point;
        }
        if (previous != null && result.size == 0) {
            result.add(Geometry.integer(previous.x), Geometry.integer(previous.y), Geometry.integer(previous.z));
        }
        return result;
    }

    private static ModelPoints loop(List<Vertex> points, int spacing, int side, int period) {
        List<Leg> legs = new ArrayList<>(points.size() - 1);
        double perimeter = 0;
        Vertex start = points.get(0);
        for (Vertex end : points) {
            if (start.same(end)) continue;
            Leg leg = new Leg(start, end, perimeter);
            legs.add(leg);
            perimeter += leg.length;
            start = end;
        }
        if (legs.isEmpty()) {
            ModelPoints result = new ModelPoints(1);
            result.add(Geometry.integer(start.x), Geometry.integer(start.y), Geometry.integer(start.z));
            return result;
        }
        Leg previous = legs.get(legs.size() - 1);
        for (Leg leg : legs) {
            leg.offset(previous, side);
            previous = leg;
        }
        int count = loopCount(perimeter, spacing, period);
        count = separateSeam(legs, perimeter, count, period);
        ModelPoints result = new ModelPoints(count);
        int index = 0;
        for (int i = 0; i < count; i++) {
            double distance = perimeter * i / count;
            Leg leg = legs.get(index);
            while (index + 1 < legs.size() && distance >= leg.base + leg.length) {
                leg = legs.get(++index);
            }
            Leg next = legs.get((index + 1) % legs.size());
            double t = (distance - leg.base) / leg.length;
            result.add(Geometry.integer(leg.x + t * (next.x - leg.x)),
                Geometry.integer(leg.y + t * (next.y - leg.y)),
                Geometry.integer(leg.z + t * (next.z - leg.z)), leg.directionAt(t));
        }
        return result;
    }

    // 内侧偏移可能压短最后一段。只反查候选末点，按整周期回退后再等分，避免删点破坏序号。
    private static int separateSeam(List<Leg> legs, double perimeter, int count, int period) {
        Leg first = legs.get(0);
        int stride = count < period ? 1 : period;
        int index = legs.size() - 1;
        Leg leg = legs.get(index);
        while (count > 1) {
            double distance = perimeter * (count - 1) / count;
            while (index > 0 && distance < leg.base) {
                leg = legs.get(--index);
            }
            Leg next = legs.get((index + 1) % legs.size());
            double t = (distance - leg.base) / leg.length;
            if (Math.round(leg.x + t * (next.x - leg.x)) != Math.round(first.x)
                || Math.round(leg.y + t * (next.y - leg.y)) != Math.round(first.y)
                || Math.round(leg.z + t * (next.z - leg.z)) != Math.round(first.z)) break;
            count -= stride;
        }
        return Math.max(1, count);
    }

    // 比较实际间距而非点数误差。周长连一个周期也容不下时，不为凑周期强行挤进同一格。
    private static int loopCount(double perimeter, int spacing, int period) {
        int limit = (int) Math.min(MAX_POINTS, perimeter);
        if (limit < period) period = 1;
        int groups = (int) (perimeter / spacing / period);
        if (groups == 0) return period;
        if (groups >= limit / period) return limit / period * period;
        int lower = groups * period;
        int upper = lower + period;
        return perimeter / lower - spacing <= spacing - perimeter / upper ? lower : upper;
    }

    /** 在原路径上量弧长，在相邻偏移线的交点间插值，使接缝与其余拐点连续。 */
    private static final class Leg {
        final Vertex start, end;
        final double base, length, dx, dz, y;
        double x, z;

        Leg(Vertex start, Vertex end, double base) {
            this.start = start;
            this.end = end;
            this.base = base;
            x = start.x;
            y = start.y;
            z = start.z;
            double horizontal = Math.hypot(end.x - x, end.z - z);
            length = Math.hypot(horizontal, end.y - y);
            dx = horizontal == 0 ? 0 : (end.x - x) / horizontal;
            dz = horizontal == 0 ? 0 : (end.z - z) / horizontal;
        }

        byte directionAt(double t) {
            double tx = start.tx + (end.tx - start.tx) * t;
            double tz = start.tz + (end.tz - start.tz) * t;
            return tx == 0 && tz == 0 ? direction(dx, dz) : direction(tx, tz);
        }

        void offset(Leg previous, int side) {
            if (start.tx != 0 || start.tz != 0) {
                x += start.tz * side;
                z -= start.tx * side;
                return;
            }
            // 尖角限制斜接长度，避免近乎折返时交点飞出路径。
            double scale = side / Math.max(0.5, 1 + dx * previous.dx + dz * previous.dz);
            x += (dz + previous.dz) * scale;
            z -= (dx + previous.dx) * scale;
        }
    }

    // Geometry.transform 绕世界 Y 轴正转，依次把 +X 变为 -Z、-X、+Z。
    static byte direction(double dx, double dz) {
        if (Math.abs(dx) >= Math.abs(dz)) return (byte) (dx < 0 ? 2 : 0);
        return (byte) (dz < 0 ? 1 : 3);
    }

    private double segment(Vertex start, Vertex end, double next, int spacing, int side) {
        double dx = end.x - start.x;
        double dy = end.y - start.y;
        double dz = end.z - start.z;
        double horizontal = Math.hypot(dx, dz);
        double length = Math.hypot(horizontal, dy);
        if (length == 0) {
            return next;
        }
        double scale = horizontal == 0 ? 0 : side / horizontal;
        while (next <= length) {
            double t = next / length;
            double tx = start.tx + (end.tx - start.tx) * t;
            double tz = start.tz + (end.tz - start.tz) * t;
            double norm = Math.hypot(tx, tz);
            double ox = norm == 0 ? dz * scale : tz * side / norm;
            double oz = norm == 0 ? dx * scale : tx * side / norm;
            add(Geometry.integer(start.x + dx * t + ox), Geometry.integer(start.y + dy * t),
                Geometry.integer(start.z + dz * t - oz), norm == 0 ? direction(dx, dz) : direction(tx, tz));
            next += spacing;
        }
        return next - length;
    }
}
