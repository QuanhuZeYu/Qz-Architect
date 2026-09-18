package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;

/**
 * 放置终态 / 中止原因 / 作业阶段到语言键的映射。
 *
 * <p>集中为纯类，使「每个状态码都有文案键」可被单测遍历验证；controller 不再持有 private switch
 *（阶段 B 计划 v2 的 D6）。键必须与 {@code assets/qz_architect/lang/*.lang} 一一对应。</p>
 */
public final class PlacementStatusKeys {

    private PlacementStatusKeys() {}

    /**
     * @param status 终态码
     * @return 语言键
     */
    public static String keyOf(Status status) {
        switch (status) {
            case SUCCESS:
                return "qz_architect.placement.result.success";
            case OWNER_ONLY:
                return "qz_architect.placement.result.owner_only";
            case WORLD_CHANGED:
                return "qz_architect.placement.result.world_changed";
            case BUSY:
                return "qz_architect.placement.result.busy";
            case BLUEPRINT_INVALID:
                return "qz_architect.placement.result.blueprint_invalid";
            case BLUEPRINT_TOO_LARGE:
                return "qz_architect.placement.result.blueprint_too_large";
            case MALFORMED_BLUEPRINT:
                return "qz_architect.placement.result.malformed_blueprint";
            case OUT_OF_BOUNDS:
                return "qz_architect.placement.result.out_of_bounds";
            case CHUNK_UNLOADED:
                return "qz_architect.placement.result.chunk_unloaded";
            case CONFLICT:
                return "qz_architect.placement.result.conflict";
            case UNSUPPORTED_TRANSFORM:
                return "qz_architect.placement.result.unsupported_transform";
            case ADVENTURE_DENIED:
                return "qz_architect.placement.result.adventure_denied";
            case NOT_ENOUGH_ITEMS:
                return "qz_architect.placement.result.not_enough_items";
            case NOTHING_PLACEABLE:
                return "qz_architect.placement.result.nothing_placeable";
            case PLACEMENT_FAILED:
                return "qz_architect.placement.result.failed";
            case ROLLBACK_FAILED:
                return "qz_architect.placement.result.rollback_failed";
            case CANCELLED:
                return "qz_architect.placement.result.cancelled";
            case SERVER_STORAGE_UNAVAILABLE:
                return "qz_architect.placement.result.server_storage_unavailable";
            default:
                return "qz_architect.placement.result.failed";
        }
    }

    /**
     * @param reason 中止被拒原因码（见 PlacementCancelPolicy）
     * @return 语言键
     */
    public static String cancelReasonKey(int reason) {
        switch (reason) {
            case 1:
                return "qz_architect.placement.cancel.written";
            case 3:
                return "qz_architect.placement.cancel.id_mismatch";
            default:
                return "qz_architect.placement.cancel.no_job";
        }
    }

    /**
     * @param stageCode    服务端作业阶段码（{@code Stage.wireCode()}：显式稳定码，不再等于枚举序号）
     * @return 语言键
     */
    public static String stageKey(int stageCode) {
        switch (stageCode) {
            case 0:
                return "qz_architect.placement.stage.preflight";
            case 1:
                return "qz_architect.placement.stage.snapshot";
            case 2:
                return "qz_architect.placement.stage.apply";
            case 3:
                return "qz_architect.placement.stage.finalize";
            case 4:
                return "qz_architect.placement.stage.verify";
            case 5:
                return "qz_architect.placement.stage.notify";
            case 6:
                return "qz_architect.placement.stage.rollback";
            case 7:
                return "qz_architect.placement.stage.rollback_finalize";
            case 8:
                return "qz_architect.placement.stage.rollback_verify";
            case 9:
                return "qz_architect.placement.stage.rollback_notify";
            case 10:
                return "qz_architect.placement.stage.done";
            default:
                return "qz_architect.placement.stage.unknown";
        }
    }
}
