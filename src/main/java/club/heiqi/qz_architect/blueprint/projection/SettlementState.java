package club.heiqi.qz_architect.blueprint.projection;

/** 库存责任从预留到交付、无效果证明或待结算的持久状态。 */
public enum SettlementState {
    RESERVED,
    ATTEMPTING,
    SETTLING,
    SETTLED,
    CANCELLED
}
