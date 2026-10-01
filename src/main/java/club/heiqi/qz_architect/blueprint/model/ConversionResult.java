package club.heiqi.qz_architect.blueprint.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 语义迁移的封闭结果；只有 UNCLAIMED 可以继续尝试其它候选。 */
public final class ConversionResult<T> {
    public enum Kind { UNCLAIMED, SUPPORTED, UNSUPPORTED, LOSSY, FAILED }

    private final Kind kind;
    private final T value;
    private final T original;
    private final String diagnostic;
    private final List<ContentId> losses;
    private final Throwable cause;

    private ConversionResult(Kind kind, T value, T original, String diagnostic, List<ContentId> losses,
        Throwable cause) {
        this.kind = kind;
        this.value = value;
        this.original = original;
        this.diagnostic = diagnostic;
        this.losses = Collections.unmodifiableList(new ArrayList<ContentId>(losses));
        this.cause = cause;
    }

    public static <T> ConversionResult<T> unclaimed() {
        return new ConversionResult<T>(Kind.UNCLAIMED, null, null, "", Collections.<ContentId>emptyList(), null);
    }
    public static <T> ConversionResult<T> supported(T value) {
        return new ConversionResult<T>(Kind.SUPPORTED, Objects.requireNonNull(value, "value"), null, "",
            Collections.<ContentId>emptyList(), null);
    }
    public static <T> ConversionResult<T> unsupported(T original, String reason) {
        return new ConversionResult<T>(Kind.UNSUPPORTED, null, Objects.requireNonNull(original, "original"),
            required(reason), Collections.<ContentId>emptyList(), null);
    }
    public static <T> ConversionResult<T> unsupported(String reason) {
        return new ConversionResult<T>(Kind.UNSUPPORTED, null, null, required(reason),
            Collections.<ContentId>emptyList(), null);
    }
    public static <T> ConversionResult<T> lossy(T value, List<ContentId> losses, String reason) {
        ArrayList<ContentId> copy = new ArrayList<ContentId>(Objects.requireNonNull(losses, "losses"));
        if (copy.isEmpty()) throw new IllegalArgumentException("Lossy conversion must identify lost semantics");
        for (ContentId loss : copy) Objects.requireNonNull(loss, "loss");
        return new ConversionResult<T>(Kind.LOSSY, Objects.requireNonNull(value, "value"), null, required(reason), copy, null);
    }
    public static <T> ConversionResult<T> failed(T original, Throwable cause) {
        return new ConversionResult<T>(Kind.FAILED, null, original, causeText(cause),
            Collections.<ContentId>emptyList(), Objects.requireNonNull(cause, "cause"));
    }
    public static <T> ConversionResult<T> failed(Throwable cause) {
        return failed(null, cause);
    }

    public Kind kind() { return kind; }
    public T value() {
        if (value == null) throw new IllegalStateException("Conversion has no value: " + kind);
        return value;
    }
    public T original() { return original; }
    public String diagnostic() { return diagnostic; }
    public List<ContentId> losses() { return losses; }
    public Throwable cause() { return cause; }

    private static String required(String value) {
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("Missing conversion diagnostic");
        return value;
    }
    private static String causeText(Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        return cause.toString();
    }
}
