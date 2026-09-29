package club.heiqi.qz_architect.blueprint.projection;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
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
    /** 完整变换后蓝图 AABB 的 min 角；层序不改变作用域。 */
    private int originX;
    private int originY;
    private int originZ;
    private OrthogonalTransform transform;
    /** 全域层序；null 输入归一为 Y 升序。 */
    private LayerOrder layer;
    /**
     * 投影在世界里占的完整变换后蓝图范围。
     *
     * <p><b>必须与 {@link #originX} / {@link #transform} 同步</b>：创建时由受理点算出，
     * 移动落定时随新位置重算。它同时是"客户端能看见这里有一份投影"的唯一依据——世界里的框就是它。</p>
     *
     * <p>可为 null：这是<b>当前格式域内的合法未知</b>——产生点是"蓝图读不回来"或"受理时还没算出"，
     * 与旧档无关（旧格式版本的文件根本不会被载入）。为 null 时该投影照旧列在视图里，只是画不出框；
     * 首次主动 FILL 解码时按投影自己的参数重建并写回；装载与登录列表只读取已有快照，
     * 不为未知边界主动扫描定义。</p>
     */
    private RegionBounds bounds;
    private final byte[] qzbp;
    /** 定义字节不可变，摘要首次主动使用才计算；不因列表加载或每次 FILL 重哈希。 */
    private String qzbpDigest;
    private final PlacementMode mode;
    private final boolean force;
    private final MaterialBuffer buffer = new MaterialBuffer();
    /** 库存转移责任账；扣款、返还只经它改动同一容器 B，并随投影同一份存档提交。 */
    private final PersistentInventoryLedger inventoryLedger;
    /** 材料预算正文；与 budget 元信息经本实体同一次提交。 */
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
    /** 实际累计供入 S，与预算和余额独立；允许 S 大于重算后的预算 M。 */
    private Map<MaterialIdentity, Long> suppliedTotals = Collections.emptyMap();
    /** 仅存在于供料提交与保存之间，不持久化，也不允许跨 tick 留存。 */
    private SupplyCredit pendingSupply;
    private long lastSupplyRequestId;
    private long lastBuildRequestId;
    /** 最近一次已受理的 REMOVE 请求水位，跨重启防止重复清扫。 */
    private long lastRemoveRequestId;
    private boolean buildAccepted;
    /** 终结责任随 CLOSING 持久化，剩余 B 始终欠同一取消者。 */
    private String closingRecipient = "";
    private long closingRequestId;
    private Map<MaterialIdentity, Long> closingOpeningBalance = Collections.emptyMap();
    private BudgetSnapshot budget = BudgetSnapshot.UNKNOWN;
    // 当前持久格式只保存物品正文；恢复后必须重算完整语义预算，禁止沿用旧 VALID/PARTIAL。
    private boolean semanticBudget;

    /**
     * @param id        投影 id（服务端分配，全局唯一且跨重启不重用）
     * @param ownerId   归属者 UUID 字符串
     * @param ownerName 归属者显示名（面板上"参与建造者可看到归属者"用）
     * @param dimension 目标维度
     * @param originX   变换后 AABB min X
     * @param originY   变换后 AABB min Y
     * @param originZ   变换后 AABB min Z
     * @param transform 正交变换
     * @param layer     全域层序；null 输入归一为 Y 升序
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
        LayerOrder layer,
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
        this.layer = layer == null ? LayerOrder.DEFAULT : layer;
        this.mode = Objects.requireNonNull(mode, "mode");
        this.force = force;
        this.qzbp = Objects.requireNonNull(qzbp, "qzbp").clone();
        requireNonNegative(createdAtMillis, "createdAtMillis");
        this.createdAtMillis = createdAtMillis;
        this.inventoryLedger = new PersistentInventoryLedger(this, buffer);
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

    public RegionBounds getBounds() {
        return bounds;
    }

    /**
     * 设定投影的世界范围。
     *
     * @param bounds 范围；null 表示当前算不出（蓝图读不回来 / 受理时未算出），与旧档无关
     */
    public void setBounds(RegionBounds bounds) {
        this.bounds = bounds;
    }

    public OrthogonalTransform getTransform() {
        return transform;
    }

    /** @return 非空全域层序；未指定时为 Y 升序 */
    public LayerOrder getLayer() {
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

    public PersistentInventoryLedger getInventoryLedger() {
        return inventoryLedger;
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
     * <p>存档保留读数但不代表可续执行位置；重启装载时归零，见
     * {@code ServerProjectionRegistry#loadProjections}。</p>
     */
    public void setProgress(long done, long total) {
        requireNonNegative(done, "done");
        requireNonNegative(total, "total");
        if (done > total) {
            throw new IllegalArgumentException("Projection progress exceeds total");
        }
        this.done = done;
        this.total = total;
    }

    /** 锚点与边界同笔提交；平移不修改姿态、层序、预算或材料。 */
    public void moveTo(int originX, int originY, int originZ, RegionBounds bounds) {
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.bounds = bounds;
    }

    public long getLastBatchId() {
        return lastBatchId;
    }

    public void setLastBatchId(long lastBatchId) {
        requireNonNegative(lastBatchId, "lastBatchId");
        this.lastBatchId = lastBatchId;
    }

    public Map<MaterialIdentity, Long> getSuppliedTotals() {
        return suppliedTotals;
    }

    /** 存档恢复用；运行时供料必须经 creditSupply，不能用整表 setter 伪造撤回。 */
    public void setSuppliedTotals(Map<MaterialIdentity, Long> suppliedTotals) {
        requireNoPendingSupply();
        this.suppliedTotals = copyAmounts(suppliedTotals);
    }

    /**
     * 同笔提交实际供入 S 与余额 B；两个整向量的正数及溢出预检全部通过才改变任一账。
     * 调用方先后核验来源动作前后的投影/请求/需求身份，在共享材料临界段保存后结束凭据。
     * 保存失败先 rollback 再撤回来源；预算、预留、消费与 buildAccepted 均不因供料改变。
     */
    public SupplyCredit creditSupply(Map<MaterialIdentity, Long> transferred) {
        requireNoPendingSupply();
        Map<MaterialIdentity, Long> copied = copyAmounts(transferred);
        Map<MaterialIdentity, Long> next = new LinkedHashMap<MaterialIdentity, Long>(suppliedTotals);
        for (Map.Entry<MaterialIdentity, Long> entry : copied.entrySet()) {
            Long before = next.get(entry.getKey());
            next.put(entry.getKey(), Long.valueOf(Math.addExact(
                before == null ? 0L : before.longValue(), entry.getValue().longValue())));
        }
        Map<MaterialIdentity, Long> nextTotals = Collections.unmodifiableMap(next);
        SupplyCredit receipt = new SupplyCredit(this, suppliedTotals);
        receipt.destination = buffer.credit(copied);
        suppliedTotals = nextTotals;
        pendingSupply = receipt;
        return receipt;
    }

    private void requireNoPendingSupply() {
        if (pendingSupply != null) {
            throw new IllegalStateException("Supply credit must settle before another supply mutation");
        }
    }

    /** 供料目标凭据只持有本笔历史；余额锁阻止后续材料变更覆盖撤回依据。 */
    public static final class SupplyCredit {
        private final Projection owner;
        private final Map<MaterialIdentity, Long> previousTotals;
        private MaterialBuffer.CreditReceipt destination;
        private boolean settled;

        private SupplyCredit(Projection owner, Map<MaterialIdentity, Long> previousTotals) {
            this.owner = owner;
            this.previousTotals = previousTotals;
        }

        public void commit() {
            settle(false);
        }

        public void rollback() {
            settle(true);
        }

        private void settle(boolean rollback) {
            if (settled) {
                return;
            }
            if (owner.pendingSupply != this) {
                throw new IllegalStateException("Supply credit no longer owns its projection");
            }
            if (rollback) {
                destination.rollback();
                owner.suppliedTotals = previousTotals;
            } else {
                destination.commit();
            }
            owner.pendingSupply = null;
            settled = true;
        }
    }

    public long getLastSupplyRequestId() {
        return lastSupplyRequestId;
    }

    public void setLastSupplyRequestId(long requestId) {
        requireNonNegative(requestId, "lastSupplyRequestId");
        lastSupplyRequestId = requestId;
    }

    public long getLastBuildRequestId() {
        return lastBuildRequestId;
    }

    public void setLastBuildRequestId(long requestId) {
        requireNonNegative(requestId, "lastBuildRequestId");
        lastBuildRequestId = requestId;
    }

    public long getLastRemoveRequestId() {
        return lastRemoveRequestId;
    }

    public void setLastRemoveRequestId(long requestId) {
        requireNonNegative(requestId, "lastRemoveRequestId");
        lastRemoveRequestId = requestId;
    }

    public boolean isBuildAccepted() {
        return buildAccepted;
    }

    public void setBuildAccepted(boolean buildAccepted) {
        this.buildAccepted = buildAccepted;
    }

    public String getClosingRecipient() {
        return closingRecipient;
    }

    public long getClosingRequestId() {
        return closingRequestId;
    }

    public Map<MaterialIdentity, Long> getClosingOpeningBalance() {
        return closingOpeningBalance;
    }

    /** 接收者、请求身份和期初余额共同构成责任，必须一次提交；空责任使用空串、0 与空表。 */
    public void setClosing(String recipient, long requestId, Map<MaterialIdentity, Long> openingBalance) {
        Objects.requireNonNull(recipient, "recipient");
        requireNonNegative(requestId, "closingRequestId");
        Map<MaterialIdentity, Long> copy = copyAmounts(openingBalance);
        if (recipient.isEmpty() ? requestId != 0L || !copy.isEmpty() : requestId == 0L) {
            throw new IllegalArgumentException("Incomplete projection closing responsibility");
        }
        if (!recipient.isEmpty() && !java.util.UUID.fromString(recipient).toString().equalsIgnoreCase(recipient)) {
            throw new IllegalArgumentException("Closing recipient must be a UUID");
        }
        closingRecipient = recipient;
        closingRequestId = requestId;
        closingOpeningBalance = copy;
    }

    /** 迟到的已证明返还仍属于同一取消者；重放已清零的返还不会再次扩张期初责任。 */
    void includeClosingReturns(Map<MaterialIdentity, Long> returnedBalances) {
        if (closingRecipient.isEmpty()) return;
        Map<MaterialIdentity, Long> updated = new LinkedHashMap<MaterialIdentity, Long>(closingOpeningBalance);
        for (Map.Entry<MaterialIdentity, Long> entry : returnedBalances.entrySet()) {
            long returned = Math.subtractExact(entry.getValue().longValue(), buffer.amountOf(entry.getKey()));
            updated.put(entry.getKey(), Math.addExact(updated.getOrDefault(entry.getKey(), 0L), returned));
        }
        closingOpeningBalance = Collections.unmodifiableMap(updated);
    }

    public BudgetSnapshot getBudget() {
        return budget;
    }

    public boolean hasSemanticBudget() {
        return semanticBudget;
    }

    /** 完整定义的 SHA-256；同一投影只计算一次，纯平移与层序不会失效。 */
    public String getQzbpDigest() {
        if (qzbpDigest == null) {
            qzbpDigest = BudgetIdentity.digest(qzbp);
        }
        return qzbpDigest;
    }

    /** 新代整体重置贡献和游标；不改容器、历史供入或已受理 BUILD。 */
    public long beginBudget(String identity, long expectedVolume) {
        long generation = Math.addExact(budget.getGeneration(), 1L);
        BudgetSnapshot next = new BudgetSnapshot(BudgetStatus.PARTIAL, generation, identity, 0L, expectedVolume);
        manifest.replace(Collections.<MaterialRequirement, Long>emptyMap());
        budget = next;
        semanticBudget = true;
        return generation;
    }

    /**
     * 规范扫描片的唯一提交门：世代、旧前缀与贡献共同校验，重复片和迟到片返回 false。
     * 调用方在服务端主线程串行推进；全量算术完成前不提交正文或元信息。
     */
    public boolean advanceBudget(long generation, long expectedPrefix, long nextPrefix,
        Map<MaterialRequirement, Long> contributions) {
        return advanceBudget(generation, expectedPrefix, nextPrefix, contributions, Collections.emptyMap());
    }

    public boolean advanceBudget(long generation, long expectedPrefix, long nextPrefix,
        Map<MaterialRequirement, Long> contributions,
        Map<FluidRequirement, Long> fluidContributions) {
        if (!acceptsBudgetPrefix(generation, expectedPrefix)) {
            return false;
        }
        if (nextPrefix <= expectedPrefix || nextPrefix > budget.getExpectedVolume()) {
            throw new IllegalArgumentException("Budget prefix must advance within the expected volume");
        }
        BudgetStatus status = nextPrefix == budget.getExpectedVolume() ? BudgetStatus.VALID : BudgetStatus.PARTIAL;
        BudgetSnapshot next = new BudgetSnapshot(status, generation, budget.getIdentity(), nextPrefix,
            budget.getExpectedVolume());
        manifest.append(contributions, fluidContributions);
        budget = next;
        return true;
    }

    /** 定义解析失败尚无体积时开启失败新代；清除旧贡献，不伪造扫描体积。 */
    public long failBudget(String identity) {
        long generation = Math.addExact(budget.getGeneration(), 1L);
        BudgetSnapshot next = new BudgetSnapshot(BudgetStatus.FAILED, generation, identity, 0L, 0L);
        manifest.replace(Collections.<MaterialRequirement, Long>emptyMap());
        budget = next;
        semanticBudget = true;
        return generation;
    }

    /** 失败保留本代已提交的 P；同样拒绝旧任务，失败态不接受后续片。 */
    public boolean failBudget(long generation, long expectedPrefix) {
        if (!acceptsBudgetPrefix(generation, expectedPrefix)) {
            return false;
        }
        budget = new BudgetSnapshot(BudgetStatus.FAILED, generation, budget.getIdentity(), expectedPrefix,
            budget.getExpectedVolume());
        return true;
    }

    private boolean acceptsBudgetPrefix(long generation, long expectedPrefix) {
        return budget.getStatus() == BudgetStatus.PARTIAL && budget.getGeneration() == generation
            && budget.getScannedPrefix() == expectedPrefix;
    }

    /** codec 已验证的元信息与完整正文一次恢复；不提供给运行生产者绕开世代约束。 */
    void restoreBudget(BudgetSnapshot restored, Map<MaterialRequirement, Long> amounts) {
        Objects.requireNonNull(restored, "budget");
        // P1/P2 的 UNKNOWN 可能带旧尾扫正文，首次主动使用才重置；已知新代零前缀则不可能有贡献。
        if (restored.getStatus() != BudgetStatus.UNKNOWN && restored.getScannedPrefix() == 0L
            && !Objects.requireNonNull(amounts, "amounts").isEmpty()) {
            throw new IllegalArgumentException("Unscanned budget cannot contain material contributions");
        }
        manifest.replace(amounts);
        budget = restored;
        semanticBudget = false;
    }

    private static Map<MaterialIdentity, Long> copyAmounts(Map<MaterialIdentity, Long> amounts) {
        Objects.requireNonNull(amounts, "amounts");
        Map<MaterialIdentity, Long> copy = new LinkedHashMap<MaterialIdentity, Long>();
        for (Map.Entry<MaterialIdentity, Long> entry : amounts.entrySet()) {
            MaterialIdentity key = Objects.requireNonNull(entry.getKey(), "material key");
            Long amount = Objects.requireNonNull(entry.getValue(), "material amount");
            if (amount.longValue() <= 0L) {
                throw new IllegalArgumentException("Material amount must be positive: " + amount);
            }
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void requireNonNegative(long value, String field) {
        if (value < 0L) {
            throw new IllegalArgumentException(field + " must be non-negative: " + value);
        }
    }

    public long getCreatedAtMillis() {
        return createdAtMillis;
    }

}
