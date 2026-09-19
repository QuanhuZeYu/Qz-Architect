package club.heiqi.qz_architect.client.placement;

import java.io.InputStream;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;

/**
 * 客户端<b>本地读取</b>蓝图时使用的解码策略——档案列举与打开的唯一决策点，两者口径<b>刻意不同</b>：
 * 列举用 {@link #listingRead()}（只校验框架，不判放置预算），打开用 {@link #localRead(boolean)}
 * （单人取运行态放置策略，多人放宽，判断留给服务端）。
 *
 * <p><b>为什么列举不能套放置预算</b>：列举回答的是「档案里有什么」，不是「现在放不放得下」。用放置
 * 策略去读头部，尺寸超过 {@code maxDimension} 的蓝图连头部都读不出来，{@link BlueprintFileLoader}
 * 只能把条目的 header 置空、界面回退成「尺寸未知」——而这份蓝图其实<b>已经下载在本地</b>，玩家却因此
 * 失去「它还在、只是放不下」这个唯一线索。超限该在<b>打开</b>时如实报出来（见
 * {@code ClientBlueprintPlacementController#selectBlueprint} 对超限的单独分支），而不是在列举阶段
 * 把文件变成不可见的。</p>
 *
 * <p><b>为什么打开要与捕获同源</b>：{@code PlacementBlueprints.decodePolicy()} 是与配置无关的静态严格
 * 默认，而捕获侧（单人）用的是运行态策略（{@code ServerPlacementConfig.decodePolicy()}）。两边不同源
 * 会造出「能捕获、能落盘，却在档案里打不开」的蓝图——运维按文档调大 {@code maxDimension} /
 * {@code maxCellCount} 之后，捕获与服务端受理都通过，点开却只报一句与真实原因不符的
 * 「无效、超限或包含不支持的状态」。</p>
 *
 * <p><b>两侧口径</b>：单人集成服务器里服务端就在本机，本地打开与捕获同用运行态策略，也与服务端受理
 * （每次受理按运行态新建 policy）一致；多人服务器读不到对端配置，按「客户端本地不设卡」处理
 * （{@link BlueprintDecodePolicy#permissive()}），把判断留给服务端。</p>
 *
 * <p><b>动态化</b>：每次读取重新取值，不缓存 static 快照，因此改配置后下一次打开档案即生效。</p>
 */
public final class ClientDecodePolicies {

    private ClientDecodePolicies() {}

    /**
     * 档案<b>列举</b>读头部用的策略：只校验框架，<b>不受放置预算约束</b>。
     *
     * <p>头部里的 {@code sizeX/Y/Z} 会按策略的 {@code maxDimension} 校验（见
     * {@code QzbpBinaryCodec} 内 {@code DecodeContext#requireDimension}），所以列举阶段一旦套上放置
     * 策略，超尺寸蓝图就会连尺寸都读不出来。能否<b>放下</b>由打开与放置阶段回答。</p>
     *
     * @return 宽松策略：九项限额全部放开，框架与编码合法性照旧校验
     */
    public static BlueprintDecodePolicy listingRead() {
        return BlueprintDecodePolicy.permissive();
    }

    /**
     * <b>打开</b>（整份解码）蓝图用的策略。
     *
     * @param singleplayer 是否处于单人集成服务器
     * @return 单人时取运行态策略；多人时取宽松策略（判断权交给服务端）
     */
    public static BlueprintDecodePolicy localRead(boolean singleplayer) {
        return singleplayer
            ? club.heiqi.qz_architect.integration.ServerPlacementConfig.decodePolicy()
            : BlueprintDecodePolicy.permissive();
    }

    /**
     * 从流读取 QZBP 头部，使用<b>调用方给定</b>的策略。
     *
     * <p><b>注意</b>：头部读取<b>会</b>按策略校验 {@code sizeX/Y/Z} 与累积字符串字节，所以
     * 「只校验框架、不判限额语义」对本方法不成立——档案列举必须传 {@link #listingRead()}，
     * 否则超尺寸蓝图读不出头部。</p>
     *
     * @param input  输入流
     * @param policy 解码策略
     * @return 头部
     * @throws java.io.IOException 头部损坏，或按策略判定超限
     */
    public static club.heiqi.qz_architect.blueprint.model.BlueprintHeader readHeader(
        InputStream input,
        BlueprintDecodePolicy policy) throws java.io.IOException {
        return QzbpCodec.readHeader(input, policy);
    }
}
