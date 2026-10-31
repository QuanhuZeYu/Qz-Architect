package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/**
 * 相机附近的有界分区工作集。探索由近到远推进，视锥外只作为到达可见分区的路径，
 * 不生成全图索引；需求完成后一次发布，旧工作集在探索期间继续可用。
 */
final class PreviewWorkset {

    private final LinkedHashMap<PreviewPart.Key, Double> wanted = new LinkedHashMap<>();
    private final Set<PreviewPart.Key> skipped = new HashSet<>();
    private final PriorityQueue<Candidate> frontier = new PriorityQueue<>(
        (a, b) -> Double.compare(a.distance, b.distance));
    private final Set<PreviewPart.Key> visited = new HashSet<>();
    private final LinkedHashMap<PreviewPart.Key, Double> preparing = new LinkedHashMap<>();
    private final List<PreviewPart.Key> requests = new ArrayList<>();
    private SpatialTransform transform;
    private long cx = Long.MIN_VALUE, cy, cz;
    private int yaw, pitch, capacity, faceBudget, cursor, explored;
    private long viewRevision = Long.MIN_VALUE;
    private double range, eyeX, eyeY, eyeZ;
    private long nx, ny, nz;
    private final long[] lower = new long[3], upper = new long[3];
    private InstanceView view;
    private boolean exploring, geometryLimited;
    private int edge = PreviewPart.EDGE;

    int edge() {
        return edge;
    }

    private static int partitionEdge(int faces) {
        int edge = PreviewPart.EDGE;
        while (edge > 1 && minimumFaces(edge) > faces) edge /= 2;
        return edge;
    }

    private static int minimumFaces(int edge) {
        return edge * edge * edge * PreviewPart.CELL_FACES;
    }

    void update(PreviewSession session, PreviewBackend backend, double x, double y, double z, float lookYaw,
        float lookPitch, double distance, int limit, int faces, long deadline) {
        int nextEdge = partitionEdge(faces);
        boolean budgetChanged = faceBudget != faces;
        if (edge != nextEdge) {
            // 新请求网格改变分区坐标的含义；旧 GL 网格与在途结果共同失效。
            session.invalidate();
            edge = nextEdge;
        } else if (budgetChanged) {
            // 旧额度下的在途构建失效；超新额或扩额后仍受限的旧网格按当前额度重新准备。
            session.generation++;
            requeueBudgetMeshes(session, faces);
        }
        // 只约束单份完整请求；常驻数量仍按实际面数裁决，保留地形合面后的可见范围。
        int nextCapacity = faces >= minimumFaces(edge) ? limit : 0;
        long[] local = session.transform.inverseCell((long) Math.floor(x), (long) Math.floor(y), (long) Math.floor(z));
        long px = Math.floorDiv(local[0], edge), py = Math.floorDiv(local[1], edge),
            pz = Math.floorDiv(local[2], edge);
        int nextYaw = Math.floorMod((int) Math.floor(lookYaw / 10), 36), nextPitch = (int) Math.floor(lookPitch / 10);
        faceBudget = faces;
        long nextView = backend.viewRevision();
        if (viewRevision != nextView || view != session.view || transform != session.transform
            || px != cx
            || py != cy
            || pz != cz
            || yaw != nextYaw
            || pitch != nextPitch
            || range != distance
            || capacity != nextCapacity
            || budgetChanged) {
            viewRevision = nextView;
            view = session.view;
            transform = session.transform;
            cx = px;
            cy = py;
            cz = pz;
            yaw = nextYaw;
            pitch = nextPitch;
            range = distance;
            capacity = nextCapacity;
            eyeX = x;
            eyeY = y;
            eyeZ = z;
            nx = count(session.sx);
            ny = count(session.sy);
            nz = count(session.sz);
            frontier.clear();
            visited.clear();
            preparing.clear();
            explored = 0;
            exploring = capacity > 0 && range(session);
            if (exploring) add(
                Math.max(lower[0], Math.min(upper[0], px)),
                Math.max(lower[1], Math.min(upper[1], py)),
                Math.max(lower[2], Math.min(upper[2], pz)));
            else publish(session);
        }
        // 每次探索有时间与数量双边界，转身或跨区时复用旧几何直到新需求发布。
        int maximum = Math.max(32, capacity * 16);
        while (exploring && System.nanoTime() < deadline) {
            Candidate next = frontier.poll();
            if (next == null || next.distance > range * range
                || explored++ >= maximum
                || preparing.size() >= capacity) {
                publish(session);
                break;
            }
            PreviewPart.Key key = next.key;
            if (backend.partVisible(transform, key, edge, session.sx, session.sy, session.sz, edge))
                preparing.put(key, next.distance);
            if (key.x > 0) add(key.x - 1, key.y, key.z);
            if (key.x + 1 < nx) add(key.x + 1, key.y, key.z);
            if (key.y > 0) add(key.x, key.y - 1, key.z);
            if (key.y + 1 < ny) add(key.x, key.y + 1, key.z);
            if (key.z > 0) add(key.x, key.y, key.z - 1);
            if (key.z + 1 < nz) add(key.x, key.y, key.z + 1);
        }
        trim(session);
    }

    private void requeueBudgetMeshes(PreviewSession session, int faces) {
        boolean expanded = faces > faceBudget;
        Iterator<Map.Entry<PreviewPart.Key, PreviewBackend.Mesh>> iterator = session.meshes.entrySet().iterator();
        while (iterator.hasNext()) {
            PreviewBackend.Mesh mesh = iterator.next().getValue();
            if (mesh.faces.size() > faces || expanded && mesh.limited) {
                mesh.close();
                iterator.remove();
            }
        }
        // 预算切换是新一轮准入，不沿用旧额度的跳过事实；frontier 在 update 的变更分支重新播种。
        skipped.clear();
        requests.clear();
        requests.addAll(wanted.keySet());
        cursor = 0;
    }

