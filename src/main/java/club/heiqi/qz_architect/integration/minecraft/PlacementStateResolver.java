package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;

import net.minecraft.world.World;

import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/**
 * 放置流水线的平台端口：解析蓝图状态，并提供可重载的方块写入、metadata 恢复和独立校验能力。
 *
 * <p>BUILD 先做事前匹配、权限与材料判定，再调用 {@link #place} 和 {@link #restoreMetadata}。
 * 成功表示写调用被接受，不保证回调后世界仍与目标一致；当前流水线不调用 {@link #verify}。
 * TileEntity 恢复由 {@link MinecraftTileEntityDataAdapter} 提供，同样不做写后回读。</p>
 *
 * <p>这是 Minecraft integration 端口；平台类型不进入 blueprint 核心。默认写实现保持静默写入，
 * 实现者可以覆盖写行为；材料结算、容器门控与作业终态仍由编排层负责。</p>
 *
 * <p>{@code resolve} 可返回 null 表示不支持；调用方保留既有拒绝处理。</p>
 */
public interface PlacementStateResolver {

    /**
     * @param state 蓝图状态
     * @return 解析结果（平台方块 + 元数据）
     * @throws IOException 状态损坏，或没有插件接管且原版语义不成立
     */
    ResolvedBlockState resolve(BlueprintContent content) throws IOException;

    /** 绑定实现的内容结构与预算验证；平台组件的可信验证由准备器统一执行。 */
    default void validate(BlueprintContent content) throws IOException {}

    /** 同一解释快照声明的容器事实；有效目标在工作片内冻结该判定。 */
    default boolean isContainer(BlueprintContent content, ResolvedBlockState state) throws IOException { return false; }

    /**
     * 在已由组来源确认的配对上复核模式有效目标。只有能解释内容关系的绑定覆写此方法；
     * 纯宿主动作端口仍信任调用方提供的完整组。不得在这里读取世界或计价。
     */
    default boolean isCompatibleAssembly(BlueprintContent first, BlueprintContent second) throws IOException { return true; }

    /** 写调用被世界接受即成功；不回读，也不承诺回调结束后仍保持目标状态。 */
    default EffectOutcome place(World world, int x, int y, int z, ResolvedBlockState target) {
        return world.setBlock(x, y, z, target.getBlock(), target.getMetadata(), 0) ? EffectOutcome.accepted()
            : EffectOutcome.rejected(EffectOutcome.SideEffect.MAY_HAVE_CHANGED);
    }

    /** 恢复 metadata；同值时不调用会返回 false 的原版 setter，写后不再核对。 */
    default EffectOutcome restoreMetadata(World world, int x, int y, int z, ResolvedBlockState target) {
        if (world.getBlockMetadata(x, y, z) == target.getMetadata()) {
            return EffectOutcome.noChange(EffectOutcome.SideEffect.NOT_ENTERED);
        }
        return world.setBlockMetadataWithNotify(x, y, z, target.getMetadata(), 0) ? EffectOutcome.accepted()
            : EffectOutcome.rejected(EffectOutcome.SideEffect.MAY_HAVE_CHANGED);
    }

    /** 显式校验 API；当前 BUILD 不调用，只保留供独立校验能力使用。 */
    default boolean verify(World world, int x, int y, int z, ResolvedBlockState target) {
        return world.getBlock(x, y, z) == target.getBlock()
            && world.getBlockMetadata(x, y, z) == target.getMetadata();
    }

    /**
     * <b>段内两趟（固体先、液体后）的液体判据</b>。
     *
     * <p>核心不写 MC 方块类名单，因此这个分类只能由平台侧回答。默认实现按"非液体"处理：不实现它的
     * 平台不会被段内两趟改变行为。</p>
     *
     * @param state 已解析的目标状态
     * @return 该目标格是否是液体
     */
    default boolean isLiquid(ResolvedBlockState state) {
        return false;
    }

    /**
     * 按同一解释快照观察液体状态的源性质；只看方块与 metadata，不读坐标。
     *
     * <p>默认返回 null：不声明源判定的平台无法证明任何液体目标是源，准备阶段会把液体目标排除，
     * 而不是把流动或下落状态当作源放置。</p>
     *
     * @param id 目标内容的宿主身份
     * @param state 已解析的目标状态
     * @return 源观察；非液体、或没有可用的源判定能力时为 null
     * @throws IOException 源判定能力本身失败
     */
    default FluidSourceObservation observeFluid(ContentId id, ResolvedBlockState state) throws IOException {
        return null;
    }
}
