package club.heiqi.qz_architect.blueprint.placement;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 有界分页记录表：<b>内存只留最近若干页，其余整页溢出到文件</b>。
 *
 * <p><b>为什么需要它</b>：放置的回滚依据（每格原始状态）必须为<b>整个</b>作用域保留——它是回滚的
 * 唯一数据来源，不像解码产物那样"用过即可丢"。逐格一个对象 + 逐格 NBT 因此是巨构下最大的一块驻留
 * 内存。分页 + 溢出把内存压到「驻留页数 × 页大小」，与记录总数无关。</p>
 *
 * <p><b>本类定位：临时溢出，不是持久账本</b>。溢出页写在文件里，关闭即释放；<b>不</b>提供
 * "进程重启后继续回滚 / 续建"的能力——那属于段账本与提交点语义（设计稿 2.5.1），需要先定义
 * 「段账本 prepared / 作业 committed / 作业 aborted」三态与孤账本处理规则。本类刻意不抢跑那条
 * 语义：它只解决内存，不改变任何持久化承诺。</p>
 *
 * <p><b>页的生命周期</b>：记录顺序追加，一页写满就转下一页。驻留页被挤出时整页序列化后追加到
 * 文件尾，并把页号 → 文件偏移记进一张内存索引（每页一条，规模 = 记录数 / 页大小）；再被访问时整页
 * 读回。已有有效溢出副本的页只读淘汰时直接释放，不重复编码和写盘；只有追加改变了页内容，
 * 才使旧副本失效并在下次淘汰时重新写出。</p>
 *
 * <p>记录以追加时的值为准，调用方不得修改已追加或取回的记录对象；本表没有原地更新语义。</p>
 *
 * <p><b>溢出过的页可能被再次写入</b>：最新页在写满之前就可能被挤出（读路径的腾位会选"最久未访问"，
 * 而它可能正是当前正在追加的那一页）。因此 {@code add} 在重建页之前**必须**先查该页是否已溢出：
 * 已溢出则先读回整页再续写。漏掉这一步会让前面已写的记录丢失、并让旧偏移被覆盖
 * （旧副本永久不可达）——这是数据丢失类缺陷，<b>且只在"边写边读"的用法下才暴露</b>。</p>
 *
 * @param <T> 记录类型
 */
public final class PagedRecordStore<T> implements AutoCloseable {

    /** 记录编码器。 */
    public interface Codec<T> {

        /**
         * @param record 记录
         * @return 该记录的字节形式（不得为 null）
         * @throws IOException 编码失败
         */
        byte[] encode(T record) throws IOException;

        /**
         * @param data 字节形式
         * @return 记录
         * @throws IOException 解码失败
         */
        T decode(byte[] data) throws IOException;
    }

    /** 整页溢出的载体：只追加、按页号读回。 */
    public interface PageSink {

        /**
         * 追加一页。
         *
         * @param pageIndex 页号（部分页续写后可再次追加新副本，不覆盖旧字节）
         * @param page      序列化后的整页字节
         * @return 该页在载体中的偏移（供读回）
         * @throws IOException 写失败
         */
        long append(long pageIndex, byte[] page) throws IOException;

        /**
         * 读回一页。
         *
         * @param pageIndex 页号
         * @param offset    {@link #append} 返回的偏移
         * @return 整页字节
         * @throws IOException 读失败
         */
        byte[] read(long pageIndex, long offset) throws IOException;

        /** 释放载体（作业结束调用）。 */
        void close() throws IOException;
    }

    private final int pageSize;
    private final int maxResidentPages;
    private final PageSink sink;
    private final Codec<T> codec;
    private final Map<Long, Object[]> resident;

    /**
     * 已溢出页的载体偏移，按<b>页号下标</b>存放；{@link #NO_SPILL} 表示该页没有有效溢出副本。
     *
     * <p><b>为什么不是 HashMap</b>：页索引的条目数与"记录总数 / 页大小"同阶，而记录总数可以极大。
     * 按本仓新立的"内存门槛须给可复算证据"口径实算：现上限（16.7M 格）下两张 HashMap 约 6 MB、
     * 字节墙上限（2.15e9 格）下约 <b>768 MB</b>——这个常数会先于记录本体撞墙。换成下标数组后
     * 同规模约 <b>0.8 MB / 96 MB</b>（8 字节/页），量级降一个数量级。</p>
     *
     * <p>数组按下标增长，容量取"当前页数 + 少量余量"，扩容摊还 O(1)。</p>
     */
    private long[] spilledOffsets = new long[16];

