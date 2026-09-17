package club.heiqi.qz_architect.blueprint.adapter;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;

/**
 * 方块状态适配的<b>扩展点契约</b>：把 QZBP 里的"内容 ID + 属性"翻译成可放置语义，或给出明确拒绝。
 *
 * <p><b>为什么是插件接口而不是一个 switch</b>：用户 2026-09-17 裁定「模组方块使用类似插件注入的
 * 通道，可以无上限添加适配；原版的也做成插件；尽可能多的动态化」。状态适配决定"这个方块能不能放、
 * 放下去是什么"，是最需要第三方扩展的一层，因此它必须是可注册的、而不是写死在核心类里的分支。</p>
 *
 * <p><b>纯契约</b>：本接口只接收蓝图侧数据（{@link BlueprintState} 与平台无关的 {@code TileEntity}
 * 字节），<b>不得</b>出现 {@code net.minecraft} 类型——这样核心模块不依赖平台，插件实现才允许依赖。</p>
 *
 * <p><b>查询语义</b>：实现必须是<b>无状态可重入</b>的（注册表可能随时查询、不保证线程亲和），
 * 且对同一个 state 必须给出稳定答案（同一进程内两次调用结论一致）；不确定时应返回"不支持"，
 * 让上层按"未适配"如实回报，而不是猜一个近似方块——放错方块是数据损坏，不是显示问题。</p>
 *
 * <p><b>与注册表的分工</b>：能预先枚举自己负责的内容 ID 的插件走
 * {@link AdapterRegistry#register}（按 ID 索引，O(1) 命中）；无法枚举的（例如"注册表里任意原版方块"）
 * 走 {@link AdapterRegistry#registerFallback}。契约本身因此不提供 {@code accepts}——
 * "我管哪些 ID"是注册时的声明，不是每次查询都要问一遍的问题。</p>
 */
public interface BlueprintStateAdapter {

    /**
     * 把状态翻译成"可放置"或明确的不支持。
     *
     * @param state 待翻译的蓝图状态（非空状态，调用方已过滤空态）
     * @return 支持时给出可放置语义；不支持时返回 {@link Result#unsupported()}
     * @throws IOException 状态本身损坏（属性缺失、取值非法等）
     */
    Result resolve(BlueprintState state) throws IOException;

    /** 适配器的稳定标识，用于诊断输出与重复注册报错（建议 {@code modid:name} 形态）。 */
    String id();

    /** 一次 {@link #resolve} 的结果：支持时携带语义状态，不支持时明确为空。 */
    final class Result {

        private static final Result UNSUPPORTED = new Result(null);

        private final BlueprintState state;

        private Result(BlueprintState state) {
            this.state = state;
        }

        /**
         * @param state 可放置语义状态；不得为 null
         * @return 支持的结果
         */
        public static Result supported(BlueprintState state) {
            if (state == null) {
                throw new IllegalArgumentException("Supported adapter result needs a state");
            }
            return new Result(state);
        }

        /** @return 明确不支持的结果（未知内容 → 如实回报，不猜） */
        public static Result unsupported() {
            return UNSUPPORTED;
        }

        /** @return 是否支持 */
        public boolean isSupported() {
            return state != null;
        }

        /**
         * @return 支持时的语义状态
         * @throws IllegalStateException 不支持时调用
         */
        public BlueprintState getState() {
            if (state == null) {
                throw new IllegalStateException("Unsupported adapter result has no state");
            }
            return state;
        }
    }
}
