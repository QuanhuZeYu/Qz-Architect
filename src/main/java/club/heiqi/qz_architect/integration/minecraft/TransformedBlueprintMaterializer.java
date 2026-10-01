package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;

/** Materializes a client preview; unsupported slots become an explicit diagnostic state. */
public final class TransformedBlueprintMaterializer {

    /** 目标无法解释时的可见位置标记（设计 66 行）；明确忽略与未观察位置不走这里（设计 67/111 行）。 */
    private static final BlueprintState UNSUPPORTED = BlueprintState.content(
        new SchemaRef(ContentId.parse("qz_architect:preview_diagnostic"), 0),
        ContentId.parse("qz_architect:transform_unsupported"),
        new ContentId[0],
        new StateValue[0]);

    private TransformedBlueprintMaterializer() {}

    public static Blueprint materialize(
        Blueprint source,
        OrthogonalTransform transform,
        MinecraftContentRules stateAdapter) throws IOException {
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
            mappedOrigin[2]).withSource(sourceHeader.getSource());
        final CachedSlot cached = new CachedSlot(cursor, dimensions);
        final BlueprintStateCursor sourceStates = new BlueprintStateCursor(source);
        DenseBlueprintCellSource cells = new DenseBlueprintCellSource(
            targetHeader,
            (x, y, z) -> {
                PlacementSlot slot = cached.get(x, y, z);
                if (slot.isSupported()) return slot.getContent();
                String stage = slot.getDiagnostic().getStage();
                if (!"ignored".equals(stage) && !"unobserved".equals(stage)) {
                    // 目标无法解释（未知 schema、变换无法表达）：按设计 66 行给可用的位置标记与原因，
                    // 既不冒充完成，也不静默消失。
                    return new BlueprintContent(UNSUPPORTED, new ComponentData[0]);
                }
                // 明确忽略与未观察的位置：不显示模型、冲突标记或清理提示（设计 67/105/111 行）。旧实现
                // 对它们也落 transform_unsupported 常量内容，旋转预览会画成一个「不支持」标记，且原状态与
                // 忽略原因双失。这里改落 UNKNOWN + 忽略原因，并带上源位置的原内容，由 DenseBlueprintCellSource
                // 与捕获侧一样保留身份与原因；§5.2 的消费侧（匹配/需求/全息/冲突/清理）随之排除它。
                long targetIndex = x + dimensions.getSizeX() * (z + dimensions.getSizeZ() * y);
                BlueprintContent original = sourceStates.getContent(cursor.originalIndex(targetIndex));
                return BlueprintContent.unknown(targetHeader.getSource(),
                    CaptureIgnoreReason.unsupported(original, slot.getDiagnostic().getReason()),
                    original.getCompleteness());
            }, stateAdapter.policy());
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
