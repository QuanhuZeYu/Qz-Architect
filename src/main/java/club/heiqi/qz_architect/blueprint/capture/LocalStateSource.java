package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;

/**
 * 零起点蓝图局部坐标的同步读取契约，不依赖宿主平台。
 *
 * <p>坐标域、世界绑定与访问生命周期由来源装配方负责；调用之间不承诺世界快照，
 * 也不授予跨线程读取活世界的权限。读取失败必须抛出，不得转为空内容或无附加数据。</p>
 */
@FunctionalInterface
public interface LocalStateSource {

    /**
     * 返回非空状态；空内容用 BlueprintState.empty() 表达。
     *
     * @throws IOException 来源读取失败
     */
    BlueprintState readState(long x, long y, long z) throws IOException;
}
