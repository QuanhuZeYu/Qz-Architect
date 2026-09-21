package club.heiqi.qz_architect.blueprint.projection;

/**
 * 投影生命周期。BUILDING/SUPPLYING 的执行器不跨重启；CLOSING 是持久终结责任，
 * 重启不归一为 MARKED、不自动交付。退完并删档后只能新 CREATE。
 * MOVE 仅未受理 BUILD 时提交锚点，无在途世界状态；线上及存档编码保留删除态的空位。
 */
public enum ProjectionState {
    /** 已标记，等待供料或建造。 */
    MARKED,
    /** 建造中。 */
    BUILDING,
    /** 本轮建造完成，不向玩家发物。 */
    COMPLETE,
    /** 供料中。 */
    SUPPLYING,
    /** 终结中，剩余 B 始终欠同一取消者。 */
    CLOSING;
}
