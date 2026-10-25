package club.heiqi.qz_architect.client.placement;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldDomain;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.integration.minecraft.TransformedBlueprintMaterializer;

/** Client-only transient origin, force and camera state for one already decoded blueprint. */
public final class ClientPlacementSession implements GhostPreviewSource {

    public static final float CAMERA_STEP_DEGREES = 5.0F;
    private static final float MAX_PITCH_OFFSET = 85.0F;
    /** 单次移动的最大步长；有界步长是既有契约，不放开成任意向量。 */
    public static final int MAX_MOVE_STEP = 16;

    private final BlueprintFileLoader.LoadedBlueprint loadedBlueprint;
    private final String blueprintDigest;
    private final int dimension;
    final MinecraftContentRules stateAdapter;
    private RegionBounds bounds;
    private Blueprint previewBlueprint;
    private OrthogonalTransform transform = OrthogonalTransform.identity();
    /**
     * 已应用的变换操作序列。
     *
     * <p>姿态的唯一真源是这份序列（而不是累积结果 {@link #transform}）：正交变换群只有 48 个元素，
     * 从原始蓝图重新物化的成本可忽略，因此「撤销一步」= 弹出栈顶后整份重算，不需要在预览上做逆变换。
     * 这也让姿态可以被反查与显示，而不是只能靠累积结果反推。</p>
     */
    private final List<OrthogonalTransform> operations = new ArrayList<OrthogonalTransform>();
    private PlacementMode placementMode = PlacementMode.STRICT;
    private boolean force;
    private LayerOrder layerOrder = LayerOrder.DEFAULT;

    public LayerOrder getLayerOrder() { return layerOrder; }

    public void setLayerOrder(LayerOrder order) {
        requireEditable();
        layerOrder = Objects.requireNonNull(order, "order");
    }
    private float yawOffset;
    private float pitchOffset;
    private long requestId;
    private long submitStartedMillis;

    public ClientPlacementSession(
        BlueprintFileLoader.LoadedBlueprint loadedBlueprint,
        int dimension,
        RegionBounds bounds) {
        this(loadedBlueprint, dimension, bounds, MinecraftContributions.current());
    }

