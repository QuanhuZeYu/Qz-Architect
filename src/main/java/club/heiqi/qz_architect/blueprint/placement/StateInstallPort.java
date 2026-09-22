package club.heiqi.qz_architect.blueprint.placement;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** 首写前已收费、权限与资源已检查的单次安装；不得回读校验或自动重放。 */
public interface StateInstallPort {
    EffectOutcome installState(int x, int y, int z, BlueprintContent target);
}
