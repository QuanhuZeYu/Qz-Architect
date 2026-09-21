package club.heiqi.qz_architect.integration.minecraft.state;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import net.minecraft.block.Block;

/**
 * 方块状态适配的<b>扩展点契约</b>（服务端与客户端共用的 common 侧，不含 client-only 类型）。
 *
 * <p><b>这一层决定什么</b>：把蓝图里的"内容 ID + 属性"翻译成"世界里的方块 + metadata"，或明确拒绝。
 * 它是放置能否成立的判据（见 {@code ServerBlueprintPlacementManager} 的 {@code desired(slot)}），
 * 也是捕获能否读懂世界的入口。</p>
 *
 * <p><b>为什么是插件</b>：用户 2026-09-17 裁定「模组方块使用类似插件注入的通道，可以无上限添加适配；
 * 可能框架需要重构成插件形式，原版的也做成插件；尽可能多的动态化」。因此原版适配只是
 * {@link BlockStateAdapters} 里的<b>兜底贡献者</b>，与第三方插件走同一条注册与查询路径——
 * 它不再享有"写死在核心类里"的隐藏特权。</p>
 *
 * <p><b>实现要求</b>：无状态、可重入、对同一输入结论稳定。不确定时必须返回
 * {@link Result#unsupported()}，让上层按"未适配"如实计数与回报——猜一个近似方块放下去是数据损坏，
 * 不是显示问题。</p>
 */
public interface BlockStateAdapter extends club.heiqi.qz_architect.blueprint.adapter.BudgetSemanticContributor {

    /**
     * 把状态翻译为"可放置"或"不支持"。
     *
     * @param state 待翻译的蓝图状态（调用方已过滤空态）
     * @return 支持时给出方块与 metadata；不支持时明确为空
     * @throws IOException 状态本身损坏（属性缺失、取值非法、注册表里查不到等）
     */
    Result resolve(BlueprintState state) throws IOException;

    /**
     * 适配器的稳定标识：用于诊断输出与重复注册报错。
     *
     * @return 建议 {@code modid:name} 形态的名字
     */
    String id();

    /** 一次 {@link #resolve} 的结果。 */
    final class Result {

        private static final Result UNSUPPORTED = new Result(null, 0);

        private final Block block;
        private final int metadata;

        private Result(Block block, int metadata) {
            this.block = block;
            this.metadata = metadata;
        }

        /**
         * @param block    解析出的方块（不得为 null）
         * @param metadata 0..15 的 metadata
         * @return 支持的结果
         */
        public static Result supported(Block block, int metadata) {
            if (block == null) {
                throw new IllegalArgumentException("Supported adapter result needs a block");
            }
            if (metadata < 0 || metadata > 15) {
                throw new IllegalArgumentException("Adapter metadata must be within 0..15: " + metadata);
            }
            return new Result(block, metadata);
        }

        /** @return 明确不支持的结果（未适配内容如实回报，不猜近似方块） */
        public static Result unsupported() {
            return UNSUPPORTED;
        }

        /** @return 是否支持 */
        public boolean isSupported() {
            return block != null;
        }

        /**
         * @return 解析出的方块
         * @throws IllegalStateException 不支持时调用
         */
        public Block getBlock() {
            if (block == null) {
                throw new IllegalStateException("Unsupported adapter result has no block");
            }
            return block;
        }

        /**
         * @return 解析出的 metadata
         * @throws IllegalStateException 不支持时调用
         */
        public int getMetadata() {
            if (block == null) {
                throw new IllegalStateException("Unsupported adapter result has no metadata");
            }
            return metadata;
        }
    }
}
