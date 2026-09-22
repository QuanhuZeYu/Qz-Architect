package club.heiqi.qz_architect.blueprint.adapter;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 完整内容的纯值变换；必须保留全部组件或明确报告损失/不支持。 */
@FunctionalInterface
public interface ContentTransform {
    ConversionResult<BlueprintContent> transform(BlueprintContent content, OrthogonalTransform transform) throws IOException;
}
