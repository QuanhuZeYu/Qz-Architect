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
}
