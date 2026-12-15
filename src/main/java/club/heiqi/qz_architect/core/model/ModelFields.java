package club.heiqi.qz_architect.core.model;

import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;

/** 常量在编译期折叠；位置、序号等字段由实际消费它的点集或格位提供上下文。 */
final class ModelFields {
    static final class Constant implements ModelField {
        final double number;

        Constant(double number) {
            this.number = checked(number);
        }

        @Override
        public double value(int x, int y, int z, long index) {
            return number;
        }
    }

    private ModelFields() {}

    static ModelField literal(ModelOp.Kind kind, String text) {
        double number;
        try {
            number = Double.parseDouble(text);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("请输入有效数值");
        }
        if (kind == ModelOp.Kind.BOOLEAN && number != 0 && number != 1) {
            throw new IllegalArgumentException("开关仅接受 0 或 1");
        }
        if (kind == ModelOp.Kind.MATERIAL && (number != Math.rint(number) || number < 0 || number > 255)) {
            throw new IllegalArgumentException("材料编号应为 0 到 255 的整数");
        }
        return new Constant(number);
    }

    private static double checked(double number) {
        if (!Double.isFinite(number)) throw new IllegalArgumentException("字段计算溢出");
        return number;
    }

    static ModelField apply(ModelOp op, ModelField[] args, int dx, int dz) {
        switch (op) {
            case SITE_WIDTH:
                return new Constant(Math.abs((long) dx) + 1);
            case SITE_DEPTH:
                return new Constant(Math.abs((long) dz) + 1);
            case SITE_DX:
                return new Constant(dx);
            case SITE_DZ:
                return new Constant(dz);
            case SITE_LENGTH:
            case SITE_RADIUS:
                return new Constant(ModelSite.length(dx, dz));
            case SITE_TURNS:
                return new Constant(ModelPoints.direction(dx, dz));
            case X:
                return (x, y, z, i) -> x;
            case Y:
                return (x, y, z, i) -> y;
            case Z:
                return (x, y, z, i) -> z;
            case INDEX:
                return (x, y, z, i) -> i;
            case DISTANCE:
                return (x, y, z, i) -> checked(Math.hypot(Math.hypot(x - args[0].value(x, y, z, i),
                    z - args[2].value(x, y, z, i)), y - args[1].value(x, y, z, i)));
            case NOISE:
                return (x, y, z, i) -> noise(x, y, z, args[0].value(x, y, z, i),
                    Math.round(args[1].value(x, y, z, i)));
            default:
                ModelField result = operation(op, args);
                for (ModelField arg : args) {
                    if (!(arg instanceof Constant)) return result;
                }
                return new Constant(result.value(0, 0, 0, 0));
        }
    }

    private static ModelField operation(ModelOp op, ModelField[] args) {
        ModelField first = args[0];
        switch (op) {
            case VALUE:
            case MATERIAL:
                return first;
            case SWITCH:
            case SWITCH_MATERIAL:
                return (x, y, z, i) -> args[first.value(x, y, z, i) != 0 ? 1 : 2].value(x, y, z, i);
            case FLOOR_VALUE:
                return unary(first, Math::floor);
            case ABS:
                return unary(first, Math::abs);
            case SIN:
                return unary(first, Math::sin);
            case COS:
                return unary(first, Math::cos);
            case NOT:
                return unary(first, a -> a == 0 ? 1 : 0);
            default:
                return binary(first, args[1], arithmetic(op));
        }
    }

    private static ModelField unary(ModelField field, DoubleUnaryOperator operation) {
        return (x, y, z, i) -> checked(operation.applyAsDouble(field.value(x, y, z, i)));
    }

    private static ModelField binary(ModelField left, ModelField right, DoubleBinaryOperator operation) {
        return (x, y, z, i) -> checked(operation.applyAsDouble(left.value(x, y, z, i), right.value(x, y, z, i)));
    }

    private static DoubleBinaryOperator arithmetic(ModelOp op) {
        switch (op) {
            case ADD:
                return (a, b) -> a + b;
            case SUBTRACT_VALUE:
                return (a, b) -> a - b;
            case MULTIPLY:
                return (a, b) -> a * b;
            case DIVIDE:
                return (a, b) -> b == 0 ? 0 : a / b;
            case MODULO:
                return (a, b) -> b == 0 ? 0 : (a % b + b) % b;
            case MIN:
                return Math::min;
            case MAX:
                return Math::max;
            case EQUAL:
                return (a, b) -> a == b ? 1 : 0;
            case GREATER:
                return (a, b) -> a > b ? 1 : 0;
            case LESS:
                return (a, b) -> a < b ? 1 : 0;
            case AND:
                return (a, b) -> a != 0 && b != 0 ? 1 : 0;
            case OR:
                return (a, b) -> a != 0 || b != 0 ? 1 : 0;
            default:
                throw new IllegalArgumentException("不支持的字段运算：" + op);
        }
    }

    // 不使用全局随机序列，预览抽样、乱序查询和最终写页必须得到同一个值。
    private static double noise(double x, double y, double z, double scale, long seed) {
        scale = Math.max(1, Math.abs(scale));
        x /= scale;
        y /= scale;
        z /= scale;
        long a = (long) Math.floor(x);
        long b = (long) Math.floor(y);
        long c = (long) Math.floor(z);
        double s = smooth(x - a);
        double t = smooth(y - b);
        double u = smooth(z - c);
        return mix(plane(a, b, c, seed, s, t), plane(a, b, c + 1, seed, s, t), u);
    }

    private static double plane(long x, long y, long z, long seed, double s, double t) {
        return mix(mix(random(x, y, z, seed), random(x + 1, y, z, seed), s),
            mix(random(x, y + 1, z, seed), random(x + 1, y + 1, z, seed), s), t);
    }

    private static double random(long x, long y, long z, long seed) {
        long bits = x * 0x9E3779B97F4A7C15L + y * 0xD1B54A32D192ED03L + z * 0xABC98388FB8FAC03L + seed;
        bits = (bits ^ (bits >>> 30)) * 0xBF58476D1CE4E5B9L;
        bits = (bits ^ (bits >>> 27)) * 0x94D049BB133111EBL;
        return ((bits ^ (bits >>> 31)) >>> 11) * 0x1.0p-53;
    }

    private static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }

    private static double mix(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
