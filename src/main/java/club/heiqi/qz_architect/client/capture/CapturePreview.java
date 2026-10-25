package club.heiqi.qz_architect.client.capture;

import java.util.Objects;

/** Immutable identity and bounds of a client-only capture preview. */
public final class CapturePreview {

    private final Object worldIdentity;
    private final int dimensionId;
    private final CaptureRegion region;

    public CapturePreview(Object worldIdentity, int dimensionId, CaptureRegion region) {
        this.worldIdentity = Objects.requireNonNull(worldIdentity, "worldIdentity");
        this.dimensionId = dimensionId;
        this.region = Objects.requireNonNull(region, "region");
    }

    public boolean belongsTo(Object worldIdentity, int dimensionId) {
        return this.worldIdentity == worldIdentity && this.dimensionId == dimensionId;
    }

    public CaptureRegion getRegion() {
        return region;
    }

    /** 包内身份读取：微调只替换范围，世界与维度必须保持不变。 */
    Object worldIdentityOf() {
        return worldIdentity;
    }

    /** 包内身份读取：微调只替换范围，世界与维度必须保持不变。 */
    int dimensionOf() {
        return dimensionId;
    }
}
