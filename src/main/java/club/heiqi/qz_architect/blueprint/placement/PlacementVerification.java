package club.heiqi.qz_architect.blueprint.placement;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * VERIFY：对计划中每个写入成员做一次瞬时观察。放置类动作按绑定目标经端口的单一匹配入口比较，
 * 移除类动作要求格为空；跳过类动作没有写入，不参与核对。结果只描述这一刻，不回滚、不退款。
 * 单个成员无法观察（目标不可比较、组件读取失败）只记为该成员不一致，不中断整段核对。
 */
public final class PlacementVerification {
    private PlacementVerification() {}

    /** @throws IllegalStateException 写入成员没有冻结绑定——没有目标就无从核对，不能当作一致 */
    public static VerificationResult verify(PlacementActionPlan plan, PlacementObservationPort observation) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(observation, "observation");
        int matched = 0;
        List<Long> mismatched = new ArrayList<Long>();
        for (PlacementActionPlan.Action action : plan.actions()) {
            PlacementActionPlan.ActionKind kind = action.kind();
            if (isSkip(kind)) continue;
            for (Long member : action.memberIndices()) {
                PlacementActionPlan.Binding binding = plan.binding(member.longValue());
                if (binding == null) throw new IllegalStateException("Written member has no binding: " + member);
                ObservedWorldCell cell = binding.cell();
                if (verifyMember(observation, kind, cell, binding.target())) {
                    matched++;
                } else {
                    mismatched.add(member);
                }
            }
        }
        return new VerificationResult(matched, mismatched);
    }

    /** 流式阶段机逐成员核对，复用与整计划一致的异常和匹配语义。 */
    public static boolean verifyMember(PlacementObservationPort observation, PlacementActionPlan.ActionKind kind,
        ObservedWorldCell cell, EffectivePlacementTarget target) {
        try {
            return kind == PlacementActionPlan.ActionKind.REMOVE_MATCHED
                ? observation.isEmpty(cell.x(), cell.y(), cell.z())
                : observation.matches(cell, target);
        } catch (RuntimeException | LinkageError unobservable) {
            return false;
        }
    }

    static boolean isSkip(PlacementActionPlan.ActionKind kind) {
        return kind == PlacementActionPlan.ActionKind.SKIP_AIR || kind == PlacementActionPlan.ActionKind.SKIP_MATCHED
            || kind == PlacementActionPlan.ActionKind.SKIP_OCCUPIED;
    }
}
