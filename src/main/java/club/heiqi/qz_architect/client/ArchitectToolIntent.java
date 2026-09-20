package club.heiqi.qz_architect.client;

/**
 * 建筑师工具「右键命中方块」的意图判定（153 方案 A）。
 *
 * <p>右键方块有三个可能的归属，顺序不能含糊：**世界内放置模式优先**（右键方块 = 返回面板，这是裁定④
 * 以来的既有语义，玩家在那个模式里几乎总是看着方块操作），其次才是捕获状态机（潜行 = 取消，否则推进
 * 「设第一角 → 预览 → 保存」）。优先级写反的后果是实机可感知的：世界内模式里右键一下会意外开始框选。</p>
 *
 * <p>判定被抽成纯函数，是因为这条接线只在实机里跑得到（物品右键 → 客户端代理 → 两个控制器都依赖
 * {@code Minecraft} 单例），否则优先级回归只能靠肉眼复查。</p>
 */
public final class ArchitectToolIntent {

    private ArchitectToolIntent() {}

    /** 右键方块要执行的动作。 */
    public enum Action {
        /** 切换世界内放置模式（进入或返回面板）。 */
        TOGGLE_WORLD_MODE,
        /** 取消当前捕获选区 / 预览。 */
        CANCEL_CAPTURE,
        /** 推进捕获状态机（设第一角 / 进预览 / 保存）。 */
        ADVANCE_CAPTURE
    }

    /** 右键<b>空气</b>要执行的动作。 */
    public enum AirAction {
        /** 切换世界内放置模式（没有会话时按既有流程打开档案）。 */
        TOGGLE_WORLD_MODE,
        /** 打开投影面板：已经放下的那几份蓝图。 */
        OPEN_PROJECTIONS
    }

    /**
     * @param worldModeActive 世界内放置模式是否已激活
     * @param sneaking        玩家是否潜行
     * @return 该次右键方块的动作
     */
    public static Action of(boolean worldModeActive, boolean sneaking) {
        if (worldModeActive) {
            return Action.TOGGLE_WORLD_MODE;
        }
        return sneaking ? Action.CANCEL_CAPTURE : Action.ADVANCE_CAPTURE;
    }

    /**
     * 右键<b>空气</b>的归属：世界内模式优先，其次潜行 = 投影面板，否则世界内模式切换。
     *
     * <p>投影面板此前寄生在放置面板里，而那个面板要求"先挑一份蓝图进来"——玩家只是想看一眼已经放下的
     * 投影材料够不够，也得先随便选一份本地蓝图。拆开这两件事只差一个不依赖会话的入口；挂在潜行上是因为
     * 对空右键的非潜行语义早已确定是"世界内模式"（裁定④），不动它。</p>
     *
     * <p><b>世界内模式必须优先</b>，与 {@link #of} 同一条理由：那个模式里"右键 = 返回面板"是它最顺手的
     * 出口。潜行分掉这一下，玩家得先松开潜行才出得去——不会真的被困死（对着方块右键、切维度、退世界
     * 都会退出），但那一下的手感是实机可感知的。</p>
     *
     * @param worldModeActive 世界内放置模式是否已激活
     * @param sneaking        玩家是否潜行
     * @return 该次右键空气的动作
     */
    public static AirAction ofAir(boolean worldModeActive, boolean sneaking) {
        if (worldModeActive) {
            return AirAction.TOGGLE_WORLD_MODE;
        }
        return sneaking ? AirAction.OPEN_PROJECTIONS : AirAction.TOGGLE_WORLD_MODE;
    }
}
