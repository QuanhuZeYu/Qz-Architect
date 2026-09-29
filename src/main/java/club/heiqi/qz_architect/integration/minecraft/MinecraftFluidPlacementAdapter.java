package club.heiqi.qz_architect.integration.minecraft;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerTransaction;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.blueprint.placement.InventoryEffect;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedger;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;

/**
 * 流体源的 APPLY：用一份已冻结的容器事务把一个源方块写进世界，并按 §6.2 结算。
 *
 * <p>顺序固定：目标必须是同一快照可证明的源 → 世界已满足则不扣款 → B 不足则等待 → 扣原供料并推进 ATTEMPTING
 * → 写前落盘 → 世界写。确认效果只交付合法返回物（如空桶）；证明无效果只退原供料一次；回执未知保持 SETTLING，
 * 不退任何东西。失败不回滚世界；写后自然流走由 VERIFY 如实报告，不是退款依据。</p>
 *
 * <p>仅在所属世界的逻辑主线程调用；创造模式不经过容器事务，由编排层绕过。</p>
 */
public final class MinecraftFluidPlacementAdapter {

    /**
     * @throws IllegalArgumentException 事务不是为这份需求冻结的
     * @throws IllegalStateException 事务键已扣过款——每次尝试必须使用新的转移键
     */
    public InventoryEffect applyFluid(FluidRequirement requirement, FluidContainerTransaction transaction,
        WorldWriteContext context) {
        Objects.requireNonNull(requirement, "requirement");
        Objects.requireNonNull(transaction, "transaction");
        Objects.requireNonNull(context, "context");
        if (!transaction.requirement().equals(requirement)) {
            throw new IllegalArgumentException("Container transaction was frozen for another requirement");
        }
        TransferKey key = transaction.key();
        MinecraftPlacementWorldBridge bridge = context.bridge();
        // 准备阶段已排除非源目标；这里用同一解释再确认一次，防止未经准备的目标进入扣款。
        FluidSourceObservation wanted = bridge.targetFluid(context.target());
        if (wanted == null || !wanted.isReliableSource() || !wanted.fluid().equals(requirement.fluid())) {
            return InventoryEffect.notCharged(key, InventoryEffect.Disposition.NOT_APPLICABLE);
        }
        if (bridge.matchesStateBeforeWrite(context.cell(), context.target())) {
            return InventoryEffect.notCharged(key, InventoryEffect.Disposition.ALREADY_SATISFIED);
        }
        PersistentInventoryLedger ledger = context.ledger();
        if (!transaction.covered(ledger)) {
            return InventoryEffect.notCharged(key, InventoryEffect.Disposition.AWAITING_MATERIAL);
        }
        if (!transaction.charge(ledger)) {
            throw new IllegalStateException("Transfer key was already charged: " + key);
        }
        transaction.begin(ledger);
        if (!persistAttempt(context)) {
            // 尝试状态没能落盘就不进入世界：世界未被触碰，证明无效果。
            transaction.noEffect(ledger);
            credit(ledger);
            return new InventoryEffect(key, Collections.<MaterialIdentity, Long>emptyMap(), one(transaction), false);
        }
        ObservedWorldCell cell = context.cell();
        EffectOutcome outcome = bridge.installState(cell.x(), cell.y(), cell.z(), context.target().getContent());
        if (outcome.acceptance() == EffectOutcome.Acceptance.ACCEPTED) {
            transaction.delivered(ledger);
            credit(ledger);
            return new InventoryEffect(key, one(transaction), Collections.<MaterialIdentity, Long>emptyMap(), false);
        }
        if (outcome.sideEffect() == EffectOutcome.SideEffect.NOT_ENTERED) {
            transaction.noEffect(ledger);
            credit(ledger);
            return new InventoryEffect(key, Collections.<MaterialIdentity, Long>emptyMap(), one(transaction), false);
        }
        // 进入宿主后的拒绝或异常不能证明世界未变：保持 SETTLING，现场不回滚，也不退款。
        if (outcome.cause() != null) {
            QzArchitect.LOG.warn("Fluid source write at " + cell + " ended with an unknown effect; settling later",
                outcome.cause());
        }
        transaction.unknown(ledger, unknownCause(outcome));
        return new InventoryEffect(key, Collections.<MaterialIdentity, Long>emptyMap(),
            Collections.<MaterialIdentity, Long>emptyMap(), true);
    }

    private static boolean persistAttempt(WorldWriteContext context) {
        try {
            return context.writeAhead().getAsBoolean();
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            // 与放置桥同口径：落盘钩子的任何可恢复失败都证明世界未被触碰，不能让账本停在 ATTEMPTING。
            QzArchitect.LOG.error("Could not persist the fluid attempt; the world is left untouched", failure);
            return false;
        }
    }

    /** 返还整笔入账；溢出或已有待入账时留在账上，由结算重放继续，不在这里重试或丢弃。 */
    private static void credit(PersistentInventoryLedger ledger) {
        try {
            ledger.creditReturns();
        } catch (ArithmeticException | IllegalStateException deferred) {
            QzArchitect.LOG.warn("Fluid settlement return stays pending until replay", deferred);
        }
    }

    private static Map<MaterialIdentity, Long> one(FluidContainerTransaction transaction) {
        return Collections.singletonMap(transaction.supply(), Long.valueOf(1L));
    }

    /** 原因只记异常类型或回执种类：完整异常已写日志，账本原因必须有界且可编码。 */
    private static String unknownCause(EffectOutcome outcome) {
        return outcome.cause() == null ? "world-write-" + outcome.acceptance().name().toLowerCase(java.util.Locale.ROOT)
            : outcome.cause().getClass().getName();
    }
}
