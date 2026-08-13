package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor.Slot;

/** Materializes a client preview; unsupported slots become an explicit diagnostic state. */
public final class TransformedBlueprintMaterializer {

    private static final BlueprintState UNSUPPORTED = BlueprintState.content(
        ContentId.parse("qz_architect:transform_unsupported"),
        new ContentId[0],
        new StateValue[0]);

    private TransformedBlueprintMaterializer() {}

    public static Blueprint materialize(
        Blueprint source,
        OrthogonalTransform transform,
        LegacyBlockStateAdapter stateAdapter) throws IOException {
        final TransformedPlacementCursor cursor = new TransformedPlacementCursor(source, transform, stateAdapter);
        TransformedDimensions dimensions = cursor.getDimensions();
        BlueprintHeader sourceHeader = source.getHeader();
        BlueprintHeader targetHeader = new BlueprintHeader(
            sourceHeader.getId(),
            sourceHeader.getName(),
            dimensions.getSizeX(),
            dimensions.getSizeY(),
            dimensions.getSizeZ());
        final CachedSlot cached = new CachedSlot(cursor, dimensions);
        DenseBlueprintCellSource cells = new DenseBlueprintCellSource(
            targetHeader,
            (x, y, z) -> {
                Slot slot = cached.get(x, y, z);
                return slot.isSupported() ? slot.getState() : UNSUPPORTED;
            },
            (x, y, z) -> {
                Slot slot = cached.get(x, y, z);
                return slot.isSupported() ? slot.getTileEntityData() : null;
            });
        Blueprint.Builder builder = Blueprint.builder(targetHeader);
        for (long cell = 0; cell < targetHeader.getCellCount(); cell++) {
            builder.append(cells.get(cell));
        }
        return builder.build();
    }

    private static final class CachedSlot {

        private final TransformedPlacementCursor cursor;
        private final TransformedDimensions dimensions;
        private long x = -1L;
        private long y = -1L;
        private long z = -1L;
        private Slot slot;

        private CachedSlot(TransformedPlacementCursor cursor, TransformedDimensions dimensions) {
            this.cursor = cursor;
            this.dimensions = dimensions;
        }

        private Slot get(long nextX, long nextY, long nextZ) throws IOException {
            if (slot == null || x != nextX || y != nextY || z != nextZ) {
                x = nextX;
                y = nextY;
                z = nextZ;
                long index = Math.addExact(
                    Math.multiplyExact(Math.addExact(
                        Math.multiplyExact(nextY, dimensions.getSizeZ()), nextZ),
                        dimensions.getSizeX()),
                    nextX);
                slot = cursor.get(index);
            }
            return slot;
        }
    }
}
