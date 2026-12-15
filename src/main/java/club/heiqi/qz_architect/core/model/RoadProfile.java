package club.heiqi.qz_architect.core.model;

import java.util.List;

import club.heiqi.qz_architect.core.model.ModelCurve.Vertex;

/** 路宽与交叉口仍由水平截面裁决，坡度由格心在原始曲线上的最近位置决定。 */
final class RoadProfile {
    private final List<Vertex> path;
    private final Range root;
    private final double shift;

    static Geometry pave(ModelCurve curve, int width, int border, int thickness, ModelField main, ModelField trim) {
        RoadFootprint road = new RoadFootprint(curve, width, border);
        int minX = Math.toIntExact(road.minX);
        int minZ = Math.toIntExact(road.minZ);
        int bottom = Integer.MAX_VALUE;
        int top = Integer.MIN_VALUE;
        for (Vertex vertex : curve.vertices) {
            int y = Geometry.integer(vertex.y);
            bottom = Math.min(bottom, y);
            top = Math.max(top, y);
        }
        if (bottom == top) {
            return ModelForms.shape(ModelShape.road(road, thickness), minX, bottom, minZ, main, trim);
        }
        RoadProfile grade = new RoadProfile(curve.vertices, width);
        Bounds bounds = new Bounds(minX, bottom, minZ, Math.addExact(minX, road.sizeX - 1),
            Math.addExact(top, thickness - 1), Math.addExact(minZ, road.sizeZ - 1));
        return new Geometry(bounds, (x, y, z, lookup) -> {
            int column = x - minX;
            int row = z - minZ;
            if (!road.contains(column, row)) return null;
            long layer = (long) y - grade.height(x, z);
            if (layer < 0 || layer >= thickness) return null;
            ModelField field = layer == thickness - 1 && road.border(column, row) ? trim : main;
            return Geometry.material(field, x, y, z, bounds.index(x, y, z));
        });
    }

    private RoadProfile(List<Vertex> path, int width) {
        this.path = path;
        // 与 RoadFootprint 的偶宽半格偏移一致；按路径连续段索引，不为整个包围体分配高度表。
        shift = width % 2 == 0 ? .5 : 0;
        root = new Range(0, path.size() - 1);
    }

    private int height(int x, int z) {
        Sample sample = new Sample(x + shift, z + shift);
        root.project(sample);
        return Geometry.integer(sample.y);
    }

    private static final class Sample {
        final double x, z;
        double y;
        double distance = Double.POSITIVE_INFINITY;

        Sample(double x, double z) {
            this.x = x;
            this.z = z;
        }

        void project(Vertex a, Vertex b) {
            double dx = b.x - a.x;
            double dz = b.z - a.z;
            double length2 = dx * dx + dz * dz;
            if (length2 == 0) return;
            double t = ((x - a.x) * dx + (z - a.z) * dz) / length2;
            t = Math.max(0, Math.min(1, t));
            double rx = x - (a.x + t * dx);
            double rz = z - (a.z + t * dz);
            double d = rx * rx + rz * rz;
            if (d >= distance) return;
            distance = d;
            y = a.y + t * (b.y - a.y);
        }
    }

    private final class Range {
        final int start, end;
        final double x0, x1, z0, z1;
        final Range left, right;

        Range(int start, int end) {
            this.start = start;
            this.end = end;
            if (end - start > 8) {
                int mid = (start + end) / 2;
                left = new Range(start, mid);
                right = new Range(mid, end);
                x0 = Math.min(left.x0, right.x0);
                x1 = Math.max(left.x1, right.x1);
                z0 = Math.min(left.z0, right.z0);
                z1 = Math.max(left.z1, right.z1);
                return;
            }
            left = right = null;
            Vertex previous = path.get(start);
            double west = previous.x, east = west;
            double north = previous.z, south = north;
            for (int i = start + 1; i <= end; i++) {
                Vertex p = path.get(i);
                if (p.x == previous.x && p.z == previous.z && p.y != previous.y) {
                    throw new IllegalArgumentException("竖直路段无法铺路，请将相邻点水平错开");
                }
                west = Math.min(west, p.x);
                east = Math.max(east, p.x);
                north = Math.min(north, p.z);
                south = Math.max(south, p.z);
                previous = p;
            }
            x0 = west;
            x1 = east;
            z0 = north;
            z1 = south;
        }

        double distance(Sample sample) {
            double dx = Math.max(0, Math.max(x0 - sample.x, sample.x - x1));
            double dz = Math.max(0, Math.max(z0 - sample.z, sample.z - z1));
            return dx * dx + dz * dz;
        }

        void project(Sample sample) {
            if (left == null) {
                for (int i = start; i < end; i++) sample.project(path.get(i), path.get(i + 1));
                return;
            }
            double a = left.distance(sample);
            double b = right.distance(sample);
            if (a <= b) {
                if (a < sample.distance) left.project(sample);
                if (b < sample.distance) right.project(sample);
            } else {
                if (b < sample.distance) right.project(sample);
                if (a < sample.distance) left.project(sample);
            }
        }
    }
}
