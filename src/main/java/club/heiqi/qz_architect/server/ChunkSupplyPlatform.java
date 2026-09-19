package club.heiqi.qz_architect.server;

import java.io.IOException;

/**
 * 区块供给层与平台之间的<b>最小端口</b>：把「在这个世界里备好一个区块要多贵」的全部 MC 知识收在接口后面。
 *
 * <p><b>为什么必须端口化</b>：供给层的价值在于「创建侧与放置侧共用同一份区块可用性语义」（用户
 * 2026-09-19 裁定 ②），而这份语义的正确性只能靠用例守住——「限额有没有真的限住」「释放时会不会顺手
 * 卸掉世界原本加载的区块」这类回归，在真实服务端上要跑几分钟才看得见，在纯 JVM 用例里毫秒级就能定死。
 * 端口是实现该前提的唯一手段（与 {@code ServerBlueprintCaptureManager.Environment} 同一动机）。</p>
 *
 * <p><b>实现者的硬约束</b>（1.7.10 实测，见设计稿 §五）：
 * <ul>
 *   <li>{@link #generated} <b>不得有写盘副作用</b>——{@code RegionFileCache.createOrLoadRegionFile}
 *       会创建 region 文件与 region 目录，所以任何「这个区块生成了吗」的探测都必须先把「文件是否已存在」
 *       挡在前面，否则一次只读探测会给存档留下空 {@code .mca}；</li>
 *   <li>{@link #load} 是<b>同步阻塞</b>的（{@code ChunkProviderServer.loadChunk} 的方法注释原文即
 *       "loads or generates"），未生成时还会级联生成邻居。调用它会占满当前 server tick，所以调用频率
 *       必须由供给层的每 tick 限额兜住，端口实现自己不做节流；</li>
 *   <li>{@link #markUnload} 只是<b>标记</b>：真正的卸载由原版每 tick 的 {@code unloadQueuedChunks}
 *       执行，且距 spawn 128 格内（{@code ChunkProviderServer.unloadChunksIfNotNearSpawn} 的
 *       {@code short1 = 128}）的区块不会被真的卸掉。供给层的持有限额因此按<b>逻辑记账</b>而不是按
 *       「内存里还剩几个」判定，否则被 spawn 保护住的区块会让作业永远等不到配额。</li>
 * </ul>
 */
public interface ChunkSupplyPlatform {

    /**
     * @return 区块提供者当前是否可用；不可用时供给层把未决需求判为 {@code PROVIDER_UNAVAILABLE}
     *
     * <p><b>契约防御分支</b>：经仓内唯一实现（{@code MinecraftChunkSupplyPlatform}）在已核源码里
     * <b>不可达</b>——{@code World.chunkProvider} 只在构造期由 {@code createChunkProvider()} 赋值，
     * 全树无置空点（第 77 路 F8）。保留它是因为端口契约必须完整：提供者没了的时候，供给层要能把未决需求
     * 判成失败，而不是继续对着一个空洞问「这个区块在不在内存里」。</p>
     */
    boolean providerAvailable();

    /**
     * @return 该区块现在是否已加载在内存里（1.7.10 相应用 {@code ChunkProviderServer.chunkExists}）
     *
     * <p>这是最便宜的一条查询（哈希表命中，无磁盘 IO），会被逐格推进路径高频调用。</p>
     */
    boolean loaded(int chunkX, int chunkZ);

    /**
     * @return 该区块在磁盘上是否已生成
     *
     * <p><b>不得创建文件</b>（见类注释）。判不出来时按 {@code false} 返回是安全的：它只会让供给层走
     * 「加载」路径，而原版那条路径本来就会「已生成则读盘、未生成则生成」。</p>
     */
    boolean generated(int chunkX, int chunkZ);

    /**
     * 让该区块变成可读（已生成则读盘，未生成则生成）。<b>同步阻塞</b>。
     *
     * <p><b>已加载的区块也要照调</b>：1.7.10 的 {@code ChunkProviderServer.loadChunk} 第一件事就是把该
     * 区块从 {@code chunksToUnload} 里摘掉，而这是撤销「待卸载」标记的唯一入口。供给层依赖它，所以
     * 「已释放后又需要」的列不能走「反正还在内存」的捷径（第 77 路 F1）。</p>
     *
     * <p><b>经仓内唯一实现不会抛 {@link IOException}</b>：1.7.10 的
     * {@code ChunkProviderServer.safeLoadChunk} 把读盘异常 catch 成 null，{@code originalLoadChunk}
     * 随后转走 {@code provideChunk} 当场生成——读盘异常到不了这一层（第 77 路 F4，机制与后果登记在
     * {@code MinecraftChunkSupplyPlatform}）。签名保留异常是为了让别的平台实现能如实报错，
     * 供给层会据它累计重试次数。</p>
     *
     * @throws IOException 平台侧读盘失败（内置实现不抛，见上）
     */
    void load(int chunkX, int chunkZ) throws IOException;

    /** 标记卸载（只是标记，见类注释）；供给层只对本作业加载过的区块调用。 */
    void markUnload(int chunkX, int chunkZ);

    /** @return 当前驻留区块数（观测用，不参与限额判定） */
    int residentChunks();
}
