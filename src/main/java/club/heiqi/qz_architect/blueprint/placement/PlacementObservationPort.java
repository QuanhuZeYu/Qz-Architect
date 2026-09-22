package club.heiqi.qz_architect.blueprint.placement;

/** 放置前的只读世界事实；坐标绑定宿主世界，调用方先保证资源可用，异常不得当作空格。 */
public interface PlacementObservationPort {
    boolean isAir(int x, int y, int z);
    boolean isEmpty(int x, int y, int z);
}
