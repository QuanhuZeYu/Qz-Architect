package club.heiqi.qz_architect.client.placement;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.TransformedBlueprintMaterializer;

/** Client-only transient origin, force and camera state for one already decoded blueprint. */
public final class ClientPlacementSession {

    public static final float CAMERA_STEP_DEGREES = 5.0F;
    private static final float MAX_PITCH_OFFSET = 85.0F;

    private final BlueprintFileLoader.LoadedBlueprint loadedBlueprint;
    private final int dimension;
    private final LegacyBlockStateAdapter stateAdapter;
    private PlacementBounds bounds;
    private Blueprint previewBlueprint;
    private OrthogonalTransform transform = OrthogonalTransform.identity();
    private PlacementMode placementMode = PlacementMode.STRICT;
    private boolean force;
    private float yawOffset;
    private float pitchOffset;
    private long requestId;

    public ClientPlacementSession(
        BlueprintFileLoader.LoadedBlueprint loadedBlueprint,
        int dimension,
        PlacementBounds bounds) {
        this(loadedBlueprint, dimension, bounds, new LegacyBlockStateAdapter());
    }

    public ClientPlacementSession(
        BlueprintFileLoader.LoadedBlueprint loadedBlueprint,
        int dimension,
        PlacementBounds bounds,
        LegacyBlockStateAdapter stateAdapter) {
        this.loadedBlueprint = Objects.requireNonNull(loadedBlueprint, "loadedBlueprint");
        this.dimension = dimension;
        this.bounds = Objects.requireNonNull(bounds, "bounds");
        this.stateAdapter = Objects.requireNonNull(stateAdapter, "stateAdapter");
        previewBlueprint = loadedBlueprint.getBlueprint();
        BlueprintHeader header = loadedBlueprint.getBlueprint().getHeader();
        if (bounds.sizeX() != header.getSizeX()
            || bounds.sizeY() != header.getSizeY()
            || bounds.sizeZ() != header.getSizeZ()) {
            throw new IllegalArgumentException("Placement bounds must match the decoded blueprint dimensions");
        }
    }

    public Blueprint getBlueprint() {
        return previewBlueprint;
    }

    public String getFileName() {
        return loadedBlueprint.getFileName();
    }

    public byte[] getQzbp() {
        return loadedBlueprint.getQzbp();
    }

    public int getDimension() {
        return dimension;
    }

    public OrthogonalTransform getTransform() {
        return transform;
    }

    public PlacementMode getPlacementMode() {
        return placementMode;
    }

    public boolean isSkipUnplaceable() {
        return placementMode == PlacementMode.SKIP_UNPLACEABLE;
    }

    public void setSkipUnplaceable(boolean enabled) {
        requireEditable();
        placementMode = enabled ? PlacementMode.SKIP_UNPLACEABLE : PlacementMode.STRICT;
    }

    public void applyTransform(OrthogonalTransform operation) throws java.io.IOException {
        requireEditable();
        OrthogonalTransform next = transform.then(Objects.requireNonNull(operation, "operation"));
        Blueprint nextPreview = TransformedBlueprintMaterializer.materialize(
            loadedBlueprint.getBlueprint(), next, stateAdapter);
        BlueprintHeader nextHeader = nextPreview.getHeader();
        PlacementBounds nextBounds = PlacementBounds.at(
            bounds.minX(), bounds.minY(), bounds.minZ(),
            nextHeader.getSizeX(), nextHeader.getSizeY(), nextHeader.getSizeZ());
        transform = next;
        previewBlueprint = nextPreview;
        bounds = nextBounds;
    }

    public void resetTransform() throws java.io.IOException {
        requireEditable();
        if (!transform.isIdentity()) {
            applyAbsoluteTransform(OrthogonalTransform.identity());
        }
    }

