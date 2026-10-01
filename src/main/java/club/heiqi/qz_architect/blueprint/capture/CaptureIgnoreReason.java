package club.heiqi.qz_architect.blueprint.capture;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** 明确说明为何未把一个位置解释为可执行内容，并保留原始观察值。 */
public final class CaptureIgnoreReason {
    public enum Kind { UNKNOWN_SCHEMA, UNDETERMINED_FLUID, UNSUPPORTED, READ_FAILURE }

    private final Kind kind;
    private final BlueprintContent originalContent;
    private final String cause;

    private CaptureIgnoreReason(Kind kind, BlueprintContent originalContent, String cause) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.originalContent = originalContent;
        if (cause == null || cause.isEmpty()) throw new IllegalArgumentException("cause must not be empty");
        this.cause = cause;
    }

    public static CaptureIgnoreReason unknownSchema(BlueprintContent originalContent, String cause) {
        return new CaptureIgnoreReason(Kind.UNKNOWN_SCHEMA, originalContent, cause);
    }
    public static CaptureIgnoreReason undeterminedFluid(BlueprintContent originalContent, String cause) {
        return new CaptureIgnoreReason(Kind.UNDETERMINED_FLUID, originalContent, cause);
    }
    public static CaptureIgnoreReason unsupported(BlueprintContent originalContent, String cause) {
        return new CaptureIgnoreReason(Kind.UNSUPPORTED, originalContent, cause);
    }
    public static CaptureIgnoreReason readFailure(String cause) {
        return new CaptureIgnoreReason(Kind.READ_FAILURE, null, cause);
    }

    public Kind kind() { return kind; }
    public BlueprintContent originalContent() { return originalContent; }
    public String cause() { return cause; }
    public Kind getKind() { return kind; }
    public BlueprintContent getOriginalContent() { return originalContent; }
    public String getCause() { return cause; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof CaptureIgnoreReason)) return false;
        CaptureIgnoreReason that = (CaptureIgnoreReason) other;
        return kind == that.kind && Objects.equals(originalContent, that.originalContent) && cause.equals(that.cause);
    }
    @Override public int hashCode() { return Objects.hash(kind, originalContent, cause); }
}
