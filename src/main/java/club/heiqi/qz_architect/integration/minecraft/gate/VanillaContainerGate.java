package club.heiqi.qz_architect.integration.minecraft.gate;

import club.heiqi.qz_architect.integration.minecraft.VanillaContainerBlocks;
import net.minecraft.block.Block;

/**
 * 内置的原版容器门控贡献者：把既有 11 个原版容器清单接进扩展点。
 *
 * <p>它<b>不占用任何特权</b>——与第三方插件走同一条注册与查询路径。清单本体仍在
 * {@link VanillaContainerBlocks}（那里有"为什么是这些方块"的说明），本类只做接线，
 * 避免把清单复制成两份。</p>
 */
public final class VanillaContainerGate implements ContainerGateAdapter {

    /** 单例：清单无状态。 */
    public static final VanillaContainerGate INSTANCE = new VanillaContainerGate();

    private VanillaContainerGate() {}

    /**
     * 原版清单按<b>方块身份</b>判定，不看 metadata——11 个原版容器都是"整个方块即容器"，
     * 没有"同方块只有某个 meta 带物品栏"的情形（模组方块才常见，那正是 metadata 参数存在的理由）。
     */
    @Override
    public boolean isContainer(Block block, int metadata) {
        return VanillaContainerBlocks.isVanillaContainer(block);
    }

    /** 清单无可变配置；清单判据变更时必须推进此语义版本。 */
    @Override
    public String budgetSemanticSignature() {
        return "qz_architect:vanilla-containers:block-identity:all-metadata:v1";
    }

    @Override
    public String id() {
        return "qz_architect:vanilla_containers";
    }

    @Override
    public String toString() {
        return id();
    }
}
