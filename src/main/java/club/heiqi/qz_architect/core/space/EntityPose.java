package club.heiqi.qz_architect.core.space;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 连续位置与正交姿态；三轴保留镜像手性，宿主的 yaw/pitch 编码只是一个输出能力。 */
public final class EntityPose {

    private EntityPose() {}

    public static SemanticValue from(double x, double y, double z, float yaw, float pitch) {
        double yAngle = Math.toRadians(yaw), pAngle = Math.toRadians(pitch), sy = Math.sin(yAngle),
            cy = Math.cos(yAngle), sp = Math.sin(pAngle), cp = Math.cos(pAngle);
        return pose(
            new double[] { x, y, z },
            new double[] { cy, 0, sy },
            new double[] { -sy * sp, cp, cy * sp },
            new double[] { -sy * cp, -sp, cy * cp });
    }

    public static SemanticValue transform(SemanticValue pose, SpatialTransform transform) throws IOException {
        double[] point = position(pose), right = right(pose), up = up(pose), forward = forward(pose);
        return pose(
            transform.point(point[0], point[1], point[2]),
            transform.direction(right[0], right[1], right[2]),
            transform.direction(up[0], up[1], up[2]),
            transform.direction(forward[0], forward[1], forward[2]));
    }

    public static SemanticValue fromRecord(SemanticValue value) throws IOException {
        SemanticValue pose = SemanticFields.get(value, "pose");
        if (pose == null) pose = SemanticFields.get(SemanticFields.get(value, "data"), "pose");
        if (pose != null) {
            validate(pose);
            return pose;
        }
        return from(
            number(value, "x", SemanticValue.Type.DOUBLE),
            number(value, "y", SemanticValue.Type.DOUBLE),
            number(value, "z", SemanticValue.Type.DOUBLE),
            (float) number(value, "yaw", SemanticValue.Type.FLOAT),
            (float) number(value, "pitch", SemanticValue.Type.FLOAT));
    }

    public static double[] position(SemanticValue pose) throws IOException {
        return vector(pose, "position");
    }

    public static double[] right(SemanticValue pose) throws IOException {
        return vector(pose, "right");
    }

    public static double[] up(SemanticValue pose) throws IOException {
        return vector(pose, "up");
    }

    public static double[] forward(SemanticValue pose) throws IOException {
        return vector(pose, "forward");
    }

    public static double[] vertex(SemanticValue pose, double x, double y, double z) throws IOException {
        double[] point = position(pose), right = right(pose), up = up(pose), forward = forward(pose);
        for (int axis = 0; axis < 3; axis++) point[axis] += right[axis] * x + up[axis] * y + forward[axis] * z;
        return point;
    }

    /** null 表示目标含 roll 或反射，当前仅 yaw/pitch 的宿主无法表达。 */
    public static float[] yawPitch(SemanticValue pose) throws IOException {
        validate(pose);
        double[] forward = forward(pose), right = right(pose);
        if (Math.abs(right[1]) > 1e-8) return null;
        float yaw = (float) Math.toDegrees(Math.atan2(right[2], right[0]));
        double radians = Math.toRadians(yaw),
            horizontal = -Math.sin(radians) * forward[0] + Math.cos(radians) * forward[2];
        float pitch = (float) Math.toDegrees(Math.atan2(-forward[1], horizontal));
        SemanticValue expected = from(0, 0, 0, yaw, pitch);
        if (!near(right(pose), right(expected)) || !near(up(pose), up(expected)) || !near(forward, forward(expected)))
            return null;
        return new float[] { yaw, pitch };
    }

    /** 水平车辆共同编码：严格拒绝任意非零倾斜与反射，水平yaw沿既有浮点编码。
     * 旧记录的等价yaw可能具有不同三角函数尾数，不能用三轴逐double相等判定可编码性。 */
    public static float horizontalHeading(SemanticValue pose) throws IOException {
        double[] right = right(pose), up = up(pose), forward = forward(pose);
        if (right[1] != 0 || forward[1] != 0 || up[0] != 0 || up[1] != 1 || up[2] != 0
            || forward[0] != -right[2] || forward[2] != right[0])
            throw new IOException("车辆仅支持可精确表达的水平静止姿态");
        float[] angles = yawPitch(pose);
        if (angles == null || angles[1] != 0) throw new IOException("车辆仅支持可精确表达的水平静止姿态");
        return angles[0];
    }

    private static void validate(SemanticValue pose) throws IOException {
        position(pose);
        double[] a = right(pose), b = up(pose), c = forward(pose);
        if (Math.abs(dot(a, a) - 1) > 1e-8 || Math.abs(dot(b, b) - 1) > 1e-8
            || Math.abs(dot(c, c) - 1) > 1e-8
            || Math.abs(dot(a, b)) > 1e-8
            || Math.abs(dot(a, c)) > 1e-8
            || Math.abs(dot(b, c)) > 1e-8) throw new IOException("实体姿态不是正交单位基底");
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static boolean near(double[] a, double[] b) {
        for (int i = 0; i < 3; i++) if (Math.abs(a[i] - b[i]) > 1e-6) return false;
        return true;
    }

    private static SemanticValue pose(double[] position, double[] right, double[] up, double[] forward) {
        return SemanticValue.properties(
            SemanticValue.property("position", value(position)),
            SemanticValue.property("right", value(right)),
            SemanticValue.property("up", value(up)),
            SemanticValue.property("forward", value(forward)));
    }

    private static SemanticValue value(double[] vector) {
        List<SemanticValue> values = new ArrayList<>();
        for (double value : vector) {
            if (!Double.isFinite(value)) throw new IllegalArgumentException("实体姿态包含非有限值");
            values.add(SemanticValue.doubleBits(Double.doubleToRawLongBits(value)));
        }
        return SemanticValue.list(values);
    }

    private static double[] vector(SemanticValue pose, String key) throws IOException {
        SemanticValue value = SemanticFields.get(pose, key);
        if (value == null || value.type != SemanticValue.Type.LIST
            || value.list()
                .size() != 3)
            throw new IOException("实体姿态缺少三轴：" + key);
        double[] result = new double[3];
        for (int i = 0; i < 3; i++) {
            SemanticValue axis = value.list()
                .get(i);
            if (axis.type != SemanticValue.Type.DOUBLE) throw new IOException("实体姿态轴需要DOUBLE：" + key);
            result[i] = Double.longBitsToDouble(axis.bits());
            if (!Double.isFinite(result[i])) throw new IOException("实体姿态包含非有限值");
        }
        return result;
    }

    private static double number(SemanticValue value, String key, SemanticValue.Type type) throws IOException {
        SemanticValue axis = SemanticFields.get(value, key);
        if (axis == null || axis.type != type) throw new IOException("实体正式位置/朝向类型错误：" + key);
        double result = type == SemanticValue.Type.FLOAT ? Float.intBitsToFloat((int) axis.bits())
            : Double.longBitsToDouble(axis.bits());
        if (!Double.isFinite(result)) throw new IOException("实体位置/朝向不是有限值");
        return result;
    }
}
