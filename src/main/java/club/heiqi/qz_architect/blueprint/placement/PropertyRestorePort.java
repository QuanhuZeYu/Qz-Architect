package club.heiqi.qz_architect.blueprint.placement;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** 恢复已安装目标的精确属性；与安装使用同一桥绑定的规则。 */
public interface PropertyRestorePort {
    EffectOutcome restoreProperties(int x, int y, int z, BlueprintContent target);
}
