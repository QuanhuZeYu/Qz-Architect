package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;

/** Materializes a client preview; unsupported slots become an explicit diagnostic state. */
public final class TransformedBlueprintMaterializer {

    private static final BlueprintState UNSUPPORTED = BlueprintState.content(
        new SchemaRef(ContentId.parse("qz_architect:preview_diagnostic"), 0),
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
        // 原点随内容一起变换（同一正交变换映射局部坐标），否则旋转/镜像后"以原点对齐锚点"会指向
        // 蓝图内的另一个位置；{@code transformPosition} 已保证结果落在新尺寸内
        long[] mappedOrigin = transform.transformPosition(
            sourceHeader.getOriginX(),
            sourceHeader.getOriginY(),
            sourceHeader.getOriginZ(),
            sourceHeader.getSizeX(),
            sourceHeader.getSizeY(),
            sourceHeader.getSizeZ());
        BlueprintHeader targetHeader = new BlueprintHeader(
            sourceHeader.getId(),
            sourceHeader.getName(),
            dimensions.getSizeX(),
            dimensions.getSizeY(),
            dimensions.getSizeZ(),
            mappedOrigin[0],
            mappedOrigin[1],
            mappedOrigin[2]);
        final CachedSlot cached = new CachedSlot(cursor, dimensions);
        DenseBlueprintCellSource cells = new DenseBlueprintCellSource(
            targetHeader,
            (x, y, z) -> {
                PlacementSlot slot = cached.get(x, y, z);
                return slot.isSupported() ? slot.getState() : UNSUPPORTED;
            },
            (x, y, z) -> {
                PlacementSlot slot = cached.get(x, y, z);
                return slot.isSupported() ? slot.getContent().getComponents() : new ComponentData[0];
            });
        Blueprint.Builder builder = Blueprint.builder(targetHeader);
        for (long cell = 0; cell < targetHeader.getCellCount(); cell++) {
            builder.append(cells.getCell(cell));
        }
        return builder.build();
    }

    private static final class CachedSlot {

        private final TransformedPlacementCursor cursor;
        private final TransformedDimensions dimensions;
        private long x = -1L;
        private long y = -1L;
        private long z = -1L;
        private PlacementSlot slot;

        private CachedSlot(TransformedPlacementCursor cursor, TransformedDimensions dimensions) {
            this.cursor = cursor;
            this.dimensions = dimensions;
        }

        private PlacementSlot get(long nextX, long nextY, long nextZ) throws IOException {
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
