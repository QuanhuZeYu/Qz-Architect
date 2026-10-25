package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;

/**
 * cell 扫描与模型编译的只读输入；不携带提交、编辑或作业权限。
 * 来源改变蓝图对象时由持有者重建预览，位置与作用域沿现有同步入口失效。
 */
public interface GhostPreviewSource {
    Blueprint getBlueprint();
    RegionBounds getBounds();
    PlacementScope scope();
    MinecraftContentRules getRules();
    boolean isForce();

    /** 完整内容身份与世界范围均已证明相同，才允许绑定服务端逐格事实。 */
    boolean acceptsProjectionTarget(ProjectionTargetView view);
}
