package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 客户端可视条件；世界 Y 包含两端，不改变目标语义、总需或服务器施工范围。 */
public final class InstanceView {

    public final boolean enabled, layered;
    public final float opacity;
    public final InstanceFacts.Display display;
    public final long minY, maxY;

    public InstanceView(boolean enabled, float opacity, InstanceFacts.Display display, boolean layered, long minY,
        long maxY) {
        if (!Float.isFinite(opacity) || opacity < 0 || opacity > 1 || minY > maxY)
            throw new IllegalArgumentException("非法实例可视条件");
        this.enabled = enabled;
        this.opacity = opacity;
        this.display = java.util.Objects.requireNonNull(display);
        this.layered = layered;
        this.minY = minY;
        this.maxY = maxY;
    }

    public static InstanceView defaults(InstanceFacts facts) {
        long[] a = facts.transform.cell(0, 0, 0);
        long[] b = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
        return new InstanceView(true, facts.opacity, facts.display, false, Math.min(a[1], b[1]), Math.max(a[1], b[1]));
    }

    public InstanceView enabled(boolean value) {
        return new InstanceView(value, opacity, display, layered, minY, maxY);
    }

    public InstanceView opacity(float value) {
        return new InstanceView(enabled, value, display, layered, minY, maxY);
    }

    public InstanceView display(InstanceFacts.Display value) {
        return new InstanceView(enabled, opacity, value, layered, minY, maxY);
    }

    public InstanceView layers(boolean value, long minimum, long maximum) {
        return new InstanceView(enabled, opacity, display, value, minimum, maximum);
    }

    boolean contains(SpatialTransform transform, long x, long y, long z) {
        if (!layered) return true;
        long height = transform.cell(x, y, z)[1];
        return height >= minY && height <= maxY;
    }

    boolean intersects(SpatialTransform transform, long[] first, long[] last) {
        if (!layered) return true;
        long a = transform.cell(first[0], first[1], first[2])[1];
        long b = transform.cell(last[0], last[1], last[2])[1];
        return Math.max(a, b) >= minY && Math.min(a, b) <= maxY;
    }

    /** 仅影响网格成员资格的变化才淘汰几何；平移跨过世界分层时同样重建。 */
    boolean sameGeometry(InstanceView previous, SpatialTransform transform, SpatialTransform previousTransform) {
        return previous != null && display == previous.display && layered == previous.layered
            && (!layered || minY == previous.minY && maxY == previous.maxY
                && transform.cell(0, 0, 0)[1] == previousTransform.cell(0, 0, 0)[1]);
    }
}
