package club.heiqi.qz_architect.blueprint.placement;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** 瞬时目标观察，不是写后验证或跨调用快照；读取失败以异常传播，不能折成不匹配。 */
public interface TargetProbePort {
    enum Comparison {
        /** APPLY 事前比较状态，保留状态和属性两次读取。 */
        STATE_BEFORE_WRITE,
        /** 状态匹配后只比较组件是否存在。 */
        COMPONENT_PRESENCE,
        /** 状态匹配后按宿主是否应有组件判断；省略组件不等于世界中必须没有组件。 */
        HOST_COMPONENT_PRESENCE,
        /** 状态匹配后按宿主规范比较完整组件。 */
        EXACT_COMPONENT
    }
    boolean probeTarget(int x, int y, int z, BlueprintContent target, Comparison comparison);
}
