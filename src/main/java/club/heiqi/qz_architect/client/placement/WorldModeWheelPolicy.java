package club.heiqi.qz_architect.client.placement;

/**
 * 世界内模式的滚轮<b>手势归属</b>判定（纯函数，可离线验证）。
 *
 * <p><b>为什么需要归属判定</b>：1.7.10 里滚轮有两条互不相干的通道——原版在
 * {@code Minecraft.runTick} 的 {@code Mouse.next()} 循环里读 {@code Mouse.getEventDWheel()}，
 * 非零就调 {@code inventory.changeCurrentItem(i)}（"滚轮切快捷栏"）；Forge 在同一循环的<b>开头</b>
 * 发布 {@link net.minecraftforge.client.event.MouseEvent}（{@code ForgeHooksClient.postMouseEvent()}），
 * 事件被取消时原版那段处理整段跳过。世界内模式下滚轮是"蓝图层进深"手势，必须走事件通道并取消，
 * 否则同一个滚轮会同时改蓝图和切快捷栏。</p>
 *
 * <p><b>为什么要判"环境齐全"</b>：模式激活与会话存活是两件事——会话可能因退出世界/切维度被清空，
 * 而模式的退出要走 {@code displayGuiScreen}，两者之间存在短暂的中间态。判定放在这里而不是散在
 * 事件处理里，是为了让"什么情况下允许吞掉玩家的滚轮"可穷举：只要有一条不满足就不碰事件，
 * 玩家的原版行为不受影响。</p>
 *
 * <p><b>为什么还要判"会话可编辑"（第 52 路审查 F-1 阻塞）</b>：提交中的会话对任何层写入都抛
 * {@code IllegalStateException}（{@code ClientPlacementSession.requireEditable}），而事件处理是在
 * FML 事件总线上跑的——异常会被 {@code EventBus.post} 原样重抛，最终落到 {@code Minecraft.run()} 的
 * {@code catch (Throwable)} 变成崩溃报告。判据在这里拦一道、调用点再兜一道，两道都不可省：
 * 判据管"不接管"，兜底管"接管后仍失败"。</p>
 *
 * <p><b>先例</b>：Qz-Miner 的 {@code WheelChordPolicy} 是同一模式的既有实现（按键 + 滚轮手势独占），
 * 本类与它同构，只是把"按着某键"换成"处于世界内模式"。</p>
 */
public final class WorldModeWheelPolicy {

    private WorldModeWheelPolicy() {
    }

    /**
     * 判定本次滚轮事件是否由世界内模式独占消费。
     *
     * @param wheelDelta     本次事件的原始滚轮增量（{@code MouseEvent.dwheel}）
     * @param worldModeActive 世界内模式是否激活
     * @param noScreen        当前是否没有打开的界面（Forge 只在该条件下发布鼠标事件）
     * @param worldAvailable  客户端世界是否可用
     * @param playerAvailable 客户端玩家是否可用
     * @param sessionAvailable 放置会话是否存在
     * @param sessionEditable 会话是否可编辑（提交中的会话不接受任何层写入）
     * @return 七项全部满足时为 true（调用方据此取消事件并累积增量）
     */
    public static boolean shouldConsume(
        int wheelDelta,
        boolean worldModeActive,
        boolean noScreen,
        boolean worldAvailable,
        boolean playerAvailable,
        boolean sessionAvailable,
        boolean sessionEditable) {
        return wheelDelta != 0
            && worldModeActive
            && noScreen
            && worldAvailable
            && playerAvailable
            && sessionAvailable
            && sessionEditable;
    }
}
