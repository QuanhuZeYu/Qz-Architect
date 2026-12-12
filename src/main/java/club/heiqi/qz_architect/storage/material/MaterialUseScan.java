package club.heiqi.qz_architect.storage.material;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 按总需解释顺序查找首个用途。只保留当前单元的归属格，命中前不做世界变换。 */
public final class MaterialUseScan implements AutoCloseable {

    private final Path card;
    private final MaterialDemandCache.Stamp stamp;
    private final MaterialDemandComputation computation;
    private final Match match;

    static final class Match {
        private final MaterialDemand.Row item;
        private long x, y, z;
        private boolean located, found;

        Match(MaterialDemand.Row item) {
            this.item = Objects.requireNonNull(item);
        }

        void at(long x, long y, long z) {
            this.x = x;
            this.y = y;
            this.z = z;
            located = true;
        }

        boolean accept(MaterialDemand.Row row) {
            if (!located) throw new IllegalStateException("材料行缺少归属格");
            found = item.compareItem(row) == 0;
            return found;
        }

        void endUnit() {
            located = false;
        }
    }

    public MaterialUseScan(Path card, BlueprintIdentity identity, Path directory, MaterialDemandResolver.Snapshot resolver,
        MaterialDemand.Row item, BooleanSupplier active) throws IOException {
        match = new Match(item);
        this.card = card;
        stamp = MaterialDemandCache.Stamp.read(card);
        Files.createDirectories(directory);
        computation = MaterialDemandComputation.open(card, identity, directory, resolver, active, null, match);
    }

    /** 返回 true 表示命中或已读尽；取消和来源异常交由调用方收尾。 */
    public boolean advance(long deadline, int maximum) throws IOException {
        computation.advance(new MaterialDemandWork(deadline, maximum));
        if (!stamp.equals(MaterialDemandCache.Stamp.read(card))) throw new IOException("蓝图文件已变化，请重新定位");
        return computation.complete();
    }

    public SiteInspection.Cell result(SpatialTransform transform) {
        if (!computation.complete()) throw new IllegalStateException("材料用途尚未查完");
        if (!match.found) return null;
        long[] world = transform.cell(match.x, match.y, match.z);
        return new SiteInspection.Cell(world[0], world[1], world[2]);
    }

    @Override
    public void close() throws IOException {
        computation.close();
    }
}
