package club.heiqi.qz_architect.blueprint.placement;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** 使用桥绑定的规则解析目标；不观察或修改世界，不授予权限，也不携带宿主句柄。 */
public interface PlacementPreparationPort {
    PreparationResult prepare(BlueprintContent target);
}
