package club.heiqi.qz_architect.blueprint.adapter;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;

/** 已绑定解释规则的结构关系；不读取世界，偏移始终在当前内容坐标系。 */
public interface ContentRelations {
    RelativeOffset partner(BlueprintContent content) throws IOException;
    boolean compatible(BlueprintContent first, BlueprintContent second) throws IOException;
    RelativeOffset groupPartner(BlueprintContent content) throws IOException;
    boolean canonicalAnchor(BlueprintContent content) throws IOException;
}
