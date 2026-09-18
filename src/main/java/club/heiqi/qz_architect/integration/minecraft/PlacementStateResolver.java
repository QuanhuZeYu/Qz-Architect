package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;

/**
 * 放置流水线的<b>状态解析端口</b>：把蓝图里的一个格状态解析成「平台可写的方块 + 元数据」。
 *
 * <p><b>为什么要有这个端口</b>：放置作业此前直接依赖 {@link LegacyBlockStateAdapter} 这个具体类，于是
 * 「作业能不能跑」与「平台能不能解析方块」绑死在一起——纯 JVM 里 {@code Block.blockRegistry} 为空（见
 * {@link LegacyBlockStateAdapter} 的类注释），作业连第一个阶段都进不去，整条放置流水线因此在仓内没有任何
 * 端到端证据。抽成端口后平台实现仍是同一个 {@code LegacyBlockStateAdapter}（生产行为零变化），而用例可以
 * 注入一个不依赖注册表的解析器，把「受理 → 预检 → 快照 → 写入 → 终局化 → 校验 → 通知 → 终态」整条链驱动起来。</p>
 *
 * <p><b>边界</b>：端口只有解析这一个职责；写世界、读回滚账本、发回执都不在这里——它们各自的依赖是世界
 * 与网络，不构成「必须先注册方块才能跑」的耦合。</p>
 */
public interface PlacementStateResolver {

    /**
     * @param state 蓝图状态
     * @return 解析结果（平台方块 + 元数据）
     * @throws IOException 状态损坏，或没有插件接管且原版语义不成立
     */
    ResolvedState resolve(BlueprintState state) throws IOException;
}