package club.heiqi.qz_architect.blueprint.placement;

/** 目标可表达性与分类事实；容器是否允许恢复仍由作业裁决。 */
public final class PreparationResult {
    private final boolean supported;
    private final boolean liquid;
    private final boolean container;

    private PreparationResult(boolean supported, boolean liquid, boolean container) {
        this.supported = supported;
        this.liquid = liquid;
        this.container = container;
    }

    public static PreparationResult unsupported() { return new PreparationResult(false, false, false); }
    public static PreparationResult supported(boolean liquid, boolean container) {
        return new PreparationResult(true, liquid, container);
    }
    public boolean isSupported() { return supported; }
    public boolean isLiquid() { return liquid; }
    public boolean isContainer() { return container; }
}
