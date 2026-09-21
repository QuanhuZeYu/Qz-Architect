package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

/**
 * 投影材料流的按 GameType 行为。
 *
 * <ul>
 * <li>{@link #canEditAt}：PREFLIGHT 期间逐位置调用（只有 ADVENTURE 执行原版
 * {@code canPlayerEdit} 规则）。</li>
 * <li>{@link #escrowMaterials}：<b>每段 PREFLIGHT 结束时</b>针对该段聚合后的需求调用一次（段差额，
 * 不是整份蓝图），把「本段需求 − 容器已有」的差额<b>托管进投影虚拟容器</b>（不变量 P5：材料只能经填充
 * 进入、经建造消耗）。这是材料离开玩家的<b>唯一</b>入口；真实扣减在每个安装单元的首个世界 API 之前从容器
 * 完成，不再回看物品栏。短缺时整份拒绝、不做部分搬运——半份材料留在容器里既过不了需求，也退不出
 *（玩家不能从容器取物）。</li>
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
     * 把差额材料托管进投影容器。
     *
     * <p>实现必须<b>原子</b>：不足时物品栏与容器都保持调用前状态；中途失败也由实现自己还原
     * （调用方不为此回滚）。返回的 {@link Escrow} 带上撤销入口，供调用方在<b>后续步骤失败</b>时
     * 使用——托管的落盘发生在调用方一侧，那一步失败必须能把材料原样退回给玩家。</p>
     *
     * @param player   发起填充的玩家
     * @param required 需求（按身份聚合）
     * @param buffer   投影虚拟容器（就地写入差额）
     * @return 托管凭据（结论 + 撤销入口）
     */
    Escrow escrowMaterials(EntityPlayerMP player, MaterialRequirements required, MaterialBuffer buffer);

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
    boolean restoreTileEntityData(Block block, int metadata, TileEntityData tileEntityData);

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

    /**
     * 一次托管的凭据：结论 + 撤销入口。
     *
     * <p><b>为什么需要撤销</b>：托管把材料从物品栏移进了容器，而"这次填充能否成立"的最后一步
     * （容器状态落盘）在调用方那一侧。没有撤销入口时，落盘失败只能让材料留在内存容器里——
     * 崩服后重启按磁盘重建，材料既不在背包也不在容器里，玩家凭空损失。</p>
     */
    final class Escrow {

        private final InventoryVerdict verdict;
        private final Runnable undo;

        /**
         * @param verdict 托管结论
         * @param undo    撤销入口（把物品栏与容器一起还原到调用前）
         */
        public Escrow(InventoryVerdict verdict, Runnable undo) {
            this.verdict = Objects.requireNonNull(verdict, "verdict");
            this.undo = Objects.requireNonNull(undo, "undo");
        }

        public InventoryVerdict getVerdict() {
            return verdict;
        }

        /** 撤销这次托管；<b>不可重复调用</b>（第二次是空操作还是还原旧快照由实现决定，调用方只调一次）。 */
        public void undo() {
            undo.run();
        }
    }
}
