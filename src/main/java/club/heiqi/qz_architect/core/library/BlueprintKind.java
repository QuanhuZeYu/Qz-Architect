package club.heiqi.qz_architect.core.library;

/** 图库分类只读卡头。可编辑源图和仅供放置的几何成品分别标明路径用途。 */
public enum BlueprintKind {
    REGULAR,
    GEOMETRY;

    /** 早期可编辑卡没有区分路径和普通几何。 */
    public static final String MODEL_SOURCE = "qz:geometry";
    public static final String LEGACY_MODEL = "qz:model";
    private static final String SHAPE_SOURCE = "qz:geometry/shape";
    private static final String PATH_SOURCE = "qz:geometry/path";
    public static final String PATH_PROJECTION = "qz:model/path";

    public static String modelSource(boolean pathBased) {
        return pathBased ? PATH_SOURCE : SHAPE_SOURCE;
    }

    public static BlueprintKind fromWorld(String world) {
        return editable(world) || LEGACY_MODEL.equals(world) || PATH_PROJECTION.equals(world) ? GEOMETRY : REGULAR;
    }

    public static boolean editable(String world) {
        return MODEL_SOURCE.equals(world) || SHAPE_SOURCE.equals(world) || PATH_SOURCE.equals(world);
    }

    /** null 表示旧卡未记录用途，预览时需从源图补齐。 */
    static Boolean pathBased(String world) {
        if (MODEL_SOURCE.equals(world)) return null;
        return PATH_SOURCE.equals(world) || PATH_PROJECTION.equals(world);
    }
}
