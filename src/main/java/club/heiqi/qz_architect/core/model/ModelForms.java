package club.heiqi.qz_architect.core.model;

/** 将水平截面惰性拉伸到图内；图案以截面左上角为原点，材质字段读取图内坐标。 */
public final class ModelForms {
    private ModelForms() {
    }

    public static Geometry shape(ModelShape shape, int minX, int minY, int minZ, ModelField main, ModelField trim) {
        Bounds bounds = new Bounds(minX, minY, minZ, Math.addExact(minX, shape.sizeX - 1),
            Math.addExact(minY, shape.sizeY - 1), Math.addExact(minZ, shape.sizeZ - 1));
        return new Geometry(bounds, (x, y, z, lookup) -> {
            int localX = x - minX;
            int localZ = z - minZ;
            if (!shape.contains(localX, localZ)) return null;
            ModelField field = y == bounds.maxY && shape.accent(localX, localZ) ? trim : main;
            return Geometry.material(field, x, y, z, bounds.index(x, y, z));
        });
    }
}
