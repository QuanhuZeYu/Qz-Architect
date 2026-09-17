package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.integration.ServerPlacementConfig;

/**
 * TileEntity NBT 解码限额的<b>运行态读取点</b>。
 *
 * <p>存在的唯一理由：让「限额从运行内存实时读」这句话有单一落点，而不是散落在每个调用点。
 * 用户 2026-09-17 裁定：配置的正确形态是运行内存为权威，指令 / 游戏内操作直接改运行态并即时生效；
 * 因此任何长期存活对象都不得把限额复制进字段。</p>
 *
 * <p>返回的是<b>取模那一刻</b>的运行态值：调用方若需要在一次校验内保持一致（例如同一格先 validate
 * 再 apply），应调用一次本方法并把结果向下传，而不是各调一次——各调一次会在两次调用之间恰好改过配置时
 * 出现同格前后阈值不同。</p>
 */
public final class DecodeLimits {

    private DecodeLimits() {}

    /**
     * 当前生效的两个 TE NBT 限额。
     *
     * @return 长度为 2 的数组：{@code [maxNbtDepth, maxDecompressedBytes]}，均为正数
     */
    public static int[] current() {
        return new int[] {
            ServerPlacementConfig.getMaxNbtDepth(),
            ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes()
        };
    }
}
