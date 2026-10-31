package club.heiqi.qz_architect.client.appearance;

import club.heiqi.qz_architect.client.PreviewPart;

/**
 * 小盒与朝向条消费核心完整 EntityPose；right/up/forward 保留 roll 和镜像手性。
 * 实体和 ItemRenderer 生命周期归宿主，外观占位不限制蓝图共同姿态解释。
 */
public final class EntityAppearance {

    private EntityAppearance() {}

    public static double[] direction(float yaw, float pitch) {
        double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
        return new double[] { -Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p) };
    }

    /** 六面小盒与六面方向条共 12 面，作为独立实体标记与方块格位并列展示。 */
    public static double[] face(PreviewPart.EntityMark entity, int side) {
        boolean marker = side >= 6;
        side %= 6;
        Box box = marker ? new Box(-.025, -.025, .125, .025, .025, .375)
            : new Box(-.125, -.125, -.125, .125, .125, .125);
        double[] vertices = box.face(side, "north");
        try {
            for (int i = 0; i < 4; i++) {
                double[] point = club.heiqi.qz_architect.core.space.EntityPose
                    .vertex(entity.pose, vertices[i * 3], vertices[i * 3 + 1], vertices[i * 3 + 2]);
                for (int axis = 0; axis < 3; axis++) vertices[i * 3 + axis] = point[axis];
            }
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException("实体标记姿态无效 entity=" + entity.id, error);
        }
        return vertices;
    }

    public static String reason(PreviewPart.EntityMark entity) {
        if (entity.problem != null && !entity.problem.isEmpty()) return "实体语义缺口：" + entity.problem + "；显示已解释的完整姿态标记";
        if (!entity.droppedItem) return "未知实体尚无专用外观，显示位置与朝向占位";
        if (entity.item == null) return "掉落物的正式物品身份缺失或超出外观长度预算，显示占位";
        return "掉落物使用位置小盒与朝向条，不还原物品专用模型";
    }

    private static final class Box {

        private static final int[][] CORNERS = { { 0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1 },
            { 0, 1, 1, 1, 1, 1, 1, 1, 0, 0, 1, 0 }, { 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0, 0 },
            { 1, 0, 1, 1, 1, 1, 0, 1, 1, 0, 0, 1 }, { 0, 0, 1, 0, 1, 1, 0, 1, 0, 0, 0, 0 },
            { 1, 0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1 } };

        /** 每盒输出六个四边面，由 backend 回放同一份顶点。 */
        public double[] face(int side, String facing) {
            double[] vertices = new double[12];
            for (int i = 0; i < 4; i++) {
                double[] p = point(CORNERS[side][i * 3], CORNERS[side][i * 3 + 1], CORNERS[side][i * 3 + 2], facing);
                vertices[i * 3] = p[0];
                vertices[i * 3 + 1] = p[1];
                vertices[i * 3 + 2] = p[2];
            }
            return vertices;
        }

        public final double x0, y0, z0, x1, y1, z1;

        Box(double x0, double y0, double z0, double x1, double y1, double z1) {
            this.x0 = x0;
            this.y0 = y0;
            this.z0 = z0;
            this.x1 = x1;
            this.y1 = y1;
            this.z1 = z1;
        }

        /** 北向局部坐标绕格位中心旋转，输出范围限于当前盒体。 */
        public double[] point(double x, double y, double z, String facing) {
            x = x0 + (x1 - x0) * x;
            y = y0 + (y1 - y0) * y;
            z = z0 + (z1 - z0) * z;
            if ("east".equals(facing)) return new double[] { 1 - z, y, x };
            if ("south".equals(facing)) return new double[] { 1 - x, y, 1 - z };
            if ("west".equals(facing)) return new double[] { z, y, 1 - x };
            return new double[] { x, y, z };
        }
    }
}
