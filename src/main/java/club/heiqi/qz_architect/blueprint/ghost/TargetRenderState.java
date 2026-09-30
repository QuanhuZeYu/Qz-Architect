package club.heiqi.qz_architect.blueprint.ghost;

/** 服务端观察事实在客户端的唯一逐格显示分类。 */
public enum TargetRenderState {
    /** 方块和组件均已由同代服务端观察确认，目标不再绘制。 */
    SATISFIED,
    /** 目标缺失或状态不匹配，绘制目标模型。 */
    MISSING,
    /** 方块匹配，但内容/组件事实尚未完成，只绘制轻量标记。 */
    CONTENT_PENDING,
    /** 没有可接受的同代观察事实，显示待确认标记。 */
    UNOBSERVED,
    /** 目标内容无法表达，显示位置或范围标记。 */
    UNSUPPORTED,
    /** 明确不参与目标，完全不绘制。 */
    IGNORED;

    public boolean isHidden() {
        return this == SATISFIED || this == IGNORED;
    }
}
