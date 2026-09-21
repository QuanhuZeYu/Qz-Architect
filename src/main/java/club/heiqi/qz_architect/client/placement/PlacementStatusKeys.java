package club.heiqi.qz_architect.client.placement;

import java.util.Locale;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;

/**
 * 回执结果码 / 投影状态 / 操作码到语言键的映射。
 *
 * <p>集中为纯类，使「每个取值都有文案键」可被单测遍历验证（形参是枚举，遍历即覆盖）；
 * 键必须与 {@code assets/qz_architect/lang/*.lang} 一一对应。</p>
 *
 * <p><b>作业阶段码映射已下线</b>：投影模型不再向客户端发"作业阶段"——投影状态加进度已经表达
 * "建到哪了"，多一张阶段码表就多一处需要两端同步的契约（且它已经没有任何产生点）。</p>
 */
public final class PlacementStatusKeys {

    private PlacementStatusKeys() {}

    /**
     * @param status 回执结果码
     * @return 语言键
     */
    public static String keyOf(Status status) {
        switch (status) {
            case SUCCESS:
                return "qz_architect.placement.result.success";
            case PROJECTION_NOT_FOUND:
                return "qz_architect.placement.result.projection_not_found";
            case OWNER_ONLY:
                return "qz_architect.placement.result.owner_only";
            case STATE_NOT_ALLOWED:
                return "qz_architect.placement.result.state_not_allowed";
            case STALE_BATCH:
                return "qz_architect.placement.result.stale_batch";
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
            case CHUNK_READ_FAILED:
                return "qz_architect.placement.result.chunk_read_failed";
            case CHUNK_LOAD_TIMEOUT:
                return "qz_architect.placement.result.chunk_load_timeout";
            case CHUNK_BUDGET_EXCEEDED:
                return "qz_architect.placement.result.chunk_budget_exceeded";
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
            case WORLD_CHANGED:
                return "qz_architect.placement.result.world_changed";
            case SERVER_STORAGE_UNAVAILABLE:
                return "qz_architect.placement.result.server_storage_unavailable";
            case MOVE_OVERLAP:
                return "qz_architect.placement.result.move_overlap";
            case ALREADY_BUILT:
                return "qz_architect.placement.result.already_built";
            default:
                return "qz_architect.placement.result.failed";
        }
    }

    /**
     * 阶段读数 → 语言键。
     *
     * <p>键名按 {@link ProgressStage} 的枚举名小写拼：阶段两端同名（线上传的是显式码，见
     * {@link ProgressStage#getCode()}），拼键因此不需要第二张同步表——多一张表就多一处会走偏的契约。</p>
     *
     * @param stage 阶段
     * @return 语言键
     */
    public static String stageKey(ProgressStage stage) {
        return "qz_architect.placement.progress.stage." + stage.name().toLowerCase(Locale.ROOT);
    }

    /**
     * 运行相位 → 语言键。
     *
     * <p>它与 {@link #stageKey} 回答两个不同的问题：相位说"这次运行整体到哪一步了"，子相位说
     * "这一步内部在做什么"。两者都来自运行身份，界面因此不必知道作业种类。</p>
     *
     * @param phase 运行相位
     * @return 语言键
     */
    public static String runPhaseKey(RunPhase phase) {
        return "qz_architect.placement.run.phase." + phase.name().toLowerCase(Locale.ROOT);
    }

    /**
     * 等待原因 → 语言键。
     *
     * @param wait 等待原因
     * @return 语言键
     */
    public static String runWaitKey(RunWait wait) {
        return "qz_architect.placement.run.wait." + wait.name().toLowerCase(Locale.ROOT);
    }

    /**
     * 成功回执的文案按<b>操作</b>取（"创建成功"与"填充已受理"是两句不同的话）。
     *
     * @param operation 操作码
     * @return 语言键
     */
    public static String operationKey(Operation operation) {
        switch (operation) {
            case CREATE:
                return "qz_architect.placement.result.projection_created";
            case FILL:
                return "qz_architect.placement.result.fill_accepted";
            case BUILD:
                return "qz_architect.placement.result.build_accepted";
            case CANCEL:
                return "qz_architect.placement.result.projection_cancelled";
            case REEDIT:
                return "qz_architect.placement.result.reedit_ok";
            case REMOVE:
            case MOVE:
            default:
                return "qz_architect.placement.result.operation_ok";
        }
    }

    /**
     * <b>终态</b>回执的成功文案按操作取。
     *
     * <p>只有填充会走到这里需要区别对待：它的受理答复已经是"已受理填充"，
     * 终态再报同一句会让玩家以为建造完成。其余操作的成功答复就是 {@link #operationKey} 那一句。</p>
     *
     * @param operation 操作码
     * @return 语言键
     */
    public static String settledKey(Operation operation) {
        return operation == Operation.FILL
            ? "qz_architect.placement.result.fill_done"
            : operation == Operation.BUILD ? "qz_architect.placement.result.build_done" : operationKey(operation);
    }

    /**
     * @param state 投影状态
     * @return 语言键
     */
    public static String projectionStateKey(ProjectionState state) {
        switch (state) {
            case MARKED:
                return "qz_architect.placement.projection.state.marked";
            case BUILDING:
                return "qz_architect.placement.projection.state.building";
            case COMPLETE:
                return "qz_architect.placement.projection.state.complete";
            case REMOVING:
                return "qz_architect.placement.projection.state.removing";
            case MOVING:
                return "qz_architect.placement.projection.state.moving";
            case SUPPLYING:
                return "qz_architect.placement.projection.state.supplying";
            case CLOSING:
                return "qz_architect.placement.projection.state.closing";
            default:
                return "qz_architect.placement.projection.state.unknown";
        }
    }
}
