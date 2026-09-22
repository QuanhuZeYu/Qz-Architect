package club.heiqi.qz_architect.blueprint.placement;

import club.heiqi.qz_architect.blueprint.model.ComponentChange;

/** 仅执行作业门控后显式允许的移除或替换；保留组件由不调用此端口表达。 */
public interface ComponentApplyPort {
    EffectOutcome applyComponent(int x, int y, int z, ComponentChange change);
}
