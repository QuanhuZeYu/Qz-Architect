package club.heiqi.qz_architect.blueprint.adapter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 转换结果只描述数据；有损映射须由核心另行授权，不能作为默认成功。 */
public final class ConversionResult<T> {
    public enum Kind { UNCLAIMED, SUPPORTED, UNSUPPORTED, LOSSY, FAILED }
    private final Kind kind;
    private final T value;
    private final String diagnostic;
    private final List<ContentId> losses;
    private final Throwable cause;

    private ConversionResult(Kind kind, T value, String diagnostic, List<ContentId> losses, Throwable cause) {
        this.kind = kind;
        this.value = value;
        this.diagnostic = diagnostic;
        this.losses = losses;
        this.cause = cause;
    }
    public static <T> ConversionResult<T> unclaimed() {
        return new ConversionResult<T>(Kind.UNCLAIMED, null, "", Collections.<ContentId>emptyList(), null);
    }
    public static <T> ConversionResult<T> supported(T value) {
        return new ConversionResult<T>(Kind.SUPPORTED, Objects.requireNonNull(value, "value"), "",
            Collections.<ContentId>emptyList(), null);
    }
    public static <T> ConversionResult<T> unsupported(String reason) {
        return new ConversionResult<T>(Kind.UNSUPPORTED, null, reason(reason), Collections.<ContentId>emptyList(), null);
    }
    public static <T> ConversionResult<T> lossy(T value, List<ContentId> losses, String reason) {
        List<ContentId> copy = new ArrayList<ContentId>(losses);
        if (copy.isEmpty()) throw new IllegalArgumentException("Lossy conversion must identify lost semantics");
        for (ContentId loss : copy) Objects.requireNonNull(loss, "loss");
        return new ConversionResult<T>(Kind.LOSSY, Objects.requireNonNull(value, "value"), reason(reason),
            Collections.unmodifiableList(copy), null);
    }
    public static <T> ConversionResult<T> failed(Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        return new ConversionResult<T>(Kind.FAILED, null, cause.toString(), Collections.<ContentId>emptyList(), cause);
    }
    public Kind kind() { return kind; }
    public T value() {
        if (value == null) throw new IllegalStateException("Conversion has no value: " + kind);
        return value;
    }
    public String diagnostic() { return diagnostic; }
    public List<ContentId> losses() { return losses; }
    public Throwable cause() { return cause; }
    private static String reason(String reason) {
        if (reason == null || reason.isEmpty()) throw new IllegalArgumentException("Missing conversion diagnostic");
        return reason;
    }
}
