package club.heiqi.qz_architect.blueprint.capture;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;

/** 单个局部位置的守恒观察结果。 */
public final class CaptureCell {
    public enum Kind { OBSERVED, UNOBSERVED, IGNORED }

    private final long localIndex;
    private final Kind kind;
    private final BlueprintContent content;
    private final String cause;
    private final CaptureIgnoreReason reason;

    private CaptureCell(long localIndex, Kind kind, BlueprintContent content, String cause,
        CaptureIgnoreReason reason) {
        if (localIndex < 0L) throw new IllegalArgumentException("localIndex must not be negative");
        this.localIndex = localIndex;
        this.kind = Objects.requireNonNull(kind, "kind");
        this.content = content;
        this.cause = cause;
        this.reason = reason;
    }

    public static CaptureCell observed(long localIndex, BlueprintContent content) {
        return new CaptureCell(localIndex, Kind.OBSERVED, Objects.requireNonNull(content, "content"), null, null);
    }
    public static CaptureCell unobserved(long localIndex, String cause) {
        return new CaptureCell(localIndex, Kind.UNOBSERVED, null, required(cause), null);
    }
    public static CaptureCell ignored(long localIndex, CaptureIgnoreReason reason) {
        return new CaptureCell(localIndex, Kind.IGNORED, null, null, Objects.requireNonNull(reason, "reason"));
    }

    public long localIndex() { return localIndex; }
    public Kind kind() { return kind; }
    public BlueprintContent content() {
        if (kind != Kind.OBSERVED) throw new IllegalStateException("Cell has no observed content: " + kind);
        return content;
    }
    public String cause() {
        if (kind != Kind.UNOBSERVED) throw new IllegalStateException("Cell has no unobserved cause: " + kind);
        return cause;
    }
    public CaptureIgnoreReason reason() {
        if (kind != Kind.IGNORED) throw new IllegalStateException("Cell has no ignore reason: " + kind);
        return reason;
    }

    /** 可直接用于诊断的状态文本；未知和未观察不会伪装成空气。 */
    public String diagnostic() {
        if (kind == Kind.OBSERVED) return "observed";
        if (kind == Kind.UNOBSERVED) return "unobserved: " + cause;
        return "ignored " + reason.kind() + ": " + reason.cause();
    }

    /** 只有已观察或明确保留原内容的忽略单元才有来源快照。 */
    public SourceManifest source() {
        if (kind == Kind.OBSERVED) return content.source();
        if (kind == Kind.IGNORED && reason.originalContent() != null) return reason.originalContent().source();
        return SourceManifest.unknown();
    }
    public long getLocalIndex() { return localIndex; }
    public Kind getKind() { return kind; }
    public BlueprintContent getContent() { return content(); }
    public String getCause() { return cause(); }
    public CaptureIgnoreReason getReason() { return reason(); }
    public String getDiagnostic() { return diagnostic(); }
    public SourceManifest getSource() { return source(); }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof CaptureCell)) return false;
        CaptureCell that = (CaptureCell) other;
        return localIndex == that.localIndex && kind == that.kind
            && Objects.equals(content, that.content) && Objects.equals(cause, that.cause)
            && Objects.equals(reason, that.reason);
    }
    @Override public int hashCode() { return Objects.hash(localIndex, kind, content, cause, reason); }

    private static String required(String value) {
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("cause must not be empty");
        return value;
    }
}
