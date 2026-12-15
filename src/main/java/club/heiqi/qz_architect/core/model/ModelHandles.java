package club.heiqi.qz_architect.core.model;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;

/** 一次现场编辑的图版本和世界格坐标。选点未完成时也能保留、切换形状和继续编辑。 */
public final class ModelHandles {
    public final ModelGraph graph;
    public final List<long[]> points;
    private final ArrayList<long[]> cells;

    public ModelHandles(ModelGraph graph, List<long[]> points) {
        this(graph, copy(points));
    }

    private ModelHandles(ModelGraph graph, ArrayList<long[]> cells) {
        if (graph == null) throw new IllegalArgumentException("缺少模型图");
        this.graph = graph;
        this.cells = cells;
        // 历史版本共享未改动的坐标，外部拿到的数组不能回写快照。
        points = new AbstractList<long[]>() {
            @Override
            public long[] get(int index) {
                return cells.get(index).clone();
            }

            @Override
            public int size() {
                return cells.size();
            }
        };
    }

    private static ArrayList<long[]> copy(List<long[]> points) {
        if (points == null) throw new IllegalArgumentException("缺少控制点列表");
        ArrayList<long[]> cells = new ArrayList<>(points.size());
        for (long[] point : points) cells.add(copy(point));
        return cells;
    }

    private static long[] copy(long[] point) {
        if (point == null || point.length != 3) throw new IllegalArgumentException("控制点需要三个坐标");
        return point.clone();
    }

    public ModelHandles graph(ModelGraph next) {
        return next == graph ? this : new ModelHandles(next, cells);
    }

    private long[] cell(int index) {
        if (index < 0 || index >= cells.size()) throw new IllegalArgumentException("控制点序号越界");
        return cells.get(index);
    }

    private boolean preserveHeight() {
        ModelSite site = graph.site();
        return !site.path && (site.points || site.surface);
    }

    public ModelHandles move(int index, long[] target, boolean all) {
        long[] start = cell(index);
        long[] end = copy(target);
        if (Arrays.equals(start, end)) return this;
        ArrayList<long[]> next = new ArrayList<>(cells);
        next.set(index, end);
        if (all || !preserveHeight() && start[1] != end[1]) {
            for (int i = 0; i < cells.size(); i++) {
                if (i == index) continue;
                long[] point = cells.get(i).clone();
                if (all) {
                    for (int axis = 0; axis < 3; axis++) {
                        point[axis] = offset(end[axis], point[axis], start[axis]);
                    }
                } else {
                    point[1] = end[1];
                }
                next.set(i, point);
            }
        }
        return changed(next);
    }

    private static long offset(long origin, long value, long base) {
        try {
            return Math.addExact(origin, Math.subtractExact(value, base));
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("控制点坐标越界", overflow);
        }
    }

    public ModelHandles insert(int index, long[] point) {
        if (index < 0 || index > cells.size()) throw new IllegalArgumentException("插入位置越界");
        long[] added = copy(point);
        if (!cells.isEmpty() && !preserveHeight()) added[1] = cells.get(0)[1];
        ArrayList<long[]> next = new ArrayList<>(cells);
        next.add(index, added);
        return changed(next);
    }

    public ModelHandles remove(int index) {
        cell(index);
        ArrayList<long[]> next = new ArrayList<>(cells);
        next.remove(index);
        return changed(next);
    }

    public ModelHandles rotate(int pivot, int quarterTurns) {
        long[] center = cell(pivot);
        SpatialTransform turn = SpatialTransform.identity(1, 1, 1).rotate(Axis.Y, quarterTurns, Frame.WORLD)
            .alignCell(0, 0, 0, 0, 0, 0);
        return transform(center, turn, 1);
    }

    public ModelHandles scale(int pivot, double factor) {
        if (!Double.isFinite(factor) || factor <= 0) throw new IllegalArgumentException("缩放比例必须为正有限数");
        return transform(cell(pivot), SpatialTransform.identity(1, 1, 1), factor);
    }

    private ModelHandles transform(long[] center, SpatialTransform turn, double factor) {
        ArrayList<long[]> next = new ArrayList<>(cells.size());
        try {
            for (long[] point : cells) {
                long dx = Math.subtractExact(point[0], center[0]);
                long dz = Math.subtractExact(point[2], center[2]);
                long[] delta = turn.cell(dx, 0, dz);
                long x = Math.addExact(center[0], Math.round(delta[0] * factor));
                long z = Math.addExact(center[2], Math.round(delta[2] * factor));
                next.add(new long[] { x, point[1], z });
            }
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("控制点坐标越界", overflow);
        }
        return changed(next);
    }

    private ModelHandles changed(ArrayList<long[]> next) {
        if (next.size() > RoadFootprint.MAX_POINTS) throw new IllegalArgumentException("控制点数量超过上限");
        ModelSite site = graph.site();
        boolean distinct = site.path || site.points || site.axis || site.radius;
        long minX = Long.MAX_VALUE, maxX = Long.MIN_VALUE;
        long minZ = Long.MAX_VALUE, maxZ = Long.MIN_VALUE;
        long[] previous = null;
        for (long[] point : next) {
            if (distinct && Arrays.equals(previous, point)) throw new IllegalArgumentException("相邻控制点不能重合");
            previous = point;
            minX = Math.min(minX, point[0]);
            maxX = Math.max(maxX, point[0]);
            minZ = Math.min(minZ, point[2]);
            maxZ = Math.max(maxZ, point[2]);
        }
        if (!next.isEmpty() && (offset(0, maxX, minX) >= RoadFootprint.MAX_SPAN
            || offset(0, maxZ, minZ) >= RoadFootprint.MAX_SPAN)) {
            throw new IllegalArgumentException("控制点跨度超过上限");
        }
        return new ModelHandles(graph, next);
    }

    public boolean same(ModelHandles other) {
        if (other == null || graph != other.graph || cells.size() != other.cells.size()) return false;
        for (int i = 0; i < cells.size(); i++) {
            if (!Arrays.equals(cells.get(i), other.cells.get(i))) return false;
        }
        return true;
    }
}
