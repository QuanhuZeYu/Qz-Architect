package club.heiqi.qz_architect.blueprint.ghost;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;

/** 供模型适配器读取的局部蓝图状态视图。 */
public interface GhostStateView {

    club.heiqi.qz_architect.blueprint.model.BlueprintContent content(long localX, long localY, long localZ);

    default BlueprintState get(long localX, long localY, long localZ) { return content(localX, localY, localZ).getState(); }
}
