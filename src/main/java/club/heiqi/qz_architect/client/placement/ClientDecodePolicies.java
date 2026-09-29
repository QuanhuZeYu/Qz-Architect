package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * 客户端<b>本地读取</b>蓝图时使用的解码策略——档案列举与打开的唯一决策点，两者口径<b>刻意不同</b>：
 * 列举用 {@link #listingRead(long)}（不受放置预算约束，但字符串声明以文件自身长度为界），
 * 打开用 {@link #localRead(boolean)}（单人取运行态放置策略，多人放宽，判断留给服务端）。
 *
 * <p><b>为什么列举不能套放置预算</b>：列举回答的是「档案里有什么」，不是「现在放不放得下」。用放置
 * 策略去读头部，尺寸超过 {@code maxDimension} 的蓝图连头部都读不出来，{@link BlueprintFileLoader}
 * 只能把条目的 header 置空、界面回退成「尺寸未知」——而这份蓝图其实<b>已经下载在本地</b>，玩家却因此
 * 失去「它还在、只是放不下」这个唯一线索。超限该在<b>打开</b>时如实报出来（见
 * {@link PlacementOpenFailure} 与 {@code ClientBlueprintPlacementController#selectBlueprint}），
 * 而不是在列举阶段把文件变成不可见的。</p>
 *
 * <p><b>为什么列举也不能直接放开全部限额</b>：头部里的字符串声明的长度<b>完全由文件内容决定</b>，
 * 解码侧会先按声明长度分配数组再读（见 {@code QzbpBinaryCodec#readString} 的
 * {@code new byte[(int) byteLength]}）。失去上界就等于给一份损坏或伪造的 qzbp 留下一处可在
 * <b>打开档案界面时</b>触发的任意大小堆分配，而列举路径的 {@code readHeaderOrNull} 只吞
 * {@code IOException} 与 {@code RuntimeException}，{@code OutOfMemoryError} 会一路冒出去。
 * 详见 {@link #listingRead(long)} 的界取法。</p>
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
     * 档案<b>列举</b>读头部用的策略：放置预算十项全部放开，<b>但字符串字节以文件自身长度为界</b>。
     *
     * <p>界取「整份文件的字节数」而不是任何配置值：头部里声明的字符串必然<b>就在这份文件里</b>，
     * 所以「不比整个文件更长」是无需配置、也不随运行态限额变化的结构事实。它同时封住单字符串与
     * 累积字符串字节两处（头部虽只有一个名字字段，累积口径与解码侧同源更省心）。</p>
     *
     * @param fileBytes 该 QZBP 文件的字节数（调用方取 {@code Files.size}）
     * @return 除字符串字节外全部放开的策略
     * @throws IllegalArgumentException 文件字节数为负
     */
    public static BlueprintDecodePolicy listingRead(long fileBytes) {
        if (fileBytes < 0) {
            throw new IllegalArgumentException("fileBytes must not be negative: " + fileBytes);
        }
        return BlueprintDecodePolicy.builder()
            .maxDimension(Long.MAX_VALUE)
            .maxCellCount(Long.MAX_VALUE)
            .maxStringBytes(fileBytes)
            .maxTotalStringBytes(fileBytes)
            .maxTotalStates(Long.MAX_VALUE)
            .maxPropertiesPerState(Long.MAX_VALUE)
            .maxTotalProperties(Long.MAX_VALUE)
            .maxDiscreteYawSteps(Long.MAX_VALUE)
            .maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(Long.MAX_VALUE)
            .maxDecompressedTileEntityPayloadBytes(Long.MAX_VALUE)
            .maxManifestEntries(BlueprintDecodePolicy.DEFAULT_MAX_MANIFEST_ENTRIES)
            .build();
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
}
