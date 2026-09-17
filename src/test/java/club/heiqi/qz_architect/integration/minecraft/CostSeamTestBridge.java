package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 测试源内的桥：把包内可见的「计价门控判据」暴露给 {@code ...minecraft.gate} 包的用例。
 *
 * <p><b>为什么需要它</b>：门控接线（{@code PlacementItemCostResolver.tileEntityNbtForCost}）是
 * 包内可见的，而门控注册表是进程级单例、冻结不可重开——只有 {@code ContainerGateAdaptersTest}
 * 能在冻结前注册贡献者，可它不在同一个包里。把判据改成 public 等于为测试放宽生产 API，
 * 因此在测试源里放一层桥：生产可见性不变，接线仍可被承重用例覆盖。</p>
 */
public final class CostSeamTestBridge {

    private CostSeamTestBridge() {}

    /** @see PlacementItemCostResolver#tileEntityNbtForCost(Block, int, TileEntityData) */
    public static NBTTagCompound tileEntityNbtForCost(Block block, int metadata, TileEntityData data)
        throws IOException {
        return PlacementItemCostResolver.tileEntityNbtForCost(block, metadata, data);
    }
}
