package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.block.Block;

/** 公共宿主解析结果，不携带特定内容族的派生状态。 */
public final class ResolvedBlockState {
    private final Block block;
    private final int metadata;

    // 沿用宿主端口语义；未初始化的纯 JVM 注册表中 Blocks.air 也可能为空。
    public ResolvedBlockState(Block block, int metadata) {
        this.block = block;
        this.metadata = metadata;
    }
    public Block getBlock() { return block; }
    public int getMetadata() { return metadata; }
}
