package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import net.minecraft.block.Block;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 内容族只解释状态；绑定方块由目录传入，不能重新查询全局注册表。 */
public interface VanillaStateRule {
    club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> capture(ContentId id, int metadata);
    ConversionResult<ResolvedBlockState> resolve(BlueprintState state, Block registeredBlock) throws IOException;
    ConversionResult<BlueprintState> transform(BlueprintState state, OrthogonalTransform transform) throws IOException;
    int metadata(BlueprintState state) throws IOException;
    /** 该身份在当前严格命名域内可捕获的 metadata；与命名域同源，不是另一份声明位图。 */
    int[] legalMetadata(ContentId id);
    ContentRelations relations();
}