    private long size;
    private long spilledBytes;
    private boolean closed;
    private boolean cleanupComplete;

    /** {@link #spilledOffsets} 中"无有效副本"的标记（偏移 0 是合法偏移，故用 -1）。 */
    private static final long NO_SPILL = -1L;

    /**
     * @param pageSize         每页记录数（≥1）
     * @param maxResidentPages 内存中最多保留的页数（≥1）
     * @param sink             整页溢出载体
     * @param codec            记录编码器
     */
    public PagedRecordStore(int pageSize, int maxResidentPages, PageSink sink, Codec<T> codec) {
        if (pageSize < 1) {
            throw new IllegalArgumentException("pageSize must be at least 1");
        }
        if (maxResidentPages < 1) {
            throw new IllegalArgumentException("maxResidentPages must be at least 1");
        }
        if (sink == null) {
            throw new IllegalArgumentException("sink must not be null");
        }
        this.pageSize = pageSize;
        this.maxResidentPages = maxResidentPages;
        this.sink = sink;
        this.codec = codec;
        this.resident = new LinkedHashMap<Long, Object[]>(maxResidentPages + 1, 0.75F, true);
        java.util.Arrays.fill(spilledOffsets, NO_SPILL);

    }

    /**
     * 追加一条记录。
     *
     * @param record 记录（不得为 null）
     * @throws IOException 溢出写失败
     */
    public void add(T record) throws IOException {
        if (record == null) {
            throw new IllegalArgumentException("record must not be null");
        }
        requireOpen();
        long pageIndex = size / pageSize;
        int offset = (int) (size % pageSize);
        Object[] page = resident.get(Long.valueOf(pageIndex));
        if (page == null) {
            // **必须先查"这一页是否已溢出"**：被溢出的页可以是尚未写满的最新页
            // （get 路径的腾位就可能选中它）。若这里直接 new 空页，前面已写的记录会丢失，
            // 且再次溢出会覆盖旧偏移、让旧副本永久不可达——这是数据丢失，不是性能问题。
            page = isSpilled(pageIndex)
                ? loadSpilledPage(pageIndex)
                : new Object[pageSize];
            makeRoomFor(pageIndex);
            resident.put(Long.valueOf(pageIndex), page);
        }
        // 部分页回读后续写会改变内容，旧偏移不能再作为干净页副本。
        // 仅失效已有索引槽：新页原本就是 NO_SPILL，无需为了驻留页扩容溢出索引。
        if (isSpilled(pageIndex)) {
            setSpilledOffset(pageIndex, NO_SPILL);
        }
        page[offset] = record;
        size++;
    }