    public ClientPlacementSession(
        BlueprintFileLoader.LoadedBlueprint loadedBlueprint,
        int dimension,
        RegionBounds bounds,
        MinecraftContentRules stateAdapter) {
        this.loadedBlueprint = Objects.requireNonNull(loadedBlueprint, "loadedBlueprint");
        this.blueprintDigest = BudgetIdentity.digest(loadedBlueprint.getQzbp());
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

    @Override
    public MinecraftContentRules getRules() {
        return stateAdapter;
    }

    /** 原始定义由来源仓持有；不从已变换预览反推，也不复制 QZBP 重算身份。 */
    public Blueprint getSourceBlueprint() {
        return loadedBlueprint.getBlueprint();
    }

    public String getBlueprintDigest() {
        return blueprintDigest;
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
        operations.add(Objects.requireNonNull(operation, "operation"));
        applyAbsoluteTransform(composeOperations());
    }

    public void resetTransform() throws java.io.IOException {
        requireEditable();
        operations.clear();
        if (!transform.isIdentity()) {
            applyAbsoluteTransform(OrthogonalTransform.identity());
        }
    }

    /** @return 是否还有可撤销的变换步骤。 */
    public boolean canUndoTransform() {
        return !operations.isEmpty();
    }

    /**
     * 撤销最近一次变换。
     *
     * @return 是否真的撤销了一步（false = 没有可撤销的历史）
     */
    public boolean undoTransform() throws java.io.IOException {
        requireEditable();
        if (operations.isEmpty()) {
            return false;
        }
        operations.remove(operations.size() - 1);
        applyAbsoluteTransform(composeOperations());
        return true;
    }

    /** 按应用顺序重放操作序列得到当前姿态（from scratch，不从预览结果累积）。 */
    private OrthogonalTransform composeOperations() {
        OrthogonalTransform accumulated = OrthogonalTransform.identity();
        for (OrthogonalTransform operation : operations) {
            accumulated = accumulated.then(operation);
        }
        return accumulated;
    }

    private void applyAbsoluteTransform(OrthogonalTransform next) throws java.io.IOException {
        Blueprint nextPreview = TransformedBlueprintMaterializer.materialize(
            loadedBlueprint.getBlueprint(), next, stateAdapter);
        TransformedDimensions dimensions = next.transformDimensions(
            loadedBlueprint.getBlueprint().getHeader().getSizeX(),
            loadedBlueprint.getBlueprint().getHeader().getSizeY(),
            loadedBlueprint.getBlueprint().getHeader().getSizeZ());
        bounds = MinecraftWorldDomain.at(
            bounds.minX(), bounds.minY(), bounds.minZ(),
            dimensions.getSizeX(), dimensions.getSizeY(), dimensions.getSizeZ());
        transform = next;
        previewBlueprint = nextPreview;
    }

    public RegionBounds getBounds() {
        return bounds;
    }

    /** 缺少内容归属证明时只能用 marker；范围重叠或尺寸相同不代表同一蓝图。 */
    public boolean acceptsProjectionTarget(ProjectionTargetView view) {
        if (view == null || view.isReleased() || !view.isAuthorized() || view.getReadout() == null
            || view.getReadout().getDimension() != dimension
            || !blueprintDigest.equals(view.getReadout().getBlueprintDigest())
            || !transform.equals(view.getReadout().getTransform())
            || view.getReadout().getOriginX() != bounds.minX()
            || view.getReadout().getOriginY() != bounds.minY()
            || view.getReadout().getOriginZ() != bounds.minZ()) { return false; }
        return view.getMinX() == bounds.minX() && view.getMinY() == bounds.minY()
            && view.getMinZ() == bounds.minZ()
            && (long) view.getMinX() + view.getSizeX() - 1L == bounds.maxX()
            && (long) view.getMinY() + view.getSizeY() - 1L == bounds.maxY()
            && (long) view.getMinZ() + view.getSizeZ() - 1L == bounds.maxZ();
    }

    /** 创建预览始终扫描完整变换后蓝图，与服务端全域建造一致。 */
    public PlacementScope scope() {
        BlueprintHeader header = previewBlueprint.getHeader();
        return PlacementScope.full(header.getSizeX(), header.getSizeY(), header.getSizeZ());
    }

    /** 完整蓝图的世界边界。 */
    public RegionBounds scopedBounds() {
        return bounds;
    }

    /** 单格移动（步长 1 的便捷重载）。 */
    public void movePlayerSpace(int right, int up, int forward, float playerYawDegrees) {
        movePlayerSpace(right, up, forward, 1, playerYawDegrees);
    }

    /**
     * 单轴有界步长移动。
     *
     * <p>方向仍然必须是「恰好一个轴上的单位向量」，只有幅度可以按步长放大——这是既有契约
     * （bounds 校验语义依赖单轴），不放开成任意向量。</p>
     *
     * @param step 步长（1..{@link #MAX_MOVE_STEP}）
     */
    public void movePlayerSpace(int right, int up, int forward, int step, float playerYawDegrees) {
        requireEditable();
        if (right < -1 || right > 1
            || up < -1 || up > 1
            || forward < -1 || forward > 1
            || Math.abs(right) + Math.abs(up) + Math.abs(forward) != 1) {
            throw new IllegalArgumentException("Player-space movement must be one unit on exactly one axis");
        }
        if (step < 1 || step > MAX_MOVE_STEP) {
            throw new IllegalArgumentException("Player-space movement step must be within 1..MAX_MOVE_STEP");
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
        bounds = MinecraftWorldDomain.current().requireContains(bounds.move(
            (long) deltaX * step, (long) up * step, (long) deltaZ * step));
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
        submitStartedMillis = System.currentTimeMillis();
    }

    public void endSubmit() {
        requestId = 0L;
        submitStartedMillis = 0L;
    }

    /**
     * 提交已持续多久。
     *
     * @param nowMillis 当前时刻
     * @return 毫秒；未在提交中返回 0
     */
    public long submitElapsedMillis(long nowMillis) {
        return isSubmitting() ? Math.max(0L, nowMillis - submitStartedMillis) : 0L;
    }

    /**
     * 终态必达（I7）的本地兜底：提交后长时间收不到任何帧即判定超时。
     *
     * <p>库层超时不可依赖（其 tick 超时只随入站帧推进），判定因此放在客户端自己的 tick 里。</p>
     *
     * @param nowMillis     当前时刻
     * @param timeoutMillis 超时阈值
     * @return 是否判定超时
     */
    public boolean isSubmitExpired(long nowMillis, long timeoutMillis) {
        return isSubmitting() && timeoutMillis > 0L && submitElapsedMillis(nowMillis) >= timeoutMillis;
    }

    /**
     * 会话当前是否可编辑（业务侧<b>唯一</b>的可编辑判据）。
     *
     * <p><b>提交即移交</b>（用户 2026-09-18 的业务语义）：蓝图发出后由服务端接管，玩家不再拥有编辑权。
     * 所有会改会话状态的入口——面板按钮、世界内模式的滚轮与位移、将来新增的交互——都必须查询本方法，
     * 而不是各自复制 {@code isSubmitting()} 判断，更不能依赖下面的异常兜底：屏障的意义是
     * "在任意位置都拦住非法操作"，不是"在某一层崩掉"（第 52 路审查 F-1：世界内模式滚轮是唯一裸露的
     * 写入点，异常被事件总线重抛后直接进了崩溃报告）。</p>
     */
    public boolean isEditable() {
        return !isSubmitting();
    }

    /** 最后一道防线：万一有入口漏了 {@link #isEditable()} 查询，至少不能带着非法状态继续写。 */
    private void requireEditable() {
        if (!isEditable()) {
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
