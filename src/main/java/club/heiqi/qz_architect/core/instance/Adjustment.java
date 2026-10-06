package club.heiqi.qz_architect.core.instance;

import java.util.Objects;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 输入意图按顺序整体应用；不接受整份旧实例状态覆盖服务端事实。 */
public final class Adjustment {
    public enum Kind { TRANSLATE, ROTATE, MIRROR, MOVE_ANCHOR }
    public final Kind kind;
    public final SpatialTransform.Frame frame;
    public final SpatialTransform.Axis axis;
    public final long x, y, z;
    public final int turns;
    private Adjustment(Kind kind, SpatialTransform.Frame frame, SpatialTransform.Axis axis, long x, long y, long z, int turns) {
        this.kind=kind; this.frame=frame; this.axis=axis; this.x=x; this.y=y; this.z=z; this.turns=turns;
    }
    public static Adjustment translate(long x, long y, long z, SpatialTransform.Frame frame) {
        return new Adjustment(Kind.TRANSLATE, Objects.requireNonNull(frame), null, x, y, z, 0);
    }
    public static Adjustment rotate(SpatialTransform.Axis axis, int turns, SpatialTransform.Frame frame) {
        return new Adjustment(Kind.ROTATE, Objects.requireNonNull(frame), Objects.requireNonNull(axis), 0, 0, 0, turns);
    }
    public static Adjustment mirror(SpatialTransform.Axis axis, SpatialTransform.Frame frame) {
        return new Adjustment(Kind.MIRROR, Objects.requireNonNull(frame), Objects.requireNonNull(axis), 0, 0, 0, 0);
    }
    public static Adjustment move(long x, long y, long z) { return new Adjustment(Kind.MOVE_ANCHOR, null, null, x, y, z, 0); }
    public SpatialTransform apply(SpatialTransform current) {
        switch (kind) {
            case TRANSLATE: return current.translate(x, y, z, frame);
            case ROTATE: return current.rotate(axis, turns, frame);
            case MIRROR: return current.mirror(axis, frame);
            case MOVE_ANCHOR: return current.move(x, y, z);
            default: throw new AssertionError(kind);
        }
    }
}
