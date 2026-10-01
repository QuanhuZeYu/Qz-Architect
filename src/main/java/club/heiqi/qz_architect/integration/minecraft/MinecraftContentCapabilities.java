package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentTransform;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 宿主能力令牌；World/Block/Item 只存在于 integration。解析结果不授予写世界权限。 */
public final class MinecraftContentCapabilities {
    public static final SchemaRef OBSERVATION = new SchemaRef(ContentId.parse("minecraft:1.7.10/world_content"), 0);
    public static final Capability<Capture> CAPTURE = capability("capture", Capture.class);
    public static final Capability<Resolve> RESOLVE = capability("resolve", Resolve.class);
    public static final Capability<ContentTransform> TRANSFORM = capability("transform", ContentTransform.class);
    public static final Capability<ContentRelations> RELATIONS = capability("relations", ContentRelations.class);
    public static final Capability<Cost> COST = capability("cost", Cost.class);
    public static final Capability<Classify> CLASSIFY = capability("classify", Classify.class);
    public static final Capability<FluidSource> FLUID_SOURCE = capability("fluid_source", FluidSource.class);
    /** 容器消费协议属于物品身份能力；编排层不识别桶名或容量。 */
    public static final Capability<MinecraftFluidContainerAdapter> FLUID_CONTAINER =
        capability("fluid_container", MinecraftFluidContainerAdapter.class);

    @FunctionalInterface public interface Capture {
        ConversionResult<BlueprintContent> capture(MinecraftContentObservation observation) throws IOException;
    }
    @FunctionalInterface public interface Resolve {
        ConversionResult<ResolvedBlockState> resolve(BlueprintContent content) throws IOException;
    }
    @FunctionalInterface public interface Cost {
        ConversionResult<MaterialPrice> cost(BlueprintContent content, ResolvedBlockState state) throws IOException;
    }
    @FunctionalInterface public interface Classify {
        boolean isContainer(BlueprintContent content, ResolvedBlockState state) throws IOException;
    }
    /** 宿主声明液体能否被证明为源；未声明或无法判定的液体在捕获侧只能被显式忽略。 */
    @FunctionalInterface public interface FluidSource {
        FluidSourceObservation observe(MinecraftContentObservation observation) throws IOException;
    }
    private static <T> Capability<T> capability(String name, Class<T> type) {
        return new Capability<T>(ContentId.parse("qz_architect:" + name), type);
    }
    private MinecraftContentCapabilities() {}
}
