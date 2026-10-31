package club.heiqi.qz_architect.client;

import java.util.List;

/** 合并范围限于外观解释确认的占位格；内容支持情况由外观提供者判定。 */
final class PreviewPlaceholderMesh {

    private final int edge, plane, volume;
    private final long ox, oy, oz;
    private final int[][] corners;
    private final boolean[] occupied;
    // 每个方向按法向切片，再按 v/u 排列；合并前使用与普通面相同的邻格遮挡事实。
    private final boolean[][] masks;
    private int maskCursor, side, cursor;

    PreviewPlaceholderMesh(PreviewPart.Key part, int edge, int[][] corners) {
        this.edge = edge;
        plane = edge * edge;
        volume = plane * edge;
        occupied = new boolean[volume];
        masks = new boolean[PreviewPart.CELL_FACES][volume];
        ox = part.x * edge;
        oy = part.y * edge;
        oz = part.z * edge;
        this.corners = corners;
    }

    void add(PreviewPart.Key cell) {
        int x = (int) (cell.x - ox), y = (int) (cell.y - oy), z = (int) (cell.z - oz);
        occupied[index(x, y, z)] = true;
    }

    /** 每步只处理一格的六邻面或一个至多 16×16 的矩形；游标跨预算保留。 */
    boolean advance(List<PreviewBackend.Face> faces, PreviewFaceOcclusion occlusion, long deadline) {
        while (maskCursor < volume) {
            if (System.nanoTime() >= deadline) return false;
            int at = maskCursor++;
            if (!occupied[at]) continue;
            int x = at % edge, z = at / edge % edge, y = at / plane;
            if (!occlusion.opaque(new PreviewPart.Key(ox + x, oy + y - 1, oz + z)))
                masks[0][y * plane + z * edge + x] = true;
            if (!occlusion.opaque(new PreviewPart.Key(ox + x, oy + y + 1, oz + z)))
                masks[1][y * plane + z * edge + x] = true;
            if (!occlusion.opaque(new PreviewPart.Key(ox + x, oy + y, oz + z - 1)))
                masks[2][z * plane + y * edge + x] = true;
            if (!occlusion.opaque(new PreviewPart.Key(ox + x, oy + y, oz + z + 1)))
                masks[3][z * plane + y * edge + x] = true;
            if (!occlusion.opaque(new PreviewPart.Key(ox + x - 1, oy + y, oz + z)))
                masks[4][x * plane + y * edge + z] = true;
            if (!occlusion.opaque(new PreviewPart.Key(ox + x + 1, oy + y, oz + z)))
                masks[5][x * plane + y * edge + z] = true;
        }
        while (side < 6) {
            if (System.nanoTime() >= deadline) return false;
            if (cursor == volume) {
                side++;
                cursor = 0;
                continue;
            }
            boolean[] mask = masks[side];
            int at = cursor++;
            if (!mask[at]) continue;
            int u = at % edge, v = at / edge % edge, slice = at / plane;
            int width = 1, height = 1;
            while (u + width < edge && mask[at + width]) width++;
            rows: while (v + height < edge) {
                for (int du = 0; du < width; du++) if (!mask[at + height * edge + du]) break rows;
                height++;
            }
            for (int dv = 0; dv < height; dv++) for (int du = 0; du < width; du++) mask[at + dv * edge + du] = false;
            faces.add(face(side, slice, u, v, width, height));
        }
        return true;
    }

    private PreviewBackend.Face face(int direction, int slice, int u, int v, int width, int height) {
        long x, y, z;
        int sx, sy, sz;
        if (direction < 2) {
            x = ox + u;
            y = oy + slice;
            z = oz + v;
            sx = width;
            sy = 1;
            sz = height;
        } else if (direction < 4) {
            x = ox + u;
            y = oy + v;
            z = oz + slice;
            sx = width;
            sy = height;
            sz = 1;
        } else {
            x = ox + slice;
            y = oy + v;
            z = oz + u;
            sx = 1;
            sy = height;
            sz = width;
        }
        double[] vertices = new double[12];
        for (int i = 0; i < 4; i++) {
            vertices[i * 3] = x + corners[direction][i * 3] * sx;
            vertices[i * 3 + 1] = y + corners[direction][i * 3 + 1] * sy;
            vertices[i * 3 + 2] = z + corners[direction][i * 3 + 2] * sz;
        }
        // 代表格只为面保留定位；Mesh.cells 由 Builder 保存所有实际占位格。
        return new PreviewBackend.Face(vertices, null, true, new PreviewPart.Key(x, y, z), null);
    }

    private int index(int x, int y, int z) {
        return y * plane + z * edge + x;
    }
}
