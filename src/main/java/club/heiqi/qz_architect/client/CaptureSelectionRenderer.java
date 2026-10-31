package club.heiqi.qz_architect.client;

import static club.heiqi.qz_architect.client.RegionOverlayRenderer.edges;
import static club.heiqi.qz_architect.client.RegionOverlayRenderer.face;
import static club.heiqi.qz_architect.client.RegionOverlayRenderer.point;

import club.heiqi.qz_architect.client.RegionOverlayRenderer.Geometry;
import club.heiqi.qz_architect.client.RegionOverlayRenderer.Style;
import club.heiqi.qz_architect.client.RegionOverlayRenderer.Vertices;
import club.heiqi.qz_architect.core.capture.CaptureProgress;

/** 捕获空间反馈持有 CPU 几何；tick 准备顶点，render 经 backend 回放。 */
final class CaptureSelectionRenderer implements Runnable {

    // 世界标记独立于面板主题；颜色、线型与透明度集中在此，线型同时表达状态。
    private static final Style PENDING = new Style(.86f, .42f, .43f, .055f, (short) 0x1111);
    private static final Style STARTED = new Style(1f, .69f, .24f, .09f, (short) 0x0F0F);
    private static final Style COMPLETED = new Style(.25f, .8f, .65f, .045f, (short) 0xFFFF);
    private static final Style CORNER_A = new Style(1f, .78f, .3f, 0, (short) 0xFFFF);
    private static final Style CORNER_B = new Style(.35f, .8f, 1f, 0, (short) 0xFFFF);
    private final Geometry pending = new Geometry(PENDING), started = new Geometry(STARTED),
        completed = new Geometry(COMPLETED);
    private final Geometry cornerA = new Geometry(CORNER_A), cornerB = new Geometry(CORNER_B);
    private final Geometry[] geometry = { pending, started, completed, cornerA, cornerB };
    private long minX, minY, minZ, sizeX, sizeY, sizeZ, completedUnits = -1, startedUnits = -1;
    private long cameraX, cameraY, cameraZ, windowX, windowY, windowZ;
    private int radius;
    private ToolController.Selection selection;
    private boolean prepared, rebuildRegions;
    private final RegionOverlayRenderer overlay = new RegionOverlayRenderer(geometry);

    void clear() {
        selection = null;
        prepared = false;
    }

    boolean prepared() {
        return prepared;
    }

    void prepare(ToolController.Selection next, CaptureProgress progress, double eyeX, double eyeY, double eyeZ,
        int range) {
        if (next.first == null) {
            clear();
            return;
        }
        long[] a = next.first, b = next.second == null ? a : next.second;
        long x = Math.min(a[0], b[0]), y = Math.min(a[1], b[1]), z = Math.min(a[2], b[2]);
        long sx = Math.max(a[0], b[0]) - x + 1, sy = Math.max(a[1], b[1]) - y + 1, sz = Math.max(a[2], b[2]) - z + 1;
        // 进度按冻结选区的范围匹配，范围变化后展示新选区的待处理状态。
        boolean current = progress != null && progress.minX == x
            && progress.minY == y
            && progress.minZ == z
            && progress.sizeX == sx
            && progress.sizeY == sy
            && progress.sizeZ == sz;
        long done = current ? progress.completedUnits : 0, begun = current ? progress.startedUnits : 0;
        long qx = (long) Math.floor((eyeX - x) / CaptureProgress.UNIT_SIZE),
            qy = (long) Math.floor((eyeY - y) / CaptureProgress.UNIT_SIZE),
            qz = (long) Math.floor((eyeZ - z) / CaptureProgress.UNIT_SIZE);
        if (prepared && selection == next
            && done == completedUnits
            && begun == startedUnits
            && qx == cameraX
            && qy == cameraY
            && qz == cameraZ
            && range == radius) return;
        rebuildRegions = !prepared || selection != next || done != completedUnits || begun != startedUnits;
        selection = next;
        minX = x;
        minY = y;
        minZ = z;
        sizeX = sx;
        sizeY = sy;
        sizeZ = sz;
        completedUnits = done;
        startedUnits = begun;
        cameraX = qx;
        cameraY = qy;
        cameraZ = qz;
        radius = range;
        windowX = qx * CaptureProgress.UNIT_SIZE;
        windowY = qy * CaptureProgress.UNIT_SIZE;
        windowZ = qz * CaptureProgress.UNIT_SIZE;
        for (Geometry part : geometry) part.clear(rebuildRegions);
        if (current) {
            interval(completed, 0, done, progress.unitsY(), progress.unitsZ());
            interval(started, done, begun, progress.unitsY(), progress.unitsZ());
            interval(pending, begun, progress.totalUnits, progress.unitsY(), progress.unitsZ());
        } else region(pending, 0, 0, 0, sx, sy, sz);
        if (rebuildRegions) {
            corner(cornerA, a);
            if (next.second != null) corner(cornerB, b);
        }
        for (Geometry part : geometry) part.finish(rebuildRegions);
        prepared = true;
    }

