package club.heiqi.qz_architect.core.model;

import java.io.IOException;

/** 不在实例里复制方块。落盘时才根据源格位解析内容与关系。 */
public final class Voxel {
    @FunctionalInterface
    public interface Lookup {
        boolean present(ModelCard card, int x, int y, int z) throws IOException;

        default boolean matches(Voxel source, int slot) throws IOException {
            if (source.card != null) throw new IOException("来源无法查询材料");
            return source.material == slot;
        }

        default int replacement(Voxel source, ModelField[] from, int x, int y, int z, long index) throws IOException {
            for (int i = 0; i < from.length; i++) {
                if (matches(source, Geometry.integer(from[i].value(x, y, z, index)))) return i;
            }
            return -1;
        }
    }

    private static final Voxel[] PALETTE = new Voxel[256];

    static {
        for (int i = 0; i < PALETTE.length; i++) {
            PALETTE[i] = new Voxel(i, null, 0, 0, 0, 0, false);
        }
    }

    public final int material;
    public final ModelCard card;
    public final int x, y, z, turns;
    public final boolean mirror;

    private Voxel(int material, ModelCard card, int x, int y, int z, int turns, boolean mirror) {
        this.material = material;
        this.card = card;
        this.x = x;
        this.y = y;
        this.z = z;
        this.turns = turns;
        this.mirror = mirror;
    }

    public static Voxel material(int index) {
        if (index < 0 || index >= PALETTE.length) throw new IllegalArgumentException("材料编号越界：" + index);
        return PALETTE[index];
    }

    public static Voxel source(ModelCard card, int x, int y, int z) {
        return new Voxel(-1, card, x, y, z, 0, false);
    }

    public Voxel transformed(int rotation, boolean reflected) {
        if (rotation % 4 == 0 && !reflected) return this;
        // 外层镜像会反转内层旋转的方向。
        int result = Math.floorMod(rotation + (reflected ? -turns : turns), 4);
        return new Voxel(material, card, x, y, z, result, mirror ^ reflected);
    }
}
