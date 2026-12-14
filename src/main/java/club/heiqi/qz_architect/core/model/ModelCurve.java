package club.heiqi.qz_architect.core.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 在格心之间用 Catmull–Rom 插值，端点钳制。先算连续值再落格，去除相邻重复点。 */
final class ModelCurve {
    private ModelCurve() {}

    static List<long[]> smooth(List<long[]> path, int steps) {
        if (steps < 1 || steps > 64) throw new IllegalArgumentException("曲线分段应为 1 到 64");
        if (steps == 1 || path.size() < 3) return path;
        List<long[]> result = new ArrayList<>();
        result.add(path.get(0));
        for (int i = 1; i < path.size(); i++) {
            long[] a = path.get(Math.max(0, i - 2));
            long[] b = path.get(i - 1);
            long[] c = path.get(i);
            long[] d = path.get(Math.min(i + 1, path.size() - 1));
            for (int j = 1; j <= steps; j++) {
                double t = (double) j / steps;
                long[] p = new long[3];
                for (int k = 0; k < p.length; k++) p[k] = interpolate(a[k], b[k], c[k], d[k], t);
                if (Arrays.equals(p, result.get(result.size() - 1))) continue;
                if (result.size() == RoadFootprint.MAX_POINTS) throw new IllegalArgumentException("曲线过密，请减少分段");
                result.add(p);
            }
        }
        return result;
    }

    private static int interpolate(double a, double b, double c, double d, double t) {
        double u = 2 * a - 5 * b + 4 * c - d;
        double v = -a + 3 * b - 3 * c + d;
        return Geometry.integer(b + 0.5 * t * (c - a + t * (u + t * v)));
    }
}