    /** x 最慢、z 其次、y 最快；贪心取完整 x 平面、z 列或 y 段，每区间至多五个长方体。 */
    private void interval(Geometry target, long first, long end, long ny, long nz) {
        long plane = ny * nz;
        while (first < end) {
            long x = first / plane, z = first % plane / ny, y = first % ny, remaining = end - first;
            long dx = 1, dy = ny, dz = 1, count;
            if (y != 0 || remaining < ny) {
                dy = Math.min(ny - y, remaining);
                count = dy;
            } else if (z != 0 || remaining < plane) {
                dz = Math.min(nz - z, remaining / ny);
                count = dz * ny;
            } else {
                dx = remaining / plane;
                dz = nz;
                count = dx * plane;
            }
            region(
                target,
                x * CaptureProgress.UNIT_SIZE,
                y * CaptureProgress.UNIT_SIZE,
                z * CaptureProgress.UNIT_SIZE,
                Math.min(sizeX, (x + dx) * CaptureProgress.UNIT_SIZE),
                Math.min(sizeY, (y + dy) * CaptureProgress.UNIT_SIZE),
                Math.min(sizeZ, (z + dz) * CaptureProgress.UNIT_SIZE));
            first += count;
        }
    }

    private void corner(Geometry target, long[] point) {
        long x = point[0] - minX, y = point[1] - minY, z = point[2] - minZ;
        edges(target.edges, x - .004, y - .004, z - .004, x + 1.004, y + 1.004, z + 1.004);
    }

    private void region(Geometry target, long x, long y, long z, long ex, long ey, long ez) {
        // 状态以合并体积和前沿边界呈现，远处已开始范围仍保留轮廓。
        if (rebuildRegions) {
            edges(target.edges, x - .002, y - .002, z - .002, ex + .002, ey + .002, ez + .002);
            face(target.fill, 0, x, y, z, ey, ez);
            face(target.fill, 0, ex, y, z, ey, ez);
            face(target.fill, 1, y, x, z, ex, ez);
            face(target.fill, 1, ey, x, z, ex, ez);
            face(target.fill, 2, z, x, y, ex, ey);
            face(target.fill, 2, ez, x, y, ex, ey);
        }
        // 格网只覆盖可视距离内的表面和三个正交单元截面，相机跨单元才移动窗口。
        long lx = Math.max(x, windowX - radius), ly = Math.max(y, windowY - radius), lz = Math.max(z, windowZ - radius);
        long hx = Math.min(ex, windowX + radius), hy = Math.min(ey, windowY + radius),
            hz = Math.min(ez, windowZ + radius);
        if (lx >= hx || ly >= hy || lz >= hz) return;
        grid(target.grid, 0, Math.max(lx, Math.min(hx, windowX)), ly, lz, hy, hz);
        grid(target.grid, 1, Math.max(ly, Math.min(hy, windowY)), lx, lz, hx, hz);
        grid(target.grid, 2, Math.max(lz, Math.min(hz, windowZ)), lx, ly, hx, hy);
        if (x >= lx && x <= hx) grid(target.grid, 0, x, ly, lz, hy, hz);
        if (ex >= lx && ex <= hx && ex != x) grid(target.grid, 0, ex, ly, lz, hy, hz);
        if (y >= ly && y <= hy) grid(target.grid, 1, y, lx, lz, hx, hz);
        if (ey >= ly && ey <= hy && ey != y) grid(target.grid, 1, ey, lx, lz, hx, hz);
        if (z >= lz && z <= hz) grid(target.grid, 2, z, lx, ly, hx, hy);
        if (ez >= lz && ez <= hz && ez != z) grid(target.grid, 2, ez, lx, ly, hx, hy);
    }

    private static void grid(Vertices target, int axis, long fixed, long a, long b, long ea, long eb) {
        int unit = CaptureProgress.UNIT_SIZE;
        for (long value = (a + unit - 1) / unit * unit; value <= ea; value += unit) {
            point(target, axis, fixed, value, b);
            point(target, axis, fixed, value, eb);
        }
        for (long value = (b + unit - 1) / unit * unit; value <= eb; value += unit) {
            point(target, axis, fixed, a, value);
            point(target, axis, fixed, ea, value);
        }
    }

    void camera(double x, double y, double z, float widthScale) {
        overlay.origin(minX, minY, minZ);
        overlay.camera(x, y, z, widthScale);
    }

    @Override
    public void run() {
        if (prepared) overlay.run();
    }
}
