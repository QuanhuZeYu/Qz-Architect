package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.capture.CaptureCell;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor;
import club.heiqi.qz_architect.blueprint.placement.PlacementCursorSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementGroupSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic;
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
    private final PlacementAssemblyRules assemblies;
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
        assemblies = new PlacementAssemblyRules(stateAdapter);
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
        // 明确忽略与未观察的位置不是"空气"：它们不参与清理，也不得被覆盖（设计 §5.2）。
        // 未观察位置在 cell 里被强制置空，若不在这里拦，清理段会把它当成待清空的空气格。
        CaptureCell capture = source.getCaptureCell(position[0], position[1], position[2]);
        if (capture != null && capture.kind() != CaptureCell.Kind.OBSERVED) return false;
        return source.getState(position[0], position[1], position[2]).isEmpty();
    }

    public PlacementSlot get(long linearIndex) throws IOException {
        long[] sourcePosition = sourcePosition(linearIndex);
        // 单次内容读取：曾在此再调一次 getState 取 sourceState，其值无人使用（每格一次冗余 cellAt）
        BlueprintContent sourceContent = source.getContent(
            sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        // 明确忽略与未观察的位置永不成为可执行目标：没有可安装内容，诊断保留原因并指向来源格。
        CaptureCell capture = source.getCaptureCell(sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        if (capture != null && capture.kind() != CaptureCell.Kind.OBSERVED) {
            return PlacementSlot.unsupported(unexecutableDiagnostic(sourceContent, capture, linearIndex));
        }
        ConversionResult<BlueprintContent> result = assemblies.transform(sourceContent, transform);
        if (result.kind() != ConversionResult.Kind.SUPPORTED) {
            return refused(sourceContent, linearIndex, "transform", result.kind() + ": " + result.diagnostic());
        }
        int[] partnerOffset = offset(stateAdapter.relations(sourceContent).partner(sourceContent));
        if (partnerOffset != null) {
            String problem = pairProblem(sourcePosition, sourceContent, result.value(), partnerOffset);
            if (problem != null) return refused(sourceContent, linearIndex, "assembly", problem);
        }
        return PlacementSlot.supported(result.value());
    }

    /**
     * {@inheritDoc}
     *
     * <p>只消费贡献者明确声明的 groupPartner；普通伙伴依赖不自动成为有限安装组。
     * 使用纯偏移变换，使域外缺件仍能交给裁域闭合检查，而不在坐标变换中提前越界。</p>
     *
     * <p>返回的是<b>目标局部坐标</b>下的偏移：源偏移经正向正交变换即可（正交变换只改朝向与轴序，
     * 不改成员数）。</p>
     */
    @Override
    public int[] targetPartnerOffset(long linearIndex) throws IOException {
        long[] sourcePosition = sourcePosition(linearIndex);
        BlueprintContent content = source.getContent(sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        if (!stateAdapter.hasRelations(content)) return null;
        return offset(PlacementAssemblyRules.transformedOffset(stateAdapter.relations(content).groupPartner(content), transform));
    }

    @Override
    public boolean isCanonicalAnchor(long linearIndex) throws IOException {
        long[] sourcePosition = sourcePosition(linearIndex);
        BlueprintContent content = source.getContent(sourcePosition[0], sourcePosition[1], sourcePosition[2]);
        ConversionResult<BlueprintContent> target = assemblies.transform(content, transform);
        return target.kind() != ConversionResult.Kind.SUPPORTED
            || stateAdapter.relations(target.value()).canonicalAnchor(target.value());
    }

    /**
     * 不可执行位置的诊断：明确忽略仍保留原内容身份，未观察没有内容身份（不伪装成任何方块）。
     */
    private PlacementDiagnostic unexecutableDiagnostic(BlueprintContent original, CaptureCell capture, long index)
        throws IOException {
        String stage = captureStage(capture.kind());
        // 明确忽略但原状态未能取得时（CaptureIgnoreReason.readFailure 无 originalContent，调色板被置空），
        // 位置同样没有内容身份；直接取 getType() 会抛 IllegalStateException("EmptyState has no content type")，
        // 而它不是 IOException，会直穿只捕 IOException 的放置/预览/验收入口。
        if (capture.kind() == CaptureCell.Kind.IGNORED && !original.getState().isEmpty()) {
            return new PlacementDiagnostic(original.getState().getType(), originalIndex(index), index, stage,
                "unknown", capture.diagnostic());
        }
        return PlacementDiagnostic.withoutContent(originalIndex(index), index, stage, "unknown",
            capture.diagnostic());
    }

    private static String captureStage(CaptureCell.Kind kind) {
        return kind == CaptureCell.Kind.IGNORED ? "ignored" : "unobserved";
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

    @Override public long originalIndex(long linearIndex) {
        long[] p = sourcePosition(linearIndex);
        return p[0] + sourceHeader.getSizeX() * (p[2] + sourceHeader.getSizeZ() * p[1]);
    }

    private PlacementSlot refused(BlueprintContent content, long index, String stage, String reason) throws IOException {
        RelativeOffset partner = "assembly".equals(stage) ? stateAdapter.relations(content).groupPartner(content) : null;
        String group = !"assembly".equals(stage) ? "unknown"
            : partner == null ? "single" : "offset=" + partner.x() + "," + partner.y() + "," + partner.z();
        return PlacementSlot.unsupported(new PlacementDiagnostic(content.getState().getType(),
            originalIndex(index), index, stage, group, reason));
    }

    private String pairProblem(
        long[] position,
        BlueprintContent content,
        BlueprintContent target,
        int[] offset) throws IOException {
        long partnerX = position[0] + offset[0];
        long partnerY = position[1] + offset[1];
        long partnerZ = position[2] + offset[2];
        if (partnerX < 0 || partnerX >= sourceHeader.getSizeX()
            || partnerY < 0 || partnerY >= sourceHeader.getSizeY()
            || partnerZ < 0 || partnerZ >= sourceHeader.getSizeZ()) {
            return "UNSUPPORTED: assembly partner is outside the captured selection";
        }
        BlueprintContent partner = source.getContent(partnerX, partnerY, partnerZ);
        ConversionResult<BlueprintContent> transformedPartner = assemblies.transform(partner, transform);
        if (transformedPartner.kind() != ConversionResult.Kind.SUPPORTED) {
            return "Partner " + transformedPartner.kind() + ": " + transformedPartner.diagnostic();
        }
        return assemblies.completePair(content, partner) && assemblies.completePair(target, transformedPartner.value())
            ? null : "UNSUPPORTED: assembly observations or transformed members are incompatible";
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
