package club.heiqi.qz_architect.blueprint.io;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 按需解码的蓝图 cell 来源：<b>内存有界</b>，峰值不再随蓝图总体积线性增长。
 *
 * <p><b>为什么需要它</b>：{@link club.heiqi.qz_architect.blueprint.model.Blueprint} 是全量物化实现，
 * 解码时把每个 cell 都建出来常驻内存（每 cell 4–8 KiB，上限约 16–32 MiB）。而放置与预览的访问是
 * <b>顺序</b>的（线性 positionIndex 推进），完全不需要"全部同时在内存"。</p>
 *
 * <p><b>实现方式</b>：流只向前推进，最多缓存最近 {@code cacheSize} 个 cell。请求的索引在游标之后
 * 就继续往前扫（扫过的 cell 直接丢给 GC，只留最近几个）；请求的索引在游标之前（正交变换会把目标序
 * 映射回源 cell 的<b>非顺序</b>次序）就<b>重新开流从头扫</b>——代价是 CPU，收益是内存有界。</p>
 *
 * <p><b>限额语义不变</b>：每次扫描都用新的 {@link QzbpBinaryCodec} 解码上下文，从 cell 0 顺序推进到
 * 目标 cell，因此到达第 N 格时的累计计数（字符串字节 / 状态数 / 属性数）与"整份顺序解码到第 N 格"
 * 完全一致——解码限额的判据不会被"重扫"绕过或放宽。</p>
 *
 * <p><b>已知代价</b>：反向访问距离超过缓存时是一次 O(N) 重扫。放置路径的访问模式是顺序推进，
 * 因此实际命中率很高；这一点在 S3 的段划分里会进一步收紧（段内顺序、跨段按需）。</p>
 */
public final class LazyBlueprint implements CellSource {

    /** 默认缓存 cell 数：8 × 8 KiB ≈ 64 KiB 量级，远小于"全部 cell"。 */
    public static final int DEFAULT_CACHE_SIZE = 8;

    private final byte[] qzbp;
    private final BlueprintDecodePolicy policy;
    private final BlueprintHeader header;
    private final int cacheSize;
    private final LinkedHashMap<Long, CubicCell> cache;

    private InputStream stream;
    private QzbpBinaryCodec.DecodeContextHolder context;
    /** 下一次从 {@link #stream} 读出的 cell 索引。 */
    private long cursor;

    /**
     * @param qzbp   完整 QZBP 字节
     * @param policy 解码限额
     * @throws IOException 头部损坏或 cell 数超限
     */
    public LazyBlueprint(byte[] qzbp, BlueprintDecodePolicy policy) throws IOException {
        this(qzbp, policy, DEFAULT_CACHE_SIZE);
    }

    /**
     * @param qzbp      完整 QZBP 字节
     * @param policy    解码限额
     * @param cacheSize 缓存 cell 数（≥1）
     * @throws IOException 头部损坏或 cell 数超限
     */
    public LazyBlueprint(byte[] qzbp, BlueprintDecodePolicy policy, int cacheSize) throws IOException {
        if (qzbp == null || qzbp.length == 0) {
            throw new BlueprintFormatException("Placement QZBP is empty");
        }
        if (policy == null) {
            throw new IllegalArgumentException("policy must not be null");
        }
        if (cacheSize < 1) {
            throw new IllegalArgumentException("cacheSize must be at least 1");
        }
        this.qzbp = qzbp;
        this.policy = policy;
        this.cacheSize = cacheSize;
        this.cache = new LinkedHashMap<Long, CubicCell>(cacheSize + 1, 0.75F, true) {

            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, CubicCell> eldest) {
                return size() > LazyBlueprint.this.cacheSize;
            }
        };
        // 头部单独读一次：它决定 cell 总数，也让构造期就能报出"版本不支持 / 头部损坏"
        InputStream probe = new ByteArrayInputStream(this.qzbp);
        this.header = QzbpCodec.readHeader(probe, policy);
        // 打开即校验 cell 数：限额判据必须在打开时生效，不能推迟到第一次取值
        openStream();
    }

    @Override
    public BlueprintHeader getHeader() {
        return header;
    }

    @Override
    public long getCellCount() {
        return header.getCellCount();
    }

    @Override
    public CubicCell getCell(long cellIndex) throws IOException {
        if (cellIndex < 0 || cellIndex >= header.getCellCount()) {
            throw new IndexOutOfBoundsException("Cell index: " + cellIndex);
        }
        CubicCell cached = cache.get(Long.valueOf(cellIndex));
        if (cached != null) {
            return cached;
        }
        if (cellIndex < cursor) {
            // 反向访问：重开流从头扫。重扫不改变限额语义（见类 javadoc）
            openStream();
        }
        while (cursor <= cellIndex) {
            CubicCell cell = QzbpBinaryCodec.readNextCell(stream, context);
            if (cursor == cellIndex) {
                cache.put(Long.valueOf(cellIndex), cell);
                cursor++;
                return cell;
            }
            cursor++;
        }
        throw new IllegalStateException("Lazy blueprint scan overshot cell " + cellIndex);
    }

    /** @return 当前缓存的 cell 数（测试用，验证内存确实有界） */
    public int getCachedCellCount() {
        return cache.size();
    }

    /**
     * 重开解码流。
     *
     * <p><b>不包装异常</b>：构造期与回退重扫都走这里，而 {@link QzbpBinaryCodec#openStream} 会抛出
     * {@link club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException} 这类<b>有分类意义的</b>
     * 检查异常——包成 {@link IllegalStateException} 会让调用方分不清"蓝图太大"与"对象被用坏了"。
     * 因此本方法声明 {@link IOException}，由 {@link #getCell} 原样向上传播。</p>
     */
    private void openStream() throws IOException {
        stream = new ByteArrayInputStream(qzbp);
        context = QzbpBinaryCodec.openStream(stream, policy);
        cursor = 0L;
        // 注意：缓存**不清空**——已解出的 cell 与流位置无关，保留它们正是缓存的意义
    }
}
