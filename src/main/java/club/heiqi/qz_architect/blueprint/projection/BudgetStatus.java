package club.heiqi.qz_architect.blueprint.projection;

/** 预算完整性独立于投影作业状态；只有 VALID 的清单可解释为完整预算 M。 */
public enum BudgetStatus {
    UNKNOWN,
    PARTIAL,
    VALID,
    FAILED
}