    private long count(long size) {
        return (size - 1) / edge + 1;
    }

    /** 世界 Y 是带符号轴置换中的单一来源轴，直接从可见层播种，避免扫描隐藏层。 */
    private boolean range(PreviewSession session) {
        java.util.Arrays.fill(lower, 0);
        upper[0] = nx - 1;
        upper[1] = ny - 1;
        upper[2] = nz - 1;
        if (view == null || !view.layered) return true;
        long[] first = transform.cell(0, 0, 0);
        long[] last = transform.cell(session.sx - 1, session.sy - 1, session.sz - 1);
        int basis = transform.basis()[1], axis = Math.abs(basis) - 1;
        // 负轴上的整数实体锚点可落在其来源格上界，连同邻分区和结构顶端一起保留。
        long worldMaximum = Math.max(first[1], last[1]);
        if (basis < 0) worldMaximum = Math.addExact(worldMaximum, 1);
        long min = Math.max(view.minY, Math.min(first[1], last[1]));
        long max = Math.min(view.maxY, worldMaximum);
        if (min > max) return false;
        long a = transform.inverseCell(first[0], min, first[2])[axis];
        long b = transform.inverseCell(first[0], max, first[2])[axis];
        long[] sizes = { session.sx, session.sy, session.sz };
        long sourceMinimum = Math.max(0, Math.min(a, b));
        long sourceMaximum = Math.min(sizes[axis] - 1, Math.addExact(Math.max(a, b), basis < 0 ? 1 : 0));
        if (sourceMinimum > sourceMaximum) return false;
        lower[axis] = Math.floorDiv(sourceMinimum, edge);
        upper[axis] = Math.floorDiv(sourceMaximum, edge);
        return true;
    }

    private void add(long x, long y, long z) {
        if (x < lower[0] || x > upper[0] || y < lower[1] || y > upper[1] || z < lower[2] || z > upper[2]) return;
        PreviewPart.Key key = new PreviewPart.Key(x, y, z);
        if (!visited.add(key)) return;
        double[] a = transform.point(x * edge, y * edge, z * edge);
        double[] b = transform
            .point((x + 1) * edge, (y + 1) * edge, (z + 1) * edge);
        double dx = outside(eyeX, a[0], b[0]), dy = outside(eyeY, a[1], b[1]), dz = outside(eyeZ, a[2], b[2]);
        frontier.add(new Candidate(key, dx * dx + dy * dy + dz * dz));
    }

    private static double outside(double value, double a, double b) {
        return Math.max(0, Math.max(Math.min(a, b) - value, value - Math.max(a, b)));
    }

    private void publish(PreviewSession session) {
        exploring = false;
        wanted.clear();
        wanted.putAll(preparing);
        preparing.clear();
        frontier.clear();
        visited.clear();
        skipped.clear();
        requests.clear();
        requests.addAll(wanted.keySet());
        cursor = 0;
        trim(session);
    }

    private void trim(PreviewSession session) {
        int faces = 0, sections = 0;
        geometryLimited = false;
        // wanted 按距离有序；先保留最近的有用结果，再释放被淘汰的 CPU/GL 几何。
        for (PreviewPart.Key key : wanted.keySet()) {
            PreviewBackend.Mesh mesh = session.meshes.get(key);
            if (mesh == null) continue;
            if (sections >= capacity || faces + mesh.faces.size() > faceBudget) {
                skipped.add(key);
                mesh.close();
                session.meshes.remove(key);
            } else {
                faces += mesh.faces.size();
                sections++;
                geometryLimited |= mesh.limited;
            }
        }
        Iterator<Map.Entry<PreviewPart.Key, PreviewBackend.Mesh>> iterator = session.meshes.entrySet()
            .iterator();
        while (iterator.hasNext()) {
            Map.Entry<PreviewPart.Key, PreviewBackend.Mesh> entry = iterator.next();
            if (!wanted.containsKey(entry.getKey())) {
                entry.getValue()
                    .close();
                iterator.remove();
            }
        }
    }

    PreviewPart.Key next(PreviewSession session) {
        while (cursor < requests.size()) {
            PreviewPart.Key key = requests.get(cursor);
            if (session.meshes.containsKey(key) || skipped.contains(key)) {
                cursor++;
                continue;
            }
            return key;
        }
        return null;
    }

    void requested() {
        cursor++;
    }

    int faceBudget() {
        return faceBudget;
    }

    boolean enabled() {
        return capacity > 0;
    }

    boolean limited() {
        return capacity == 0 && transform != null || !skipped.isEmpty() || geometryLimited;
    }

    boolean wants(PreviewPart.Key key) {
        return wanted.containsKey(key) && !skipped.contains(key);
    }

    boolean accept(PreviewSession session, PreviewPart.Key key, PreviewBackend.Mesh mesh) {
        if (!wants(key)) {
            mesh.close();
            return false;
        }
        if (mesh.faces.size() > faceBudget) {
            skipped.add(key);
            mesh.close();
            return false;
        }
        session.meshes.put(key, mesh);
        trim(session);
        return session.meshes.containsKey(key);
    }

    void clear() {
        transform = null;
        wanted.clear();
        requests.clear();
        skipped.clear();
        preparing.clear();
        frontier.clear();
        visited.clear();
        cursor = 0;
        exploring = false;
        geometryLimited = false;
    }

    private static final class Candidate {

        final PreviewPart.Key key;
        final double distance;

        Candidate(PreviewPart.Key key, double distance) {
            this.key = key;
            this.distance = distance;
        }
    }
}
