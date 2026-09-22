package club.heiqi.qz_architect.blueprint.job;

/** 请求只排队，由 owner 在合法边界受理，不是世界动作已经停止的证明。 */
public enum JobControl { PAUSE, RESUME, CANCEL }
