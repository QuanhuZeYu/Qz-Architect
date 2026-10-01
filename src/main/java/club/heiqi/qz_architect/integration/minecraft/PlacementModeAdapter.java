package club.heiqi.qz_architect.integration.minecraft;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

/**
 * 投影材料流的按 GameType 行为。
 *
 * <ul>
 * <li>{@link #canEditAt}：PREFLIGHT 期间逐位置调用（只有 ADVENTURE 执行原版
 * {@code canPlayerEdit} 规则）。</li>
 * <li>{@link #escrowMaterials}：接收上层按供料模式计算的缺口，只从来源扣实际可得量，
 * 返回 transferred 与可撤回凭据。来源不读写投影容器；部分可得允许带短缺结论成功转入，
 * 累计 S 与余额 B 由投影同笔提交，保存失败由上层撤回来源与目标。</li>
 * <li>{@link #restoreTileEntityData}：FINALIZE 期间逐位置调用，决定该方块是否把蓝图的
 * TileEntity NBT 恢复进世界。Creative 返回 true（完整克隆 NBT）；survival 和 adventure
 * 对<b>被容器门控扩展点判定为容器</b>的方块返回 false，使刚创建的 TileEntity 保持默认，
 * 蓝图物品栏内容不写入世界。<b>门控的查询入口是
 * {@link club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters}</b>
 * （含第三方贡献者），不是原版清单类。</li>
 * </ul>
 */
public interface PlacementModeAdapter {

    boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z);

    /**
     * 按精确缺口扣取可得材料；输入每键必须为正，空表合法，禁止超量或其他身份转入。
     * 返回前的回调异常由来源自行回滚；返回后保存失败调用 undo，仅恢复本笔来源。
     * shortage 不表示没有副作用，调用方始终以 transferred 入账，不能按 verdict 丢弃部分实转。
     */
    Escrow escrowMaterials(EntityPlayerMP player, Map<MaterialRequirement, Long> missing);

    /**
     * FINALIZE 逐位置调用：该模式是否把 {@code tileEntityData} 的蓝图 TileEntity NBT
     * 恢复进世界中 {@code block} 处。返回 false 则保持该位置当前的 TileEntity 不变
     *（APPLY 之后刚创建的默认实体）。
     *
     * <p><b>返回 false 的代价是整份 TE 数据</b>（配置 / 模式 / 能量 / 自定义名，不只物品栏）；
     * 容器门控据此刻意保守，见 {@code ContainerGateAdapter} 的方向与后果说明。</p>
     *
     * <p>metadata 必须向下传：模组的机器方块常靠它区分"哪个 meta 带物品栏"，
     * 只给 Block 会让门控对整类方块一刀切。</p>
     *
     * @param block          目标方块
     * @param metadata       放置目标格的 metadata（0..15）
     * @param tileEntityData 蓝图里的 TE NBT（可为 null = 蓝图没有该格的 TE 数据）
     */
    boolean restoreTileEntityData(Block block, int metadata, ComponentData tileEntityData, boolean classifiedContainer);

    /** BUILD 是否需要材料；源预算与供料信用仍使用各自独立规则。 */
    default boolean requiresMaterials() { return true; }

    String modeName();

    /** 材料托管的结果：充足，或一段人类可读的短缺描述。 */
    final class InventoryVerdict {

        private static final InventoryVerdict SUFFICIENT = new InventoryVerdict(null);

        private final String description;

        private InventoryVerdict(String description) {
            this.description = description;
        }

        public static InventoryVerdict sufficient() {
            return SUFFICIENT;
        }

        public static InventoryVerdict shortage(String description) {
            return new InventoryVerdict(Objects.requireNonNull(description, "description"));
        }

        public boolean isSufficient() {
            return description == null;
        }

        /** 短缺描述；充足时为 null。 */
        public String getDescription() {
            return description;
        }
    }

    /** 一次来源动作的凭据；只描述真实转移，不持有目标容器，更不把短缺等同于零转移。 */
    final class Escrow {

        private final InventoryVerdict verdict;
        private final Map<MaterialIdentity, Long> transferred;
        private final long transferredTotal;
        private final Runnable undo;
        private boolean undone;

        public Escrow(InventoryVerdict verdict, Map<MaterialIdentity, Long> transferred, Runnable undo) {
            this.verdict = Objects.requireNonNull(verdict, "verdict");
            this.undo = Objects.requireNonNull(undo, "undo");
            Map<MaterialIdentity, Long> copy = new LinkedHashMap<MaterialIdentity, Long>();
            long total = 0L;
            for (Map.Entry<MaterialIdentity, Long> entry : Objects.requireNonNull(transferred, "transferred").entrySet()) {
                MaterialIdentity key = Objects.requireNonNull(entry.getKey(), "material key");
                Long amount = Objects.requireNonNull(entry.getValue(), "material amount");
                if (amount.longValue() <= 0L) {
                    throw new IllegalArgumentException("Transferred amount must be positive");
                }
                total = Math.addExact(total, amount.longValue());
                copy.put(key, amount);
            }
            this.transferred = Collections.unmodifiableMap(copy);
            this.transferredTotal = total;
        }

        public InventoryVerdict getVerdict() {
            return verdict;
        }

        public Map<MaterialIdentity, Long> getTransferred() {
            return transferred;
        }

        /** 构造时已完成整向量求和预检，可直接用于单请求 transferred 观测。 */
        public long getTransferredTotal() {
            return transferredTotal;
        }

        /** 验证来源没有越过给定缺口；调用方发现违约时仍须撤回来源。 */
        public void validateAgainst(Map<MaterialRequirement, Long> missing) {
            club.heiqi.qz_architect.blueprint.projection.MaterialAllocation plan =
                club.heiqi.qz_architect.blueprint.projection.MaterialAllocation.plan(missing,transferred);
            long assigned = 0L;
            for (MaterialRequirement requirement : missing.keySet())
                for (long amount : plan.forRequirement(requirement).values()) assigned = Math.addExact(assigned,amount);
            if (assigned != transferredTotal)
                throw new IllegalArgumentException("Source transferred material outside the requested gap");
        }

        /** 仅第一次执行来源撤回；异常上抛，禁止再次执行旧快照而覆盖之后的来源变化。 */
        public void undo() {
            if (!undone) {
                undone = true;
                undo.run();
            }
        }
    }
}
