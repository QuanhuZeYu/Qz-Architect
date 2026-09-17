package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.integration.ServerPlacementConfig;

/**
 * TileEntity NBT 解码限额的<b>运行态读取点</b>。
 *
 * <p>存在的唯一理由：让「限额从运行内存实时读」这句话有单一落点，而不是散落在每个调用点。
 * 用户 2026-09-17 裁定：配置的正确形态是运行内存为权威，指令 / 游戏内操作直接改运行态并即时生效；
 * 因此任何长期存活对象都不得把限额复制进字段。</p>
 *
 * <p>返回的是<b>取模那一刻</b>的运行态值。调用方若需要在<b>一次调用内</b>保持一致（例如同一次
 * validate 里既判字节上限又扫深度），应调用一次本方法并把结果向下传；<b>跨调用</b>（同一格先 validate
 * 后 apply）则各自读当下值——改内存即生效是明确口径，"同一作业内前后限额一致"不是承诺
 * （设计稿 §4.3：在途作业的每次读取都取当下运行态值）。</p>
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