    /**
     * 取一条记录。
     *
     * @param index 记录下标
     * @return 记录
     * @throws IOException 回读溢出页失败
     */
    @SuppressWarnings("unchecked")
    public T get(long index) throws IOException {
        requireOpen();
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("Record index: " + index);
        }
        long pageIndex = index / pageSize;
        int offset = (int) (index % pageSize);
        Object[] page = resident.get(Long.valueOf(pageIndex));
        if (page == null) {
            page = loadSpilledPage(pageIndex);
            makeRoomFor(pageIndex);
            resident.put(Long.valueOf(pageIndex), page);
        }
        Object slot = page[offset];
        if (slot == null) {
            throw new IllegalStateException("Record " + index + " was never written");
        }
        return (T) slot;
    }

    /** @return 已写入的记录数 */
    public long size() {
        return size;
    }

    /** @return 当前驻留内存的页数（测试用：验证内存确实有界） */
    public int getResidentPageCount() {
        return resident.size();
    }

    /** @return 已溢出的整页字节数（累计） */
    public long getSpilledBytes() {
        return spilledBytes;
    }

    @Override
    public void close() throws IOException {
        if (cleanupComplete) return;
        closed = true;
        resident.clear();
        spilledOffsets = new long[0];
        // 禁止再读写与清理完成是两件事；sink 失败仍保留重试责任。
        sink.close();
        cleanupComplete = true;
    }

    /**
     * 为新页腾位置：驻留页超限时把<b>最久未访问</b>的一页整页溢出。
     *
     * <p>用 {@code LinkedHashMap(accessOrder=true)} 的迭代顺序表达"最久未访问"；<b>不使用</b>
     * {@code removeEldestEntry}——那个回调不能做 IO，也没有"溢出失败"的传播路径。</p>
     *
     * <p><b>顺序不可颠倒</b>：必须<b>先溢出成功、再移出内存</b>。反过来写（先移出、再溢出）在溢出
     * 抛异常时会让这一页<b>既不在内存也不在文件里</b>——那是回滚依据的静默丢失，属数据安全缺陷。
     * 因此这里刻意不写成 {@code spill(remove(...))}：读起来更短，但失败即丢数据。</p>
     */
    private void makeRoomFor(long incomingPage) throws IOException {
        while (resident.size() >= maxResidentPages) {
            Long eldest = null;
            for (Long candidate : resident.keySet()) {
                if (candidate.longValue() != incomingPage) {
                    eldest = candidate;
                    break;
                }
            }
            if (eldest == null) {
                return;
            }
            Object[] page = resident.get(eldest);
            // 校验和回滚会多次顺序读整份账本；干净页已有有效副本，淘汰不应再编码/追加。
            if (!isSpilled(eldest.longValue())) {
                spill(eldest.longValue(), page);
            }
            resident.remove(eldest);
        }
    }

    private void spill(long pageIndex, Object[] page) throws IOException {
        byte[] encoded = encodePage(page);
        long offset = sink.append(pageIndex, encoded);
        setSpilledOffset(pageIndex, offset);
        spilledBytes += encoded.length;
    }

    private Object[] loadSpilledPage(long pageIndex) throws IOException {
        long offset = spilledOffset(pageIndex);
        if (offset == NO_SPILL) {
            throw new IllegalStateException("Page " + pageIndex + " is neither resident nor spilled");
        }
        return decodePage(sink.read(pageIndex, offset));
    }

    /** 整页序列化：每槽位「4 字节长度 + 字节体」，长度 -1 表示该槽位为空。 */
    private byte[] encodePage(Object[] page) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        for (int offset = 0; offset < page.length; offset++) {
            if (page[offset] == null) {
                output.writeInt(-1);
                continue;
            }
            @SuppressWarnings("unchecked")
            byte[] record = codec.encode((T) page[offset]);
            output.writeInt(record.length);
            output.write(record);
        }
        output.flush();
        return bytes.toByteArray();
    }

    private Object[] decodePage(byte[] encoded) throws IOException {
        java.io.DataInputStream input = new java.io.DataInputStream(new java.io.ByteArrayInputStream(encoded));
        Object[] page = new Object[pageSize];
        for (int offset = 0; offset < pageSize; offset++) {
            int length = input.readInt();
            if (length < 0) {
                continue;
            }
            byte[] record = new byte[length];
            input.readFully(record);
            page[offset] = codec.decode(record);
        }
        return page;
    }

    private boolean isSpilled(long pageIndex) {
        return pageIndex < spilledOffsets.length && spilledOffsets[(int) pageIndex] != NO_SPILL;
    }

    private long spilledOffset(long pageIndex) {
        return pageIndex < spilledOffsets.length ? spilledOffsets[(int) pageIndex] : NO_SPILL;
    }

    private void setSpilledOffset(long pageIndex, long offset) {
        if (pageIndex >= spilledOffsets.length) {
            // 按下标增长（容量翻倍）：摊还 O(1)，且每页只占 8 字节
            long capacity = spilledOffsets.length;
            while (capacity <= pageIndex) {
                capacity = capacity > (Long.MAX_VALUE / 2) ? Long.MAX_VALUE : capacity * 2;
            }
            int target = (int) Math.min(capacity, Integer.MAX_VALUE - 8);
            long[] grown = new long[target];
            java.util.Arrays.fill(grown, NO_SPILL);
            System.arraycopy(spilledOffsets, 0, grown, 0, spilledOffsets.length);
            spilledOffsets = grown;
        }
        spilledOffsets[(int) pageIndex] = offset;
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Paged record store is closed");
        }
    }
}
