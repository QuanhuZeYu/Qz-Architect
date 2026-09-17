package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.TransformResult;

/** Target-canonical random access over an original blueprint and a Qz orthogonal transform. */
public final class TransformedPlacementCursor {

    public static final class Slot {

        private static final Slot UNSUPPORTED = new Slot(null, null);
        private final BlueprintState state;
        private final TileEntityData tileEntityData;

        private Slot(BlueprintState state, TileEntityData tileEntityData) {
            this.state = state;
            this.tileEntityData = tileEntityData;
        }

        public static Slot supported(BlueprintState state, TileEntityData tileEntityData) {
            return new Slot(Objects.requireNonNull(state, "state"), tileEntityData);
        }

        public static Slot unsupported() {
            return UNSUPPORTED;
        }

        public boolean isSupported() {
            return state != null;
        }

        public BlueprintState getState() {
            if (!isSupported()) {
                throw new IllegalStateException("Unsupported placement slot has no state");
            }
            return state;
        }

        public TileEntityData getTileEntityData() {
            return tileEntityData;
        }
    }

    private final BlueprintStateCursor source;
    private final BlueprintHeader sourceHeader;
    private final OrthogonalTransform transform;
    private final LegacyBlockStateAdapter stateAdapter;
    private final TransformedDimensions dimensions;
    private final long volume;

    public TransformedPlacementCursor(
        CellSource blueprint,
        OrthogonalTransform transform,
        LegacyBlockStateAdapter stateAdapter) {
        source = new BlueprintStateCursor(Objects.requireNonNull(blueprint, "blueprint"));
        sourceHeader = blueprint.getHeader();
        this.transform = Objects.requireNonNull(transform, "transform");
        this.stateAdapter = Objects.requireNonNull(stateAdapter, "stateAdapter");
        dimensions = transform.transformDimensions(
            sourceHeader.getSizeX(), sourceHeader.getSizeY(), sourceHeader.getSizeZ());
        volume = Math.multiplyExact(Math.multiplyExact(
            dimensions.getSizeX(), dimensions.getSizeZ()), dimensions.getSizeY());
    }

    public TransformedDimensions getDimensions() {
        return dimensions;
    }

    public long getVolume() {
        return volume;
    }

    public long localX(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex % dimensions.getSizeX();
    }

    public long localZ(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex / dimensions.getSizeX() % dimensions.getSizeZ();
    }

    public long localY(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex / dimensions.getSizeX() / dimensions.getSizeZ();
    }

    public Slot get(long linearIndex) throws IOException {
        long targetX = localX(linearIndex);
        long targetY = localY(linearIndex);
        long targetZ = localZ(linearIndex);
        long[] sourcePosition = transform.inversePosition(
            targetX,
            targetY,
            targetZ,
            sourceHeader.getSizeX(),
            sourceHeader.getSizeY(),
            sourceHeader.getSizeZ());
        BlueprintState sourceState = source.getState(sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        TileEntityData sourceTileEntity = source.getTileEntityData(
            sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        int[] partnerOffset = stateAdapter.compositePartnerOffset(sourceState);
        if (partnerOffset != null) {
            if (!hasCompletePair(sourcePosition, sourceState, sourceTileEntity, partnerOffset)
                || !partnerTransformIsSupported(sourcePosition, partnerOffset)) {
                return Slot.unsupported();
            }
        }
        TransformResult result = stateAdapter.transform(sourceState, sourceTileEntity, transform);
        return result.isSupported()
            ? Slot.supported(result.getState(), result.getTileEntityData())
            : Slot.unsupported();
    }

    private boolean hasCompletePair(
        long[] position,
        BlueprintState state,
        TileEntityData tileEntityData,
        int[] offset) throws IOException {
        long partnerX = position[0] + offset[0];
        long partnerY = position[1] + offset[1];
        long partnerZ = position[2] + offset[2];
        if (partnerX < 0 || partnerX >= sourceHeader.getSizeX()
            || partnerY < 0 || partnerY >= sourceHeader.getSizeY()
            || partnerZ < 0 || partnerZ >= sourceHeader.getSizeZ()) {
            return false;
        }
        BlueprintState partner = source.getState(partnerX, partnerY, partnerZ);
        int[] reverse = stateAdapter.compositePartnerOffset(partner);
        return !partner.isEmpty()
            && tileEntityData == null
            && source.getTileEntityData(partnerX, partnerY, partnerZ) == null
            && reverse != null
            && reverse[0] == -offset[0]
            && reverse[1] == -offset[1]
            && reverse[2] == -offset[2]
            && stateAdapter.isCompatibleCompositePair(state, partner);
    }

    private boolean partnerTransformIsSupported(long[] position, int[] offset) throws IOException {
        long partnerX = position[0] + offset[0];
        long partnerY = position[1] + offset[1];
        long partnerZ = position[2] + offset[2];
        BlueprintState partner = source.getState(partnerX, partnerY, partnerZ);
        TileEntityData partnerTileEntity = source.getTileEntityData(partnerX, partnerY, partnerZ);
        return stateAdapter.transform(partner, partnerTileEntity, transform).isSupported();
    }

    private void requireLinearIndex(long linearIndex) {
        if (linearIndex < 0 || linearIndex >= volume) {
            throw new IndexOutOfBoundsException("Transformed blueprint linear index: " + linearIndex);
        }
    }
}
