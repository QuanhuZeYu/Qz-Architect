package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ExpectedActual;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.FirstFailure;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;

/**
 * 回执载荷 → 玩家可读的失败文本。
 *
 * <p>集中成一个纯类而不是留在各个屏幕里：放置面板与控制台都要这一段，而「哪一格、期望什么、实际什么」
 * 的拼法必须一致——同一份回执在两个界面上给出不同说法，玩家会以为是两次不同的失败。</p>
 *
 * <p><b>未知与空气必须分开</b>：服务端没采到的现场（{@code null}）显示为"未知"，
 * 不能退化成 {@code minecraft:air}——那会让「诊断不了」看起来像「世界确实是空的」。</p>
 */
public final class PlacementFailureText {

    private PlacementFailureText() {}

    /**
     * @param detail 回执载荷；可为 null
     * @return 一行失败文本；无载荷时为空串（不制造"失败：null"）
     */
    public static String describe(ResultDetail detail) {
        if (detail == null || detail.getKind() == ResultDetail.Kind.NONE) {
            return "";
        }
        if (detail.getKind() == ResultDetail.Kind.POSITION) {
            return position(detail.getX(), detail.getY(), detail.getZ());
        }
        FirstFailure failure = detail.getFailure();
        if (failure == null) {
            return "";
        }
        StringBuilder text = new StringBuilder(96);
        text.append(ClientFeedback.describe("qz_architect.placement.failure.first_failure",
            ClientFeedback.describe(PlacementStatusKeys.keyOf(failure.getOriginalStatus())),
            ClientFeedback.describe(PlacementStatusKeys.stageKey(failure.getStage()))));
        if (detail.isPositioned()) {
            text.append(' ').append(position(detail.getX(), detail.getY(), detail.getZ()));
        }
        ExpectedActual states = failure.getExpectedActual();
        if (states != null) {
            text.append(' ').append(ClientFeedback.describe("qz_architect.placement.failure.states",
                summary(states.getExpected()), summary(states.getActual())));
            if (states.isTruncated()) {
                text.append(ClientFeedback.describe("qz_architect.placement.failure.summary_truncated"));
            }
        }
        return text.toString();
    }

    /** 只接收已授权、已采纳的全域摘要；显示证据不产生匹配或结算事实。 */
    public static String observation(
        club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout.ObservationSummary summary) {
        if (summary == null || !summary.isPresent()) {
            return ClientFeedback.describe("qz_architect.hud.condition.unobserved");
        }
        String counts = ClientFeedback.describe("qz_architect.placement.observation.counts",
            summary.getSatisfied(), summary.getMissing(), summary.getContentPending(), summary.getUnobserved(),
            summary.getUnsupported(), summary.getIgnored());
        String identity = ClientFeedback.describe("qz_architect.placement.observation.identity",
            summary.getTargetGeneration(), summary.getRuleGeneration(), summary.getObservationGeneration(),
            summary.getConnectionEpoch(), summary.getChunkEpoch(), summary.getBatch());
        String cause = summary.getDiagnostic();
        return counts + "\n" + identity + (cause.isEmpty() ? "" : "\n" + cause);
    }

    private static String position(int x, int y, int z) {
        return ClientFeedback.describe("qz_architect.placement.failure.position",
            Integer.valueOf(x), Integer.valueOf(y), Integer.valueOf(z));
    }

    private static String summary(String text) {
        return text == null
            ? ClientFeedback.describe("qz_architect.placement.failure.summary_unknown")
            : text;
    }
}
