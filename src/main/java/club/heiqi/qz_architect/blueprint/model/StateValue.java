package club.heiqi.qz_architect.blueprint.model;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** An immutable, explicitly tagged blueprint state property value. */
public final class StateValue {

    /**
     * 属性种类。<b>ordinal 不是 wire 稳定码</b>（§6.4）：持久化与协议映射一律显式编码
     * （材料身份的映射见 {@code MaterialValueCodec.valueKindCode}），重排或插入本枚举
     * 不得改变既有 wire 码值。
     */
    public enum Kind {
        DIRECTION,
        AXIS,
        DIRECTION_SET,
        DISCRETE_YAW,
        BOOLEAN,
        INTEGER,
        TOKEN
    }

    public enum Direction {
        DOWN(0),
        UP(1),
        NORTH(2),
        SOUTH(3),
        WEST(4),
        EAST(5);

        private final int code;

        Direction(int code) {
            this.code = code;
        }

        public int getCode() {
            return code;
        }

        public static Direction fromCode(int code) {
            switch (code) {
                case 0:
                    return DOWN;
                case 1:
                    return UP;
                case 2:
                    return NORTH;
                case 3:
                    return SOUTH;
                case 4:
                    return WEST;
                case 5:
                    return EAST;
                default:
                    throw new IllegalArgumentException("Unknown direction code: " + code);
            }
        }
    }

    public enum Axis {
        X(0),
        Y(1),
        Z(2);

        private final int code;

        Axis(int code) {
            this.code = code;
        }

        public int getCode() {
            return code;
        }

        public static Axis fromCode(int code) {
            switch (code) {
                case 0:
                    return X;
                case 1:
                    return Y;
                case 2:
                    return Z;
                default:
                    throw new IllegalArgumentException("Unknown axis code: " + code);
            }
        }
    }

    private final Kind kind;
    private final Direction direction;
    private final Axis axis;
    private final long firstNumber;
    private final long secondNumber;
    private final String token;

    private StateValue(
        Kind kind,
        Direction direction,
        Axis axis,
        long firstNumber,
        long secondNumber,
        String token) {
        this.kind = kind;
        this.direction = direction;
        this.axis = axis;
        this.firstNumber = firstNumber;
        this.secondNumber = secondNumber;
        this.token = token;
    }

    public static StateValue direction(Direction direction) {
        return new StateValue(Kind.DIRECTION, Objects.requireNonNull(direction, "direction"), null, 0, 0, null);
    }

    public static StateValue axis(Axis axis) {
        return new StateValue(Kind.AXIS, null, Objects.requireNonNull(axis, "axis"), 0, 0, null);
    }

    public static StateValue directionSet(int mask) {
        if ((mask & ~0x3F) != 0) {
            throw new IllegalArgumentException("Direction mask may only use bits 0 through 5");
        }
        return new StateValue(Kind.DIRECTION_SET, null, null, mask, 0, null);
    }

    public static StateValue discreteYaw(long stepCount, long index) {
        if (stepCount <= 0 || stepCount % 4 != 0) {
            throw new IllegalArgumentException("Discrete yaw step count must be positive and divisible by four");
        }
        if (index < 0 || index >= stepCount) {
            throw new IllegalArgumentException("Discrete yaw index must be within the step count");
        }
        return new StateValue(Kind.DISCRETE_YAW, null, null, stepCount, index, null);
    }

    public static StateValue booleanValue(boolean value) {
        return new StateValue(Kind.BOOLEAN, null, null, value ? 1 : 0, 0, null);
    }

    public static StateValue integer(int value) {
        return new StateValue(Kind.INTEGER, null, null, value, 0, null);
    }

    public static StateValue token(String value) {
        requireStrictUnicode(value, "token");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Token must not be empty");
        }
        return new StateValue(Kind.TOKEN, null, null, 0, 0, value);
    }

    public Kind getKind() {
        return kind;
    }

    public Direction getDirection() {
        requireKind(Kind.DIRECTION);
        return direction;
    }

    public Axis getAxis() {
        requireKind(Kind.AXIS);
        return axis;
    }

    public int getDirectionMask() {
        requireKind(Kind.DIRECTION_SET);
        return (int) firstNumber;
    }

    public boolean containsDirection(Direction candidate) {
        requireKind(Kind.DIRECTION_SET);
        Objects.requireNonNull(candidate, "candidate");
        return (firstNumber & 1L << candidate.getCode()) != 0;
    }

    public long getDiscreteYawStepCount() {
        requireKind(Kind.DISCRETE_YAW);
        return firstNumber;
    }

    public long getDiscreteYawIndex() {
        requireKind(Kind.DISCRETE_YAW);
        return secondNumber;
    }

    public boolean getBoolean() {
        requireKind(Kind.BOOLEAN);
        return firstNumber != 0;
    }

    public int getInteger() {
        requireKind(Kind.INTEGER);
        return (int) firstNumber;
    }

    public String getToken() {
        requireKind(Kind.TOKEN);
        return token;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof StateValue)) {
            return false;
        }
        StateValue that = (StateValue) other;
        return kind == that.kind
            && direction == that.direction
            && axis == that.axis
            && firstNumber == that.firstNumber
            && secondNumber == that.secondNumber
            && Objects.equals(token, that.token);
    }

    @Override
    public int hashCode() {
        int result = kind.ordinal() + 1;
        result = 31 * result + (direction == null ? 0 : direction.getCode() + 1);
        result = 31 * result + (axis == null ? 0 : axis.getCode() + 1);
        result = 31 * result + (int) (firstNumber ^ firstNumber >>> 32);
        result = 31 * result + (int) (secondNumber ^ secondNumber >>> 32);
        result = 31 * result + (token == null ? 0 : token.hashCode());
        return result;
    }

    @Override
    public String toString() {
        switch (kind) {
            case DIRECTION:
                return "DIRECTION(" + direction + ')';
            case AXIS:
                return "AXIS(" + axis + ')';
            case DIRECTION_SET:
                return "DIRECTION_SET(" + firstNumber + ')';
            case DISCRETE_YAW:
                return "DISCRETE_YAW(" + firstNumber + ',' + secondNumber + ')';
            case BOOLEAN:
                return "BOOLEAN(" + (firstNumber != 0) + ')';
            case INTEGER:
                return "INTEGER(" + firstNumber + ')';
            case TOKEN:
                return "TOKEN(" + token + ')';
            default:
                throw new AssertionError(kind);
        }
    }

    static String requireStrictUnicode(String value, String name) {
        Objects.requireNonNull(value, name);
        try {
            StandardCharsets.UTF_8
                .newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(value));
        } catch (CharacterCodingException exception) {
            throw new IllegalArgumentException(name + " is not well-formed Unicode", exception);
        }
        return value;
    }

    private void requireKind(Kind expected) {
        if (kind != expected) {
            throw new IllegalStateException("Expected " + expected + " but value is " + kind);
        }
    }
}
