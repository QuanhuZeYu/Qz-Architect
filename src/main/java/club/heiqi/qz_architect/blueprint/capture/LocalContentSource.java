package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** 框架按授权的局部坐标读取完整内容；不拥有整片区域，也不能跳过框架cell组装。 */
@FunctionalInterface
public interface LocalContentSource {
    BlueprintContent readContent(long x, long y, long z) throws IOException;
}
