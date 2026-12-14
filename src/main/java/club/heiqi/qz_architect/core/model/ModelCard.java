package club.heiqi.qz_architect.core.model;

import java.util.Objects;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintSummary;

/** 图里只留固定内容身份与包围盒；显示名称不是内容查找依据。 */
public final class ModelCard {
    public final BlueprintIdentity identity;
    public final String name;
    public final int sizeX, sizeY, sizeZ;

    public ModelCard(BlueprintSummary summary) {
        this(summary.identity, summary.name, Math.toIntExact(summary.sizeX), Math.toIntExact(summary.sizeY),
            Math.toIntExact(summary.sizeZ));
    }

    public ModelCard(BlueprintIdentity identity, String name, int sizeX, int sizeY, int sizeZ) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) throw new IllegalArgumentException("蓝图尺寸无效");
        this.identity = Objects.requireNonNull(identity);
        this.name = Objects.requireNonNull(name);
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
    }
}
