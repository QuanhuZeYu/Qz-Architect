package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 组件跟随状态的整体变换；输入载荷必须已通过通用安全校验。 */
@FunctionalInterface
public interface VanillaComponentRule {
    ConversionResult<ComponentData[]> transform(BlueprintContent source, BlueprintState targetState,
        OrthogonalTransform transform) throws IOException;
}
