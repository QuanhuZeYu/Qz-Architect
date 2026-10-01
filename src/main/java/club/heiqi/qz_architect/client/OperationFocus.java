package club.heiqi.qz_architect.client;

import java.util.Objects;

/** 一个客户端操作的稳定关注对象；进度帧不会改变它。 */
public final class OperationFocus {
    public enum Kind { CAPTURE, BUILD, MOVE }

    private final Kind kind;
    private final long projectionId;

    private OperationFocus(Kind kind, long projectionId) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.projectionId = projectionId;
    }

    public static OperationFocus capture(long projectionId) { return new OperationFocus(Kind.CAPTURE, projectionId); }
    public static OperationFocus build(long projectionId) { return new OperationFocus(Kind.BUILD, projectionId); }
    public static OperationFocus move(long projectionId) { return new OperationFocus(Kind.MOVE, projectionId); }

    public Kind getKind() { return kind; }
    public long getProjectionId() { return projectionId; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof OperationFocus)) return false;
        OperationFocus that = (OperationFocus) other;
        return kind == that.kind && projectionId == that.projectionId;
    }

    @Override
    public int hashCode() { return Objects.hash(kind, Long.valueOf(projectionId)); }

    @Override
    public String toString() { return "OperationFocus{" + kind + ", " + projectionId + '}'; }
}
