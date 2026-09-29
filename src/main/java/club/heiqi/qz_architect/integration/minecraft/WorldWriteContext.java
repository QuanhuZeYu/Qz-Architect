package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedger;

/**
 * 一次世界写的上下文：写到哪一格、写成什么、向哪本账结算，以及写前落盘钩子。
 *
 * <p>{@code writeAhead} 在 ATTEMPTING 已记入账本、进入世界写之前调用；返回 false 表示尝试状态没能持久化，
 * 调用方必须放弃写入并按证明无效果结算。</p>
 */
public final class WorldWriteContext {
    private final MinecraftPlacementWorldBridge bridge;
    private final ObservedWorldCell cell;
    private final EffectivePlacementTarget target;
    private final PersistentInventoryLedger ledger;
    private final BooleanSupplier writeAhead;

    public WorldWriteContext(MinecraftPlacementWorldBridge bridge, ObservedWorldCell cell,
        EffectivePlacementTarget target, PersistentInventoryLedger ledger, BooleanSupplier writeAhead) {
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        this.cell = Objects.requireNonNull(cell, "cell");
        this.target = Objects.requireNonNull(target, "target");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.writeAhead = Objects.requireNonNull(writeAhead, "writeAhead");
    }

    public MinecraftPlacementWorldBridge bridge() { return bridge; }
    public ObservedWorldCell cell() { return cell; }
    public EffectivePlacementTarget target() { return target; }
    public PersistentInventoryLedger ledger() { return ledger; }
    public BooleanSupplier writeAhead() { return writeAhead; }
}
