package club.heiqi.qz_architect.client.placement;

import java.io.InputStream;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;

/**
 * 客户端<b>本地读取</b>蓝图时使用的解码策略（档案列举与打开的唯一决策点）。
 *
 * <p><b>为什么不能直接用 {@code PlacementBlueprints.decodePolicy()}</b>：那是与配置无关的静态严格默认，
 * 而捕获侧（单人）用的是运行态策略（{@code ServerPlacementConfig.decodePolicy()}）。两边不同源会造出
 * 「能捕获、能通过预检、能落盘，却永远打不开」的蓝图——运维按文档把 {@code maxDimension} /
 * {@code maxCellCount} 调大之后，这样一份细长巨构会被服务端采样成功，在档案里显示成「尺寸未知」，
 * 点开只报一句与真实原因不符的「无效、超限或包含不支持的状态」。本模块的存在就是为了消除这条裂缝。</p>
 *
 * <p><b>两侧口径</b>：单人集成服务器里服务端就在本机，本地读取与捕获同用运行态策略，也与服务端受理
 * （每次受理按运行态新建 policy）一致；多人服务器读不到对端配置，按"客户端本地不设卡"处理
 * （{@link BlueprintDecodePolicy#permissive()}），把判断留给服务端。</p>
 *
 * <p><b>动态化</b>：每次读取重新取值，不缓存 static 快照，因此改配置后下一次打开档案即生效。</p>
 */
public final class ClientDecodePolicies {

    private ClientDecodePolicies() {}

    /**
     * @param singleplayer 是否处于单人集成服务器
     * @return 单人时取运行态策略；多人时取宽松策略（判断权交给服务端）
     */
    public static BlueprintDecodePolicy localRead(boolean singleplayer) {
        return singleplayer
            ? club.heiqi.qz_architect.integration.ServerPlacementConfig.decodePolicy()
            : BlueprintDecodePolicy.permissive();
    }

    /**
     * 从流读取 QZBP 头部，使用<b>调用方给定</b>的策略语法契约（此处只校验框架，不判限额语义）。
     *
     * @param input  输入流
     * @param policy 解码策略
     * @return 头部
     * @throws java.io.IOException 头部损坏
     */
    public static club.heiqi.qz_architect.blueprint.model.BlueprintHeader readHeader(
        InputStream input,
        BlueprintDecodePolicy policy) throws java.io.IOException {
        return QzbpCodec.readHeader(input, policy);
    }
}
