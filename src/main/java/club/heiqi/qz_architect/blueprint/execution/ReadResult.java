package club.heiqi.qz_architect.blueprint.execution;

import java.util.Objects;

/**
 * 异步读取的一次完成事实：成功（携带不可变值）、失败（携带原因）或取消，三态恰一。
 * 成功值是封闭后的不可变数据，不是活对象；失败与取消不携带值。
 */
public final class ReadResult<T> {
    public enum Kind { SUCCEEDED, FAILED, CANCELLED }

    private final Kind kind;
    private final T value;
    private final Throwable failure;

    private ReadResult(Kind kind, T value, Throwable failure) {
        this.kind = kind;
        this.value = value;
        this.failure = failure;
    }

    public static <T> ReadResult<T> succeeded(T value) {
        return new ReadResult<T>(Kind.SUCCEEDED, Objects.requireNonNull(value, "value"), null);
    }

    public static <T> ReadResult<T> failed(Throwable failure) {
        return new ReadResult<T>(Kind.FAILED, null, Objects.requireNonNull(failure, "failure"));
    }

    public static <T> ReadResult<T> cancelled() {
        return new ReadResult<T>(Kind.CANCELLED, null, null);
    }

    public Kind kind() { return kind; }

    public T value() {
        if (kind != Kind.SUCCEEDED) throw new IllegalStateException("Read did not succeed: " + kind);
        return value;
    }

    public Throwable failure() {
        if (kind != Kind.FAILED) throw new IllegalStateException("Read did not fail: " + kind);
        return failure;
    }
}
