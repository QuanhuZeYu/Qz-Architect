package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor;
import club.heiqi.qz_architect.blueprint.placement.PlacementCursorSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementGroupSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;

/** Target-canonical random access over an original blueprint and a Qz orthogonal transform. */
public final class TransformedPlacementCursor implements PlacementCursorSource, PlacementGroupSource {

    private final BlueprintStateCursor source;
    private final BlueprintHeader sourceHeader;
    private final OrthogonalTransform transform;
    private final MinecraftContentRules stateAdapter;
    private final TransformedDimensions dimensions;
    private final long volume;

    public TransformedPlacementCursor(
        CellSource blueprint,
        OrthogonalTransform transform,
        MinecraftContentRules stateAdapter) {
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

    @Override
    public boolean isEmpty(long linearIndex) throws IOException {
        long[] position = sourcePosition(linearIndex);
        return source.getState(position[0], position[1], position[2]).isEmpty();
    }

    public PlacementSlot get(long linearIndex) throws IOException {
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
        // 单次内容读取：曾在此再调一次 getState 取 sourceState，其值无人使用（每格一次冗余 cellAt）
        BlueprintContent sourceContent = source.getContent(
            sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        for (club.heiqi.qz_architect.blueprint.model.ComponentData component : sourceContent.getComponents()) {
            if (!MinecraftTileEntityDataAdapter.supports(component)) return PlacementSlot.unsupported();
        }
        ConversionResult<BlueprintContent> result = stateAdapter.transform(sourceContent, transform);
        if (result.kind() != ConversionResult.Kind.SUPPORTED) return PlacementSlot.unsupported();
        int[] partnerOffset = offset(stateAdapter.relations(sourceContent).partner(sourceContent));
        if (partnerOffset != null) {
            if (!hasCompletePair(sourcePosition, sourceContent, partnerOffset)
                || !partnerTransformIsSupported(sourcePosition, partnerOffset)) {
                return PlacementSlot.unsupported();
            }
        }
        return PlacementSlot.supported(result.value());
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>显式 kind 白名单</b>（Q14）：只有门 / 双层植物 / 床会给出偏移；活塞（含伸出底座与活塞头）
     * 一律返回 null。判据来自 {@link LegacyBlockStateAdapter#finiteGroupPartnerOffset}，<b>不</b>复用
     * {@code compositePartnerOffset != null}——那会把必然整组失败的活塞收进有限组。</p>
     *
     * <p>返回的是<b>目标局部坐标</b>下的偏移：源偏移经正向正交变换即可（正交变换只改朝向与轴序，
     * 不改成员数）。</p>
     */
    @Override
    public int[] targetPartnerOffset(long linearIndex) throws IOException {
        long[] sourcePosition = sourcePosition(linearIndex);
        BlueprintContent content = source.getContent(sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        int[] sourceOffset = offset(stateAdapter.relations(content).groupPartner(content));
        if (sourceOffset == null) {
            return null;
        }
        long[] target = transformPosition(linearIndex);
        long[] partnerTarget = transform.transformPosition(
            sourcePosition[0] + sourceOffset[0],
            sourcePosition[1] + sourceOffset[1],
            sourcePosition[2] + sourceOffset[2],
            sourceHeader.getSizeX(),
            sourceHeader.getSizeY(),
            sourceHeader.getSizeZ());
        return new int[] {
            (int) (partnerTarget[0] - target[0]),
            (int) (partnerTarget[1] - target[1]),
            (int) (partnerTarget[2] - target[2])
        };
    }

    @Override
    public boolean isCanonicalAnchor(long linearIndex) throws IOException {
        long[] sourcePosition = sourcePosition(linearIndex);
        BlueprintContent content = source.getContent(sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        return stateAdapter.relations(content).canonicalAnchor(content);
    }

    private long[] sourcePosition(long linearIndex) {
        return transform.inversePosition(
            localX(linearIndex),
            localY(linearIndex),
            localZ(linearIndex),
            sourceHeader.getSizeX(),
            sourceHeader.getSizeY(),
            sourceHeader.getSizeZ());
    }

    private long[] transformPosition(long linearIndex) {
        return new long[] { localX(linearIndex), localY(linearIndex), localZ(linearIndex) };
    }

    private boolean hasCompletePair(
        long[] position,
        BlueprintContent content,
        int[] offset) throws IOException {
        long partnerX = position[0] + offset[0];
        long partnerY = position[1] + offset[1];
        long partnerZ = position[2] + offset[2];
        if (partnerX < 0 || partnerX >= sourceHeader.getSizeX()
            || partnerY < 0 || partnerY >= sourceHeader.getSizeY()
            || partnerZ < 0 || partnerZ >= sourceHeader.getSizeZ()) {
            return false;
        }
        BlueprintContent partner = source.getContent(partnerX, partnerY, partnerZ);
        int[] reverse = offset(stateAdapter.relations(partner).partner(partner));
        return !partner.getState().isEmpty()
            && reverse != null
            && reverse[0] == -offset[0]
            && reverse[1] == -offset[1]
            && reverse[2] == -offset[2]
            && stateAdapter.relations(content).compatible(content, partner)
            && stateAdapter.relations(partner).compatible(partner, content);
    }

    private boolean partnerTransformIsSupported(long[] position, int[] offset) throws IOException {
        long partnerX = position[0] + offset[0];
        long partnerY = position[1] + offset[1];
        long partnerZ = position[2] + offset[2];
        BlueprintState partner = source.getState(partnerX, partnerY, partnerZ);
        return stateAdapter.transform(source.getContent(partnerX, partnerY, partnerZ), transform).kind() == ConversionResult.Kind.SUPPORTED;
    }

    private static int[] offset(RelativeOffset offset) {
        return offset == null ? null : new int[] { Math.toIntExact(offset.x()), Math.toIntExact(offset.y()), Math.toIntExact(offset.z()) };
    }

    private void requireLinearIndex(long linearIndex) {
        if (linearIndex < 0 || linearIndex >= volume) {
            throw new IndexOutOfBoundsException("Transformed blueprint linear index: " + linearIndex);
        }
    }
}
