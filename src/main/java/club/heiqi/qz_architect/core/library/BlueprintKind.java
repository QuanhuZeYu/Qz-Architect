package club.heiqi.qz_architect.core.library;

/** 只认卡头的来源标记；旧建模卡可放置，但没有可继续编辑的源图。 */
public enum BlueprintKind {
    REGULAR,
    GEOMETRY;

    public static final String MODEL_SOURCE = "qz:geometry";
    public static final String LEGACY_MODEL = "qz:model";

    public static BlueprintKind fromWorld(String world) {
        return editable(world) || LEGACY_MODEL.equals(world) ? GEOMETRY : REGULAR;
    }

    public static boolean editable(String world) {
        return MODEL_SOURCE.equals(world);
    }
}
