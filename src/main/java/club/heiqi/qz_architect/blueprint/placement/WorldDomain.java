package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

/** 可信宿主提供的坐标域快照；revision 标识该域规则，几何本身不内置宿主上限。 */
public final class WorldDomain {
    private final RegionBounds bounds;
    private final long revision;

    public WorldDomain(RegionBounds bounds, long revision) {
        this.bounds = Objects.requireNonNull(bounds, "bounds");
        if (revision < 0) throw new IllegalArgumentException("Domain revision must be non-negative");
        this.revision = revision;
    }

    public RegionBounds getBounds() { return bounds; }
    public long getRevision() { return revision; }

    public boolean contains(RegionBounds region) {
        Objects.requireNonNull(region, "region");
        return region.minX() >= bounds.minX() && region.maxX() <= bounds.maxX()
            && region.minY() >= bounds.minY() && region.maxY() <= bounds.maxY()
            && region.minZ() >= bounds.minZ() && region.maxZ() <= bounds.maxZ();
    }

    public RegionBounds requireContains(RegionBounds region) {
        if (!contains(region)) throw new IllegalArgumentException("Region is outside the host world domain");
        return region;
    }
}