    private void applyAbsoluteTransform(OrthogonalTransform next) throws java.io.IOException {
        Blueprint nextPreview = TransformedBlueprintMaterializer.materialize(
            loadedBlueprint.getBlueprint(), next, stateAdapter);
        TransformedDimensions dimensions = next.transformDimensions(
            loadedBlueprint.getBlueprint().getHeader().getSizeX(),
            loadedBlueprint.getBlueprint().getHeader().getSizeY(),
            loadedBlueprint.getBlueprint().getHeader().getSizeZ());
        bounds = PlacementBounds.at(
            bounds.minX(), bounds.minY(), bounds.minZ(),
            dimensions.getSizeX(), dimensions.getSizeY(), dimensions.getSizeZ());
        transform = next;
        previewBlueprint = nextPreview;
    }

    public PlacementBounds getBounds() {
        return bounds;
    }

    public void movePlayerSpace(int right, int up, int forward, float playerYawDegrees) {
        requireEditable();
        if (right < -1 || right > 1
            || up < -1 || up > 1
            || forward < -1 || forward > 1
            || Math.abs(right) + Math.abs(up) + Math.abs(forward) != 1) {
            throw new IllegalArgumentException("Player-space movement must be one unit on exactly one axis");
        }
        if (Float.isNaN(playerYawDegrees) || Float.isInfinite(playerYawDegrees)) {
            throw new IllegalArgumentException("Player yaw must be finite");
        }
        int facing = Math.floorMod((int) Math.floor(playerYawDegrees / 90.0F + 0.5F), 4);
        int deltaX;
        int deltaZ;
        switch (facing) {
            case 0:
                deltaX = -right;
                deltaZ = forward;
                break;
            case 1:
                deltaX = -forward;
                deltaZ = -right;
                break;
            case 2:
                deltaX = right;
                deltaZ = -forward;
                break;
            case 3:
                deltaX = forward;
                deltaZ = right;
                break;
            default:
                throw new AssertionError(facing);
        }
        bounds = bounds.move(deltaX, up, deltaZ);
    }

    public boolean isForce() {
        return force;
    }

    public void setForce(boolean force) {
        requireEditable();
        this.force = force;
    }

    public float getYawOffset() {
        return yawOffset;
    }

    public float getPitchOffset() {
        return pitchOffset;
    }

    public void adjustYaw(float deltaDegrees) {
        requireEditable();
        yawOffset = normalizeDegrees(yawOffset + deltaDegrees);
    }

    public void adjustPitch(float deltaDegrees) {
        requireEditable();
        pitchOffset = clamp(pitchOffset + deltaDegrees, -MAX_PITCH_OFFSET, MAX_PITCH_OFFSET);
    }

    public CameraAngles lookAt(double eyeX, double eyeY, double eyeZ) {
        double deltaX = bounds.centerX() - eyeX;
        double deltaY = bounds.centerY() - eyeY;
        double deltaZ = bounds.centerZ() - eyeZ;
        double horizontal = Math.sqrt(deltaX * deltaX + deltaZ * deltaZ);
        float baseYaw = (float) Math.toDegrees(Math.atan2(deltaZ, deltaX)) - 90.0F;
        float basePitch = (float) -Math.toDegrees(Math.atan2(deltaY, horizontal));
        return new CameraAngles(
            normalizeDegrees(baseYaw + yawOffset),
            clamp(basePitch + pitchOffset, -90.0F, 90.0F));
    }

    public boolean isSubmitting() {
        return requestId != 0L;
    }

    public long getRequestId() {
        return requestId;
    }

    public void beginSubmit(long requestId) {
        if (requestId <= 0 || isSubmitting()) {
            throw new IllegalStateException("Placement request cannot enter submitting state");
        }
        this.requestId = requestId;
    }

    public void endSubmit() {
        requestId = 0L;
    }

    private void requireEditable() {
        if (isSubmitting()) {
            throw new IllegalStateException("Placement session is submitting");
        }
    }

    private static float normalizeDegrees(float degrees) {
        float normalized = degrees % 360.0F;
        if (normalized >= 180.0F) {
            normalized -= 360.0F;
        } else if (normalized < -180.0F) {
            normalized += 360.0F;
        }
        return normalized;
    }

    private static float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    public static final class CameraAngles {

        private final float yaw;
        private final float pitch;

        private CameraAngles(float yaw, float pitch) {
            this.yaw = yaw;
            this.pitch = pitch;
        }

        public float getYaw() {
            return yaw;
        }

        public float getPitch() {
            return pitch;
        }
    }
}
