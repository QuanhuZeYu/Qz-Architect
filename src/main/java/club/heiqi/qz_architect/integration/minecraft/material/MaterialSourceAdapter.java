package club.heiqi.qz_architect.integration.minecraft.material;

import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import net.minecraft.entity.player.EntityPlayerMP;

/**
 * 材料来源扩展点：<b>由谁把填充所需的材料交进投影容器</b>（蓝图 §3 第 7 项）。
 *
 * <p><b>为什么是扩展点</b>：默认来源是玩家物品栏，但"材料从哪来"与放置语义无关——箱子、抽屉、
 * ME 网络都可以是来源。把它做成与状态 / 计价 / 门控同族的扩展点之后，第三方接一条来源不必改放置链路。</p>
 *
 * <p><b>契约</b>：</p>
 * <ul>
 * <li>实现必须<b>原子</b>：不足时来源侧与容器都保持调用前状态（调用方不会为此回滚）；</li>
 * <li>返回 {@code null} 表示<b>本来源不接管这次填充</b>——查询会继续问下一个来源；
 * 全部来源都不接管时，调用方回落到"当前 GameType 的物品栏语义"；</li>
 * <li>返回非 null 时必须给出可撤销凭据（{@link PlacementModeAdapter.Escrow#undo()}）：
 * 容器状态的落盘在调用方那一侧，那一步失败要把材料原样退回。</li>
 * </ul>
 */
public interface MaterialSourceAdapter {

    /** @return 来源的稳定标识（用于诊断快照与冲突报错） */
    String id();

    /**
     * 把「需求 − 容器已有」的差额搬进容器。
     *
     * @param player   发起填充的玩家
     * @param required 需求（按身份聚合）
     * @param buffer   投影容器（就地写入差额）
     * @return 托管凭据；<b>null 表示不接管</b>（由下一个来源或默认物品栏语义接手）
     */
    PlacementModeAdapter.Escrow provide(
        EntityPlayerMP player, MaterialRequirements required, MaterialBuffer buffer);
}
