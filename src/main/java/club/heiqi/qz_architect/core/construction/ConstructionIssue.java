package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 未完成项按真实内容与原因聚合，位置保留首例；用途是定位能力漂移和现场条件。 */
public final class ConstructionIssue {

    public final ConstructionData.Status status;
    public final String identity, reason;
    /** x、y、z 始终为来源格位。 */
    public final long count, x, y, z;
    private final long[] world;

    public ConstructionIssue(ConstructionData.Status status, String identity, String reason, long count, long x, long y,
        long z, long[] world) {
        if (status == ConstructionData.Status.SATISFIED || count <= 0 || (world != null && world.length != 3))
            throw new IllegalArgumentException("非法施工未完成项");
        this.status = Objects.requireNonNull(status);
        this.identity = Objects.requireNonNull(identity);
        this.reason = Objects.requireNonNull(reason);
        this.count = count;
        this.x = x;
        this.y = y;
        this.z = z;
        this.world = world == null ? null : world.clone();
    }

    /** 首例原位，不随实例后续移动而重算。缺少实体姿态时不猜测其世界格。 */
    public long[] worldCell() {
        return world == null ? null : world.clone();
    }

    static long[] locate(SpatialTransform transform, ConstructionData.Target target) {
        if (!ContentRecord.ENTITY.equals(target.ref.partition)) {
            return transform.cell(target.x, target.y, target.z);
        }
        // 实体和它的库存共用所属实体已变换的姿态。负轴整数边界不能对局部格先取整再做离散变换。
        if (target.interpretation == null) return null;
        try {
            double[] point = EntityPose.position(SemanticFields.get(target.interpretation.state, "pose"));
            return new long[] { (long) Math.floor(point[0]), (long) Math.floor(point[1]), (long) Math.floor(point[2]) };
        } catch (IOException unavailable) {
            return null;
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ConstructionIssue)) return false;
        ConstructionIssue issue = (ConstructionIssue) other;
        return status == issue.status && count == issue.count && x == issue.x && y == issue.y && z == issue.z
            && identity.equals(issue.identity) && reason.equals(issue.reason) && Arrays.equals(world, issue.world);
    }

    @Override
    public int hashCode() {
        return Objects.hash(status, identity, reason, count, x, y, z, Arrays.hashCode(world));
    }
}
