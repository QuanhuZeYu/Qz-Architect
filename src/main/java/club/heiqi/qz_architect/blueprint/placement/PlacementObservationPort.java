package club.heiqi.qz_architect.blueprint.placement;

/** 放置前的只读世界事实；坐标绑定宿主世界，调用方先保证资源可用，异常不得当作空格。 */
public interface PlacementObservationPort {
    boolean isAir(int x, int y, int z);
    boolean isEmpty(int x, int y, int z);

    /**
     * 单一匹配入口：该格此刻是否满足放置目标（液体按可证明的源语义，固体按状态与组件存在性）。
     *
     * @throws IllegalArgumentException 目标本身不可比较（如非源流体目标）
     */
    boolean matches(ObservedWorldCell cell, EffectivePlacementTarget target);
}
