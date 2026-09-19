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
}
