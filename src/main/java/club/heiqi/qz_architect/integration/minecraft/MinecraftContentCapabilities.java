package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import net.minecraft.world.World;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentTransform;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;

/** 宿主能力令牌；World/Block/Item 只存在于 integration。解析结果不授予写世界权限。 */
public final class MinecraftContentCapabilities {
    public static final SchemaRef OBSERVATION = new SchemaRef(ContentId.parse("minecraft:1.7.10/world_content"), 0);
    public static final Capability<Capture> CAPTURE = capability("capture", Capture.class);
    public static final Capability<Resolve> RESOLVE = capability("resolve", Resolve.class);
    public static final Capability<ContentTransform> TRANSFORM = capability("transform", ContentTransform.class);
    public static final Capability<ContentRelations> RELATIONS = capability("relations", ContentRelations.class);
    public static final Capability<Cost> COST = capability("cost", Cost.class);
    public static final Capability<Classify> CLASSIFY = capability("classify", Classify.class);

    @FunctionalInterface public interface Capture {
        ConversionResult<BlueprintContent> capture(World world, int x, int y, int z) throws IOException;
    }
    @FunctionalInterface public interface Resolve {
        ConversionResult<ResolvedState> resolve(BlueprintContent content) throws IOException;
    }
    @FunctionalInterface public interface Cost {
        ConversionResult<MaterialPrice> cost(BlueprintContent content, ResolvedState state) throws IOException;
    }
    @FunctionalInterface public interface Classify {
        boolean isContainer(BlueprintContent content, ResolvedState state) throws IOException;
    }
    private static <T> Capability<T> capability(String name, Class<T> type) {
        return new Capability<T>(ContentId.parse("qz_architect:" + name), type);
    }
    private MinecraftContentCapabilities() {}
}
