package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.blueprint.capture.BlueprintCaptureAdapter;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.capture.LocalStateSource;
import club.heiqi.qz_architect.blueprint.capture.LocalComponentSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;

/**
 * 内置的原版蓝图创建适配器：把给定来源逐 cell 读成蓝图。
 *
 * <p>它<b>不占用任何特权</b>——与第三方适配器走同一条注册与询问路径；「原版兜底」靠的是
 * {@code CommonProxy.loadComplete} 在冻结前<b>最后注册</b>它（询问顺序 ＝ 注册顺序），
 * 形态与 {@code VanillaContainerGate} 一致。</p>
 *
 * <p>它总是返回来源（不返回 {@code null}），因此只要它注册成功，创建链就一定有人接管。</p>
 */
public final class VanillaWorldCaptureAdapter implements BlueprintCaptureAdapter {

    /** 单例：无状态。 */
    public static final VanillaWorldCaptureAdapter INSTANCE = new VanillaWorldCaptureAdapter();

    private VanillaWorldCaptureAdapter() {}

    @Override
    public CellSource capture(
        BlueprintHeader header,
        LocalStateSource states,
        LocalComponentSource tileEntities) {
        // 原版口径就是「逐格直读」：将两个来源交给稠密 cell 构造器
        return new DenseBlueprintCellSource(header, states, tileEntities,
            club.heiqi.qz_architect.integration.ServerPlacementConfig.decodePolicy());
    }

    @Override
    public String id() {
        return "qz_architect:vanilla_world_capture";
    }

    @Override
    public String toString() {
        return id();
    }
}
