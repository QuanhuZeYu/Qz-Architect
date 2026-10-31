package club.heiqi.qz_architect.core.instance;

import java.util.Objects;
import java.util.UUID;

import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 实例的不可变身份、变换与持久配置；施工作业的运行事实归 ConstructionStatus。 */
public final class InstanceFacts {

    public enum Display {
        TERRAIN,
        PER_BLOCK
    }

    public final UUID id, owner;
    public final BlueprintIdentity content;
    public final int dimension;
    public final long sizeX, sizeY, sizeZ, revision;
    public final SpatialTransform transform;
    public final Display display;
    public final float opacity;
    public final String contentProblem;
    public final ConstructionConfig construction;

    public InstanceFacts(UUID id, UUID owner, BlueprintIdentity content, int dimension, long sx, long sy, long sz,
        long revision, SpatialTransform transform, Display display, float opacity, String contentProblem) {
        this(
            id,
            owner,
            content,
            dimension,
            sx,
            sy,
            sz,
            revision,
            transform,
            display,
            opacity,
            contentProblem,
            ConstructionConfig.defaults());
    }

    public InstanceFacts(UUID id, UUID owner, BlueprintIdentity content, int dimension, long sx, long sy, long sz,
        long revision, SpatialTransform transform, Display display, float opacity, String contentProblem,
        ConstructionConfig construction) {
        if (sx <= 0 || sy <= 0 || sz <= 0 || revision <= 0) throw new IllegalArgumentException("非法实例尺寸或版本");
        if (!Float.isFinite(opacity) || opacity < 0 || opacity > 1) throw new IllegalArgumentException("透明度须为0..1");
        this.id = Objects.requireNonNull(id);
        this.owner = Objects.requireNonNull(owner);
        this.content = Objects.requireNonNull(content);
        this.dimension = dimension;
        sizeX = sx;
        sizeY = sy;
        sizeZ = sz;
        this.revision = revision;
        this.transform = Objects.requireNonNull(transform);
        this.display = Objects.requireNonNull(display);
        this.opacity = opacity;
        this.contentProblem = contentProblem;
        this.construction = Objects.requireNonNull(construction);
    }

    /** 配置保存只推进实例版本，作业互斥由宿主按当前施工事实裁决。 */
    public InstanceFacts construction(ConstructionConfig config) {
        return new InstanceFacts(
            id,
            owner,
            content,
            dimension,
            sizeX,
            sizeY,
            sizeZ,
            Math.incrementExact(revision),
            transform,
            display,
            opacity,
            contentProblem,
            config);
    }

    public InstanceFacts transform(SpatialTransform next) {
        return new InstanceFacts(
            id,
            owner,
            content,
            dimension,
            sizeX,
            sizeY,
            sizeZ,
            Math.incrementExact(revision),
            next,
            display,
            opacity,
            contentProblem,
            construction);
    }

    public boolean contentAvailable() {
        return contentProblem == null;
    }
}
