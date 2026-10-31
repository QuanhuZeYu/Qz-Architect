package club.heiqi.qz_architect.client;

import net.minecraft.util.Vec3;

/** 点选时从已准备的蓝图格选取抓取点，拖动沿用该点的相机相对偏移。 */
final class PreviewPicking {

    private PreviewPicking() {}

    static double[] cell(PreviewSession session, Vec3 eye, Vec3 look) {
        if (session.transform == null) return null;
        long[] hit = null, closest = null;
        double nearestHit = Double.POSITIVE_INFINITY, nearestCell = Double.POSITIVE_INFINITY;
        for (java.util.Map.Entry<PreviewPart.Key, PreviewBackend.Mesh> part : session.meshes.entrySet()) {
            if (part.getValue().cells.isEmpty()) continue;
            PreviewPart.Key partKey = part.getKey();
            long[] first = session.transform
                .cell(partKey.x * PreviewPart.EDGE, partKey.y * PreviewPart.EDGE, partKey.z * PreviewPart.EDGE);
            long[] last = session.transform.cell(
                Math.min(session.sx, (partKey.x + 1) * PreviewPart.EDGE) - 1,
                Math.min(session.sy, (partKey.y + 1) * PreviewPart.EDGE) - 1,
                Math.min(session.sz, (partKey.z + 1) * PreviewPart.EDGE) - 1);
            double squared = 0;
            for (int axis = 0; axis < 3; axis++) {
                long min = Math.min(first[axis], last[axis]), max = Math.max(first[axis], last[axis]) + 1;
                first[axis] = min;
                last[axis] = max;
                double origin = axis == 0 ? eye.xCoord : axis == 1 ? eye.yCoord : eye.zCoord;
                double delta = Math.max(0, Math.max(min - origin, origin - max));
                squared += delta * delta;
            }
            // 先筛局部包围框，仅展开可能改善最近命中或最近回退点的格位。
            boolean rayCandidate = intersection(first, last, eye, look) < nearestHit;
            boolean nearCandidate = hit == null && squared < nearestCell;
            if (!rayCandidate && !nearCandidate) continue;
            for (PreviewPart.Key key : part.getValue().cells) {
                if (!session.visibleCell(key.x, key.y, key.z)) continue;
                long[] cell = session.transform.cell(key.x, key.y, key.z);
                double distance = rayCandidate ? intersection(cell, null, eye, look) : Double.POSITIVE_INFINITY;
                if (distance < nearestHit) {
                    nearestHit = distance;
                    hit = cell;
                }
                if (hit == null) {
                    double dx = cell[0] + .5 - eye.xCoord, dy = cell[1] + .5 - eye.yCoord,
                        dz = cell[2] + .5 - eye.zCoord;
                    double cellDistance = dx * dx + dy * dy + dz * dz;
                    if (cellDistance < nearestCell) {
                        nearestCell = cellDistance;
                        closest = cell;
                    }
                }
            }
        }
        // 面板操作时视线可能已离开实例：仍取最近的已准备格；未加载出任何格时沿用实例锚点。
        long[] selected = hit == null ? closest : hit;
        return selected == null ? null : new double[] { selected[0] + .5, selected[1] + .5, selected[2] + .5 };
    }

    static final class Hit {
        final PreviewPart.Key local;
        final long x, y, z;
        final int side;
        final double distance;
        final Vec3 point;

        Hit(PreviewPart.Key local, long[] cell, int side, double distance, Vec3 point) {
            this.local = local;
            x = cell[0];
            y = cell[1];
            z = cell[2];
            this.side = side;
            this.distance = distance;
            this.point = point;
        }
    }

    /** 放置专用格网射线；只访问触及内经过的已准备格，不作最近格回退。 */
    static Hit strict(PreviewSession session, Vec3 eye, Vec3 look, double reach) {
        if (session == null || session.transform == null || !session.active || session.failed
            || !Double.isFinite(reach) || reach <= 0 || reach > 512) return null;
        double norm = look.lengthVector();
        if (!Double.isFinite(norm) || norm == 0) return null;
        double[] origin = { eye.xCoord, eye.yCoord, eye.zCoord };
        double[] direction = { look.xCoord / norm, look.yCoord / norm, look.zCoord / norm };
        long[] cell = { (long) Math.floor(origin[0]), (long) Math.floor(origin[1]), (long) Math.floor(origin[2]) };
        double[] next = new double[3], delta = new double[3];
        int[] step = new int[3];
        for (int axis = 0; axis < 3; axis++) {
            step[axis] = direction[axis] > 0 ? 1 : direction[axis] < 0 ? -1 : 0;
            delta[axis] = step[axis] == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / direction[axis]);
            next[axis] = step[axis] == 0 ? Double.POSITIVE_INFINITY
                : (cell[axis] + (step[axis] > 0 ? 1 : 0) - origin[axis]) / direction[axis];
        }
        double distance = 0;
        int side = -1;
        for (int visited = 0; visited < 2048 && distance <= reach; visited++) {
            long[] source = session.transform.inverseCell(cell[0], cell[1], cell[2]);
            if (source[0] >= 0 && source[0] < session.sx && source[1] >= 0 && source[1] < session.sy
                && source[2] >= 0 && source[2] < session.sz && session.visibleCell(source[0], source[1], source[2])) {
                PreviewPart.Key key = new PreviewPart.Key(source[0], source[1], source[2]);
                PreviewBackend.Mesh mesh = session.meshes.get(new PreviewPart.Key(
                    source[0] / PreviewPart.EDGE, source[1] / PreviewPart.EDGE, source[2] / PreviewPart.EDGE));
                if (mesh != null && mesh.cells.contains(key)
                    && (session.mode != PreviewSession.Mode.BLOCKS || !session.completed.contains(key))) {
                    return new Hit(key, cell, side, distance, Vec3.createVectorHelper(
                        origin[0] + direction[0] * distance, origin[1] + direction[1] * distance,
                        origin[2] + direction[2] * distance));
                }
            }
            int axis = next[0] <= next[1] && next[0] <= next[2] ? 0 : next[1] <= next[2] ? 1 : 2;
            distance = next[axis];
            if (!Double.isFinite(distance)) break;
            cell[axis] += step[axis];
            next[axis] += delta[axis];
            side = axis == 0 ? (step[axis] > 0 ? 4 : 5)
                : axis == 1 ? (step[axis] > 0 ? 0 : 1) : (step[axis] > 0 ? 2 : 3);
        }
        return null;
    }

    static double intersection(long[] cell, long[] maximum, Vec3 eye, Vec3 look) {
        double enter = 0, exit = Double.POSITIVE_INFINITY;
        for (int axis = 0; axis < 3; axis++) {
            double origin = axis == 0 ? eye.xCoord : axis == 1 ? eye.yCoord : eye.zCoord;
            double direction = axis == 0 ? look.xCoord : axis == 1 ? look.yCoord : look.zCoord;
            long max = maximum == null ? cell[axis] + 1 : maximum[axis];
            if (direction == 0) {
                if (origin < cell[axis] || origin >= max) return Double.POSITIVE_INFINITY;
            } else {
                double first = (cell[axis] - origin) / direction, last = (max - origin) / direction;
                enter = Math.max(enter, Math.min(first, last));
                exit = Math.min(exit, Math.max(first, last));
                if (enter > exit) return Double.POSITIVE_INFINITY;
            }
        }
        return enter <= exit ? enter : Double.POSITIVE_INFINITY;
    }
}
