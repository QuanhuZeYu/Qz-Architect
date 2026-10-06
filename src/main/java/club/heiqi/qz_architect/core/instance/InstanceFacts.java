package club.heiqi.qz_architect.core.instance;

import java.util.Objects;
import java.util.UUID;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 仅当前实例事实；内容不可变，实例身份与蓝图身份分开。临时交互和试调不属于保存记录。 */
public final class InstanceFacts {
    public enum Type { SURVIVAL, CREATIVE }
    public enum Phase { ADJUSTING, FIXED }
    public enum Scan { NOT_REQUESTED, AWAITING_IMPLEMENTATION, STOPPED, RUNNING, COMPLETE, FAILED, STOPPING }
    public enum Display { TERRAIN, PER_BLOCK }
    public final UUID id, owner;
    public final BlueprintIdentity content;
    public final int dimension;
    public final long sizeX, sizeY, sizeZ, revision;
    public final Type type;
    public final Phase phase;
    public final Scan scan;
    public final SpatialTransform transform;
    public final Display display;
    public final float opacity;
    public final String contentProblem;

    public InstanceFacts(UUID id, UUID owner, BlueprintIdentity content, int dimension, long sx, long sy, long sz,
        long revision, Type type, Phase phase, Scan scan, SpatialTransform transform, Display display,
        float opacity, String contentProblem) {
        if (sx <= 0 || sy <= 0 || sz <= 0 || revision <= 0) throw new IllegalArgumentException("非法实例尺寸或版本");
        if (!Float.isFinite(opacity) || opacity < 0 || opacity > 1) throw new IllegalArgumentException("透明度须为0..1");
        if ((phase == Phase.ADJUSTING) != (scan == Scan.NOT_REQUESTED)) throw new IllegalArgumentException("实例阶段与扫描事实矛盾");
        this.id=Objects.requireNonNull(id); this.owner=Objects.requireNonNull(owner); this.content=Objects.requireNonNull(content);
        this.dimension=dimension; sizeX=sx; sizeY=sy; sizeZ=sz; this.revision=revision; this.type=Objects.requireNonNull(type);
        this.phase=Objects.requireNonNull(phase); this.scan=Objects.requireNonNull(scan); this.transform=Objects.requireNonNull(transform);
        this.display=Objects.requireNonNull(display); this.opacity=opacity; this.contentProblem=contentProblem;
    }
    InstanceFacts next(SpatialTransform transform, Phase phase, Scan scan, Display display, float opacity, String problem) {
        return new InstanceFacts(id, owner, content, dimension, sizeX, sizeY, sizeZ, Math.incrementExact(revision), type,
            phase, scan, transform, display, opacity, problem);
    }
    public boolean contentAvailable() { return contentProblem == null; }
}
