package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.model.ComponentData;

/** 零起点局部坐标组件读取；活来源不承诺快照或跨线程权限，失败不得伪装成缺失。 */
@FunctionalInterface
public interface LocalComponentSource {
    /** 返回完整组件集合，缺失用空数组表示；调用方接纳时进行防御复制与规范化。 */
    ComponentData[] readComponents(long x, long y, long z) throws IOException;
}
