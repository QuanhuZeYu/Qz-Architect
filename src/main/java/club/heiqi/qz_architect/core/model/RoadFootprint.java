package club.heiqi.qz_architect.core.model;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** 道路的水平截面。只在路径变化时合并各段，计数与蓝图分页共用局部坐标位图。 */
public final class RoadFootprint {

    public static final int MAX_POINTS = 128, MAX_WIDTH = 64, MAX_SPAN = 4096;
    public final long minX, minZ, area, borderArea;
    public final int sizeX, sizeZ;
    private final BitSet road, edges;

    public RoadFootprint(ModelCurve curve, int width, int border) {
        this(curve.grid(), width, border, ModelCurve.MAX_VERTICES);
    }

    public RoadFootprint(List<long[]> points, int width, int border) {
        this(points, width, border, MAX_POINTS);
    }

    private RoadFootprint(List<long[]> points, int width, int border, int limit) {
        // 原始折线可额外携带重复的首点；曲线的分段限额本身已经包含终点。
        if (points.isEmpty() || points.size() > limit && !(limit == MAX_POINTS && points.size() == limit + 1
            && Arrays.equals(points.get(0), points.get(limit)))) {
            throw new IllegalArgumentException("道路点数无效");
        }
        if (width < 1 || width > MAX_WIDTH || border < 0 || 2L * border >= width) {
            throw new IllegalArgumentException("道路宽度或镶边无效");
        }
        long left = Long.MAX_VALUE, right = Long.MIN_VALUE;
        long top = Long.MAX_VALUE, bottom = Long.MIN_VALUE;
        for (long[] point : points) {
            left = Math.min(left, point[0]);
            right = Math.max(right, point[0]);
            top = Math.min(top, point[2]);
            bottom = Math.max(bottom, point[2]);
        }
        sizeX = extent(left, right, width);
        sizeZ = extent(top, bottom, width);
        minX = Math.subtractExact(left, width / 2);
        minZ = Math.subtractExact(top, width / 2);
        road = stroke(points, width);
        area = road.cardinality();
        // 整条路的路芯取并集后再扣除，转角与交叉口不会被另一段的镶边截断。
        edges = border == 0 ? new BitSet() : stroke(points, width - 2 * border);
        if (border > 0) edges.xor(road);
        borderArea = edges.cardinality();
    }

    private static int extent(long min, long max, int width) {
        long span = Math.subtractExact(max, min);
        if (span >= MAX_SPAN) throw new IllegalArgumentException("道路点跨度超过上限");
        return (int) span + width;
    }

    public boolean contains(int x, int z) {
        return x >= 0 && x < sizeX && z >= 0 && z < sizeZ && road.get(z * sizeX + x);
    }

    public boolean border(int x, int z) {
        return x >= 0 && x < sizeX && z >= 0 && z < sizeZ && edges.get(z * sizeX + x);
    }

    private BitSet stroke(List<long[]> points, int width) {
        BitSet cells = new BitSet(sizeX * sizeZ);
        long[] previous = points.get(0);
        for (long[] point : points) {
            // 首点自身也画一段，单点预览与重复点按同一规则处理。
            boolean forward = previous[2] < point[2] || previous[2] == point[2] && previous[0] <= point[0];
            long[] a = forward ? previous : point;
            long[] b = forward ? point : previous;
            int x = (int) (a[0] - minX), z = (int) (a[2] - minZ);
            int dx = (int) (b[0] - a[0]), dz = (int) (b[2] - a[2]);
            if (width == 1) {
                centerline(cells, x, z, dx, dz);
            } else {
                capsule(cells, x, z, dx, dz, width);
            }
            previous = point;
        }
        return cells;
    }

    // 相邻行共用行界交点所在的格列；恰过格角时统一取正 X 一侧，保证面连通且逆序不变。
    private void centerline(BitSet cells, int x, int z, int dx, int dz) {
        int start = x;
        for (int row = 0; row <= dz; row++) {
            int end = row == dz ? x + dx : x + (int) Math.round((row + 0.5) * dx / dz);
            int offset = (z + row) * sizeX;
            cells.set(offset + Math.min(start, end), offset + Math.max(start, end) + 1);
            start = end;
        }
    }

    // 格心到线段的距离不超过半宽。偶宽的中心沿两轴各偏负半格，路芯与外沿始终同心。
    private void capsule(BitSet cells, int x, int z, int dx, int dz, int width) {
        double radius = width * 0.5;
        double shift = width % 2 == 0 ? 0.5 : 0;
        double length = Math.hypot(dx, dz);
        double tangent = length == 0 ? 0 : radius * dx / length;
        for (int row = -width / 2; row <= dz + (width - 1) / 2; row++) {
            double rowZ = row + shift;
            double left = boundary(rowZ, dx, dz, radius, -tangent, -length);
            double right = boundary(rowZ, dx, dz, radius, tangent, length);
            int offset = (z + row) * sizeX + x;
            cells.set(offset + (int) Math.ceil(left - shift), offset + (int) Math.floor(right - shift) + 1);
        }
    }

    // 平行边与当前行的交点若投影不在线段内部，则取端点圆弧。水平段与单点仅需圆弧。
    private static double boundary(double rowZ, int dx, int dz, double radius, double tangent, double signedLength) {
        double projection = rowZ + tangent;
        if (projection > 0 && projection < dz) return (dx * rowZ + radius * signedLength) / dz;
        double delta = projection <= 0 ? rowZ : rowZ - dz;
        double half = Math.sqrt(radius * radius - delta * delta);
        return (projection <= 0 ? 0 : dx) + Math.copySign(half, signedLength);
    }
}
