package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Objects;
import net.minecraft.world.World;
import club.heiqi.qz_architect.blueprint.capture.LocalContentSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** 逐格创建宿主桥；整次捕获持有同一规则快照，框架仍拥有坐标范围和cell组装。 */
public final class MinecraftWorldCaptureSource implements LocalContentSource {
    public interface LocalToWorld {
        int x(long localX);
        int y(long localY);
        int z(long localZ);
    }
    private final World world;
    private final MinecraftContentRules rules;
    private final LocalToWorld coordinates;
    public MinecraftWorldCaptureSource(World world, MinecraftContentRules rules, LocalToWorld coordinates) {
        this.world = Objects.requireNonNull(world, "world");
        this.rules = Objects.requireNonNull(rules, "rules");
        this.coordinates = Objects.requireNonNull(coordinates, "coordinates");
    }
    @Override public BlueprintContent readContent(long x, long y, long z) throws IOException {
        return rules.capture(world, coordinates.x(x), coordinates.y(y), coordinates.z(z));
    }
}
