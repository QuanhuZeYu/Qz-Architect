package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.projection.InventoryAction;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedger;
import club.heiqi.qz_architect.blueprint.projection.SettlementRecord;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;

/**
 * 一次容器供料的冻结条款：在任何扣款前锁定「用哪一个原供料、满足哪一份需求、效果确认后返回什么」。
 *
 * <p>一个事务恰好对应一个原供料单位：扣一个、确认后按合法返回物交付，证明无效果退回这一个，
 * 未知则两条线都不动。条款只从一份已证明整份覆盖需求的容器动作冻结；部分剩余无法证明去向，一律拒绝。</p>
 */
public final class FluidContainerTransaction {
    private static final long ONE = 1L;

    private final TransferKey key;
    private final FluidRequirement requirement;
    private final MaterialIdentity supply;
    private final SettlementRecord.LegalReturn legalReturn;
    private final SettlementRecord.Origin origin;

    private FluidContainerTransaction(TransferKey key, FluidRequirement requirement, MaterialIdentity supply,
        SettlementRecord.LegalReturn legalReturn, SettlementRecord.Origin origin) {
        this.key = key;
        this.requirement = requirement;
        this.supply = supply;
        this.legalReturn = legalReturn;
        this.origin = origin;
    }

    /**
     * @param legalIdentity 容器动作声明的返回物在材料账中的身份；动作没有返回物时必须为 null
     * @throws IllegalArgumentException 动作不是为这份需求做的、没有整份消耗、返回部分容器，
     *     或返回物身份与动作声明不一致
     */
    public static FluidContainerTransaction of(TransferKey key, FluidRequirement requirement,
        FluidContainerAction action, MaterialIdentity supply, MaterialIdentity legalIdentity,
        SettlementRecord.Origin origin) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(requirement, "requirement");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(supply, "supply");
        Objects.requireNonNull(origin, "origin");
        if (!action.requirement().equals(requirement)) {
            throw new IllegalArgumentException("Container action was made for another requirement");
        }
        if (action.consumedUnits() != requirement.units() || action.remainingUnits() != 0L) {
            throw new IllegalArgumentException("Container action does not consume exactly the requirement");
        }
        FluidContainerReturn declared = action.returnValue();
        if (declared.kind() == FluidContainerReturn.Kind.PARTIAL) {
            throw new IllegalArgumentException("A partially filled return cannot be settled as one unit");
        }
        if (declared.isPresent() != (legalIdentity != null)) {
            throw new IllegalArgumentException("Legal return identity does not match the declared return");
        }
        SettlementRecord.LegalReturn legal = legalIdentity == null ? SettlementRecord.LegalReturn.none()
            : SettlementRecord.LegalReturn.of(legalIdentity, ONE);
        return new FluidContainerTransaction(key, requirement, supply, legal, origin);
    }

    public TransferKey key() { return key; }
    public FluidRequirement requirement() { return requirement; }
    /** 被扣除的原供料身份（如水桶）。 */
    public MaterialIdentity supply() { return supply; }
    public SettlementRecord.LegalReturn legalReturn() { return legalReturn; }
    public SettlementRecord.Origin origin() { return origin; }

    /** B 是否足以支付这一个原供料；只读。 */
    public boolean covered(PersistentInventoryLedger ledger) {
        return ledger.covers(supply, ONE);
    }

    /** 扣除原供料并冻结返回物条款；同键同条款重放不二次扣款。 */
    public boolean charge(PersistentInventoryLedger ledger) {
        return ledger.reserve(key, InventoryAction.DELIVERY, ONE, supply, origin, legalReturn);
    }

    public void begin(PersistentInventoryLedger ledger) { ledger.beginAttempt(key); }
    public void delivered(PersistentInventoryLedger ledger) { ledger.commitDelivery(key, ONE); }
    public void noEffect(PersistentInventoryLedger ledger) { ledger.recordNoEffect(key, ONE); }
    public void unknown(PersistentInventoryLedger ledger, String cause) { ledger.markUnknown(key, ONE, cause); }
}
