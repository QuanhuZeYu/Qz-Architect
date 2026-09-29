package club.heiqi.qz_architect.blueprint.projection;

import java.util.Collections;
import java.util.Map;

/**
 * 一次安装单元的实际扣款凭据，只由材料账在整单元扣款预检通过后签发。
 *
 * <p>凭据绑定材料账、本次 run 的不透明身份与单元号；精确物品身份和金额来自真实扣款，退款不得重新
 * 调用成本解释器猜测。执行器只在当前有限工作片持有凭据，成功或退款后随单元释放，不建立全局历史。</p>
 *
 * <p>成功与退款互斥且只结算一次。世界变化证据只是观测事实，不参与退款资格；未知仍能退款，
 * 进入写 API 不能当作已变化。调用方只能依据已有写前状态、写后读回差异或可证明的写入结果置 CHANGED。</p>
 */
public final class UnitChargeReceipt {

    public enum Settlement {
        PENDING,
        SUCCEEDED,
        REFUNDED
    }

    public enum WorldChangeEvidence {
        UNKNOWN,
        CHANGED
    }

    private final MaterialBuffer owner;
    private final Object runToken;
    private final long unitId;
    private final Map<MaterialIdentity, Long> chargedAmounts;
    private final long chargedTotal;
    private Map<MaterialIdentity, Long> refundedAmounts = Collections.emptyMap();
    private long refundedTotal;
    private Settlement settlement = Settlement.PENDING;
    private WorldChangeEvidence worldChangeEvidence = WorldChangeEvidence.UNKNOWN;

    // 只接收材料账已复制并验证的不可变向量，不向调用方开放伪造入口。
    UnitChargeReceipt(MaterialBuffer owner, Object runToken, long unitId, Map<MaterialIdentity, Long> chargedAmounts,
        long chargedTotal) {
        this.owner = owner;
        this.runToken = runToken;
        this.unitId = unitId;
        this.chargedAmounts = chargedAmounts;
        this.chargedTotal = chargedTotal;
    }

    public long getUnitId() {
        return unitId;
    }

    public Map<MaterialIdentity, Long> getChargedAmounts() {
        return chargedAmounts;
    }

    public Map<MaterialIdentity, Long> getRefundedAmounts() {
        return refundedAmounts;
    }

    public long getChargedTotal() {
        return chargedTotal;
    }

    public long getRefundedTotal() {
        return refundedTotal;
    }

    public Settlement getSettlement() {
        return settlement;
    }

    public boolean isSettled() {
        return settlement != Settlement.PENDING;
    }

    public boolean isRefundSettled() {
        return settlement == Settlement.REFUNDED;
    }

    /** 单元已判成功后封住退款口；后续单元失败或 VERIFY 警告不得撤销此结果。 */
    public boolean markSuccessful() {
        if (isSettled()) {
            return false;
        }
        settlement = Settlement.SUCCEEDED;
        return true;
    }

    public WorldChangeEvidence getWorldChangeEvidence() {
        return worldChangeEvidence;
    }

    /** 只接受已证实变化，跨 tick 单调保留；无法证明时保持 UNKNOWN。 */
    public void observeWorldChanged() {
        worldChangeEvidence = WorldChangeEvidence.CHANGED;
    }

    boolean belongsTo(MaterialBuffer buffer, Object currentRunToken) {
        return owner == buffer && runToken == currentRunToken;
    }

    /**
     * 材料账已完成所有可失败预检后调用；提交阶段不分配、不运算、不访问世界。
     *
     * @param refunded 材料账预检时已复制的不可变退款向量；不得别名扣款向量，两者是两份独立记录
     */
    void commitRefund(Map<MaterialIdentity, Long> refunded) {
        refundedAmounts = refunded;
        refundedTotal = chargedTotal;
        settlement = Settlement.REFUNDED;
    }
}
