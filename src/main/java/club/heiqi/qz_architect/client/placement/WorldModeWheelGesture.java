package club.heiqi.qz_architect.client.placement;

/**
 * 世界内模式的滚轮手势累积器：把 Forge 逐事件推送的原始增量收敛成"本 tick 的一步"。
 *
 * <p><b>为什么需要累积</b>：{@code MouseEvent} 是按事件推送的（一次滚动可能在同一 tick 内到多条），
 * 而模式决策每 tick 只采一次输入快照。累积器把"多条事件"收敛成一个符号，并保证<b>取走即清零</b>
 * ——清零漏掉的后果不是"多走一格"，而是残值在下一 tick 变成幽灵步进（第 52 路审查 F-3 指出的窄窗口：
 * 退出世界内模式与清会话两条路径此前只清了一条）。</p>
 *
 * <p><b>为什么不叠加格数</b>：20Hz 下逐格手感已经连续，叠加反而会在卡顿时跳格；符号化之后
 * "本 tick 有没有滚、往哪边滚"与 {@code WorldModeController} 的单步契约一致。</p>
 *
 * <p>纯状态机、无 MC 依赖：累积、取走、清零三条都能离线穷举（见 {@code WorldModeWheelGestureTest}）。</p>
 */
public final class WorldModeWheelGesture {

    /** 本 tick 已累积但尚未取走的原始增量（未归一）。 */
    private int pending;

    /** 累积一条事件的原始增量。 */
    public void add(int rawWheelDelta) {
        pending += rawWheelDelta;
    }

    /**
     * 取走本 tick 的步进并清零。
     *
     * @return 归一后的步进：-1 / 0 / +1；无累积时为 0
     */
    public int takeStep() {
        int taken = pending;
        pending = 0;
        return WorldModeInputMap.wheelDelta(taken);
    }

    /** 丢弃未消费的累积（退出世界内模式、清会话时调用）。 */
    public void reset() {
        pending = 0;
    }
}
