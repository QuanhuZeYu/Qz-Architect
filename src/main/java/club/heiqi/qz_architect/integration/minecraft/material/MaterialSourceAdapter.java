package club.heiqi.qz_architect.integration.minecraft.material;

import java.util.Map;

import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import net.minecraft.entity.player.EntityPlayerMP;

/**
 * 材料来源扩展点：接收已计算缺口，只扣来源，不读写目标账。
 *
 * <p>返回 null 表示未接管且零副作用；有可得量时允许部分转移，回执准确报告 transferred 与 undo。
 * transferred 每键为正且不得超过对应缺口，不能附带其他身份。shortage 允许带非空 transferred。
 * 回调抛异常前必须由来源自己回滚，调用方拿不到回执时不会猜测来源变更。
 * 返回后目标 S/B 提交或保存失败时，调用方用 undo 撤销这一笔来源；撤回失败必须上抛。</p>
 */
public interface MaterialSourceAdapter {

    String id();

    PlacementModeAdapter.Escrow provide(EntityPlayerMP player, Map<MaterialRequirement, Long> missing);
}
