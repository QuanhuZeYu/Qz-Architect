package club.heiqi.qz_architect.blueprint.job;

/** 控制接纳结果；QUEUED 不承诺动作已中止，重复请求不重复登记责任。 */
public enum ControlReceipt { QUEUED, ALREADY_SATISFIED, NOT_ALLOWED, TERMINAL }
