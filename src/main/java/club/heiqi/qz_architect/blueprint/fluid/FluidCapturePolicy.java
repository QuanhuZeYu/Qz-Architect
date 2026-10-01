package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/**
 * 捕获侧的源流体判定：只有可证明的源才保留捕获内容，其余液体一律转为显式忽略。
 *
 * <p>显式忽略仍携带原贡献者给出的完整内容与原因，因此既不是空气，也不会被清理或覆盖；
 * 下游按「未观察/忽略」语义处理，禁止把它当作可安装目标。</p>
 */
public final class FluidCapturePolicy {
    private static final String PROVABLE_ONLY = "只有可证明的源流体才能被捕获";

    private FluidCapturePolicy() {}

    /** 可证明的源原样保留观察内容；流动、下落与无法判定的液体转为显式忽略。 */
    public static BlueprintContent preserveIfProven(FluidSourceObservation observation,
        BlueprintContent captured) {
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(captured, "captured");
        if (observation.isReliableSource()) {
            return captured;
        }
        return preserveUnprovable(captured, cause(observation));
    }

    /** 宿主没有声明流体源判定能力时也只能显式忽略：液体不能因为缺少解释就变成空气或普通方块。 */
    public static BlueprintContent preserveUnprovable(BlueprintContent captured, String cause) {
        Objects.requireNonNull(captured, "captured");
        Objects.requireNonNull(cause, "cause");
        return BlueprintContent.unknown(captured.source(),
            CaptureIgnoreReason.undeterminedFluid(captured, cause), captured.completeness());
    }

    private static String cause(FluidSourceObservation observation) {
        switch (observation.kind()) {
            case FLOWING: return "流体处于流动状态，" + PROVABLE_ONLY;
            case FALLING: return "流体处于下落状态，" + PROVABLE_ONLY;
            case UNKNOWN:
                return observation.cause() == null ? "无法判定该液体是否为源流体" : observation.cause();
            default: throw new IllegalArgumentException("源流体不进入忽略路径: " + observation.kind());
        }
    }
}
