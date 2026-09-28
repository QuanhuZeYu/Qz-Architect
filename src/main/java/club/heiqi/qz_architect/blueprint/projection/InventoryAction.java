package club.heiqi.qz_architect.blueprint.projection;

/** 责任账上的动作分类；DELIVERY 与 RECLAIM 是独立记账动作。 */
public enum InventoryAction {
    RESERVE,
    BEGIN_ATTEMPT,
    DELIVERY,
    RECLAIM,
    SETTLE,
    CANCEL
}
