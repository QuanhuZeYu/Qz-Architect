package club.heiqi.qz_architect.client.placement;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldDomain;
import club.heiqi.qz_architect.integration.minecraft.TransformedBlueprintMaterializer;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;

/**
 * 授权投影的只读模型来源，与创建时的可编辑 session 无生命周期依赖。
 * 原始定义与 digest 由来源仓证明同源；本类只变换定义，不申请作业或持有另一份运行事实。
 * 目标换代由持有者销毁重建，当前世界维度由持有者与 getDimension() 比较。
 */
public final class ProjectionPreviewSource implements GhostPreviewSource {

    private final ProjectionTargetView target;
    private final String digest;
    private final MinecraftContentRules rules;
    private final int dimension;
    private final OrthogonalTransform transform;
    private final RegionBounds bounds;
    private final Blueprint previewBlueprint;
    private final PlacementScope scope;

    public ProjectionPreviewSource(Blueprint original, String digest, MinecraftContentRules rules,
        ProjectionTargetView target) throws IOException {
        Objects.requireNonNull(original, "original");
        this.digest = Objects.requireNonNull(digest, "digest");
        this.rules = Objects.requireNonNull(rules, "rules");
        this.target = Objects.requireNonNull(target, "target");
        ProjectionReadout readout = target.getReadout();
        if (!digest.matches("[0-9a-f]{64}") || target.isReleased() || !target.isAuthorized()
            || readout == null || !readout.getObservation().isPresent()
            || !digest.equals(readout.getBlueprintDigest())) {
            throw new IllegalArgumentException("Projection preview requires an authorized matching blueprint identity");
        }
        dimension = readout.getDimension();
        transform = Objects.requireNonNull(readout.getTransform(), "transform");
        BlueprintHeader sourceHeader = original.getHeader();
        TransformedDimensions dimensions = transform.transformDimensions(
            sourceHeader.getSizeX(), sourceHeader.getSizeY(), sourceHeader.getSizeZ());
        bounds = MinecraftWorldDomain.at(readout.getOriginX(), readout.getOriginY(), readout.getOriginZ(),
            dimensions.getSizeX(), dimensions.getSizeY(), dimensions.getSizeZ());
        if (!acceptsProjectionTarget(target)) {
            throw new IllegalArgumentException("Authorized projection does not cover the complete transformed blueprint");
        }
        previewBlueprint = transform.isIdentity() ? original
            : TransformedBlueprintMaterializer.materialize(original, transform, rules);
        BlueprintHeader header = previewBlueprint.getHeader();
        // 当前 readout 只公开 LayerOrder（遍历方向），没有独立裁域；与 BUILD 的完整域口径一致。
        scope = PlacementScope.full(header.getSizeX(), header.getSizeY(), header.getSizeZ());
    }

    public ProjectionTargetView target() { return target; }
    public int getDimension() { return dimension; }

    @Override public Blueprint getBlueprint() { return previewBlueprint; }
    @Override public RegionBounds getBounds() { return bounds; }
    @Override public PlacementScope scope() { return scope; }
    @Override public MinecraftContentRules getRules() { return rules; }

    /** readout 不携带覆盖策略；此值只影响本地冲突配色，不生成任何执行意图。 */
    @Override public boolean isForce() { return false; }

    @Override
    public boolean acceptsProjectionTarget(ProjectionTargetView view) {
        if (view != target || view.isReleased() || !view.isAuthorized()) return false;
        ProjectionReadout readout = view.getReadout();
        if (readout == null || !readout.getObservation().isPresent()
            || readout.getId() != view.getProjectionId() || readout.getDimension() != dimension
            || !digest.equals(readout.getBlueprintDigest()) || !transform.equals(readout.getTransform())
            || readout.getOriginX() != bounds.minX() || readout.getOriginY() != bounds.minY()
            || readout.getOriginZ() != bounds.minZ()) return false;
        ProjectionBox box = readout.getBox();
        return box != null && box.getMinX() == bounds.minX() && box.getMinY() == bounds.minY()
            && box.getMinZ() == bounds.minZ() && box.getMaxX() == bounds.maxX()
            && box.getMaxY() == bounds.maxY() && box.getMaxZ() == bounds.maxZ()
            && view.getMinX() == bounds.minX() && view.getMinY() == bounds.minY()
            && view.getMinZ() == bounds.minZ() && view.getSizeX() == bounds.sizeX()
            && view.getSizeY() == bounds.sizeY() && view.getSizeZ() == bounds.sizeZ();
    }
}
