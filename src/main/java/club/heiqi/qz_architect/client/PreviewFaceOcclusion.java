package club.heiqi.qz_architect.client;

import java.util.Map;

/** 构建期标记边界面的遮挡邻格；完成事实更新时复用材质与顶点，过滤绘制索引。 */
final class PreviewFaceOcclusion {

    private final Map<PreviewPart.Key, Boolean> opaque;

    /** 遮挡由实际外观解释结果提供：占位是完整盒体，正常模型沿用自身实心属性。 */
    PreviewFaceOcclusion(Map<PreviewPart.Key, Boolean> opaque) {
        this.opaque = opaque;
    }

    boolean opaque(PreviewPart.Key cell) {
        return Boolean.TRUE.equals(opaque.get(cell));
    }

    PreviewPart.Key neighbor(PreviewBackend.Face face) {
        PreviewPart.Key cell = face.cell;
        if (cell == null) return null;
        double[] v = face.vertices;
        for (int axis = 0; axis < 3; axis++) {
            long origin = axis == 0 ? cell.x : axis == 1 ? cell.y : cell.z;
            double plane = v[axis];
            if (plane != origin && plane != origin + 1) continue;
            if (v[3 + axis] != plane || v[6 + axis] != plane || v[9 + axis] != plane) continue;
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            if (!withinCell(v, a, cell) || !withinCell(v, b, cell)) continue;
            double normal = (v[3 + a] - v[a]) * (v[6 + b] - v[b]) - (v[3 + b] - v[b]) * (v[6 + a] - v[a]);
            int direction = plane == origin ? -1 : 1;
            // 只裁剪朝邻格的格位边界面；盒内面、交叉面和反向面保留。
            if (normal * direction <= 0) continue;
            PreviewPart.Key neighbor = new PreviewPart.Key(
                cell.x + (axis == 0 ? direction : 0),
                cell.y + (axis == 1 ? direction : 0),
                cell.z + (axis == 2 ? direction : 0));
            return opaque(neighbor) ? neighbor : null;
        }
        return null;
    }

    private static boolean withinCell(double[] vertices, int axis, PreviewPart.Key cell) {
        long origin = axis == 0 ? cell.x : axis == 1 ? cell.y : cell.z;
        for (int vertex = 0; vertex < 4; vertex++) {
            double value = vertices[vertex * 3 + axis];
            if (value < origin || value > origin + 1) return false;
        }
        return true;
    }
}
