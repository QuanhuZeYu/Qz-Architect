package club.heiqi.qz_architect.core.construction;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;

/** 本轮生存作业收尾时冻结。只描述执行事实，不能替代当前现场检查。 */
public final class ConstructionReport {

    public final UUID round;
    public final List<ConstructionIssue> issues;
    /** 未进入分组的次数：分组额度用尽、读取阶段没有格位，二者互不重叠。 */
    public final long otherBlocked, unlocated;
    public final InstanceFacts origin;

    ConstructionReport(BuildJob job, long unlocated) {
        this(job.facts, job.progress.round(), job.blockedIssues(), job.otherBlocked(), unlocated);
    }

    public ConstructionReport(InstanceFacts origin, UUID round, List<ConstructionIssue> issues, long otherBlocked,
        long unlocated) {
        if (otherBlocked < 0 || unlocated < 0) throw new IllegalArgumentException("非法施工报告计数");
        this.origin = Objects.requireNonNull(origin);
        this.round = Objects.requireNonNull(round);
        this.issues = Collections.unmodifiableList(new ArrayList<>(issues));
        for (ConstructionIssue issue : this.issues) Objects.requireNonNull(issue);
        this.otherBlocked = otherBlocked;
        this.unlocated = unlocated;
    }

    /** 施工配置和显示选项可以独立变化；只有同一投影仍在原位时才能沿用本轮定位。 */
    public boolean matches(InstanceFacts current) {
        if (current == null || !origin.id.equals(current.id) || origin.dimension != current.dimension
            || !origin.content.equals(current.content)) return false;
        SpatialTransform saved = origin.transform;
        SpatialTransform now = current.transform;
        if (saved == now) return true;
        for (Axis axis : Axis.values()) {
            if (saved.anchor(axis) != now.anchor(axis)) return false;
        }
        return Arrays.equals(saved.basis(), now.basis());
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ConstructionReport)) return false;
        ConstructionReport report = (ConstructionReport) other;
        return round.equals(report.round) && otherBlocked == report.otherBlocked
            && unlocated == report.unlocated && matches(report.origin) && issues.equals(report.issues);
    }

    @Override
    public int hashCode() {
        return Objects.hash(round, origin.id, origin.dimension, origin.content, otherBlocked, unlocated, issues);
    }
}
