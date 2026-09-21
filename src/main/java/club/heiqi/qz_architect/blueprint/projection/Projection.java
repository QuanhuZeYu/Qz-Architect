package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.placement.LayerSpan;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 一份已移交服务端的投影（核心实体，不依赖 MC 类型）。
 *
 * <p><b>与旧"作业 Job"的关系</b>：旧模型是"一次放置 = 一个全局唯一在途作业"，投射到世界里就结束；
 * 投影是<b>跨会话持久</b>的实体（不变量 P1），一次放置只是"创建一份投影并把它移交服务端"。
 * 分片执行（Segment）是投影内部的一次推进，不是实体本身。</p>
 *
 * <p><b>定义引用</b>：当前把 QZBP 字节直接内联在投影里（{@link #getQzbp()}）。蓝图语义里"定义"是
 * 独立的、可迁移的中间表示，将来应换成"定义 id + 内容寻址"的引用；在那之前内联是唯一不会丢失
 * 定义的形态——投影必须能在重启后独立重建，而重启时客户端文件树并不保证还在原处。</p>
 *
 * <p><b>归属者</b>：权限默认开放（多人协作建造），但归属者<b>永远</b>能编辑自己的投影（不变量 P2）。
 * 因此归属者不是"权限开关"，而是权限判定的兜底下限。</p>
 */
public final class Projection {

    private final long id;
    private final String ownerId;
    private final String ownerName;
    private final int dimension;
    /** 完整变换后蓝图 AABB 的 min 角；层规格另行按作用域偏移。 */
    private int originX;
    private int originY;
    private int originZ;
    private OrthogonalTransform transform;
    /** 层规格；null 表示满域。 */
    private LayerSpan layer;
    /**
     * 投影在世界里占的范围（含层规格收缩后的作用域）。
     *
     * <p><b>必须与 {@link #originX} / {@link #layer} / {@link #transform} 同步</b>：创建时由受理点算出，
     * 移动落定时随新位置重算。它同时是"客户端能看见这里有一份投影"的唯一依据——世界里的框就是它。</p>
     *
     * <p>可为 null：这是<b>当前格式域内的合法未知</b>——产生点是"蓝图读不回来"或"受理时还没算出"，
     * 与旧档无关（旧格式版本的文件根本不会被载入）。为 null 时该投影照旧列在视图里，只是画不出框；
     * 载入时（见 {@code ServerProjectionRegistry#loadProjections}）会尝试按投影自己的参数重建一次，
     * 重建成功即写回。</p>
     */
    private PlacementBounds bounds;
    private final byte[] qzbp;
    private final PlacementMode mode;
    private final boolean force;
    private final MaterialBuffer buffer = new MaterialBuffer();
    /** 材料清单（需要多少）：填充算出需求时一次写定，见 {@link MaterialManifest}。 */
    private final MaterialManifest manifest = new MaterialManifest();
    private final long createdAtMillis;
    private ProjectionState state = ProjectionState.MARKED;
    private long done;
    private long total;
    /**
     * 最近一次已受理的填充批次号（幂等键的一半：投影 id + 递增批次号）。
     *
     * <p>重复投递同一批次必须不产生第二次材料搬运——网络层的重传语义不由本仓保证，
     * 幂等只能落在业务侧。</p>
     */
    private long lastBatchId;

    /**
     * @param id        投影 id（服务端分配，全局唯一且跨重启不重用）
     * @param ownerId   归属者 UUID 字符串
     * @param ownerName 归属者显示名（面板上"参与建造者可看到归属者"用）
     * @param dimension 目标维度
     * @param originX   变换后 AABB min X
     * @param originY   变换后 AABB min Y
     * @param originZ   变换后 AABB min Z
     * @param transform 正交变换
     * @param layer     层规格；null 表示满域
     * @param mode      不可表达槽的处理模式
     * @param force     是否强制覆盖非 air 位置
     * @param qzbp      蓝图字节
     */
    public Projection(
        long id,
        String ownerId,
        String ownerName,
        int dimension,
        int originX,
        int originY,
        int originZ,
        OrthogonalTransform transform,
        LayerSpan layer,
        PlacementMode mode,
        boolean force,
        byte[] qzbp,
        long createdAtMillis) {
        if (id <= 0L) {
            throw new IllegalArgumentException("Projection id must be positive: " + id);
        }
        this.id = id;
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
        this.ownerName = Objects.requireNonNull(ownerName, "ownerName");
        this.dimension = dimension;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.transform = Objects.requireNonNull(transform, "transform");
        this.layer = layer;
        this.mode = Objects.requireNonNull(mode, "mode");
        this.force = force;
        this.qzbp = Objects.requireNonNull(qzbp, "qzbp").clone();
        this.createdAtMillis = createdAtMillis;
    }

    public long getId() {
        return id;
    }

    public String getOwnerId() {
        return ownerId;
    }

    public String getOwnerName() {
        return ownerName;
    }

    public int getDimension() {
        return dimension;
    }

    public int getOriginX() {
        return originX;
    }

    public int getOriginY() {
        return originY;
    }

    public int getOriginZ() {
        return originZ;
    }

    public PlacementBounds getBounds() {
        return bounds;
    }

    /**
     * 设定投影的世界范围。
     *
     * @param bounds 范围；null 表示当前算不出（蓝图读不回来 / 受理时未算出），与旧档无关
     */
    public void setBounds(PlacementBounds bounds) {
        this.bounds = bounds;
    }

    public OrthogonalTransform getTransform() {
        return transform;
    }

    /** @return 层规格；null 表示满域 */
    public LayerSpan getLayer() {
        return layer;
    }

    /** @return 蓝图字节的副本（内联定义引用，见类注释） */
    public byte[] getQzbp() {
        return qzbp.clone();
    }

    public PlacementMode getMode() {
        return mode;
    }

    public boolean isForce() {
        return force;
    }

    public ProjectionState getState() {
        return state;
    }

    public void setState(ProjectionState state) {
        this.state = Objects.requireNonNull(state, "state");
    }

    public MaterialBuffer getBuffer() {
        return buffer;
    }

    public MaterialManifest getManifest() {
        return manifest;
    }

    public long getDone() {
        return done;
    }

    public long getTotal() {
        return total;
    }

    /**
     * 更新进度读数（建造执行器每次上报进度时写回一次）。
     *
     * <p>它服务的是<b>视图同步</b>（列表里的 done/total）；realtime 进度帧另有一条通道、不经过这里。
     * 只发帧不写回的话，任何一次视图刷新（含玩家重登）都会让面板回到 0/0。</p>
     *
     * <p>不落盘：进度是运行态读数，重启后没有可续的执行位置（装载时归零，见
     * {@code ServerProjectionRegistry#loadProjections}）。</p>
     */
    public void setProgress(long done, long total) {
        this.done = done;
        this.total = total;
    }

    /**
     * 把投影搬到新位置（蓝图 §1.2 的「移动」）：锚点、姿态、层规格与世界范围一起换。
     *
     * <p><b>为什么是一个方法而不是四个 setter</b>：它们共同决定作用域，分开设置会让作用域在两次调用
     * 之间短暂自相矛盾（改了锚点还没改姿态时，它既不是旧位置也不是新位置）。落盘与视图同步都读作用域，
     * 因此必须一次性换掉。</p>
     */
    public void moveTo(
        int originX,
        int originY,
        int originZ,
        OrthogonalTransform transform,
        LayerSpan layer,
        PlacementBounds bounds) {
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.transform = Objects.requireNonNull(transform, "transform");
        this.layer = layer;
        this.bounds = bounds;
    }

    public long getLastBatchId() {
        return lastBatchId;
    }

    public void setLastBatchId(long lastBatchId) {
        this.lastBatchId = lastBatchId;
    }

    public long getCreatedAtMillis() {
        return createdAtMillis;
    }

}
