package club.heiqi.qz_architect.blueprint.placement;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

/**
 * {@link PagedRecordStore} 的契约：内容与"全量在内存"等价，且内存有界。
 *
 * <p>它要防住两类回归：① 溢出/回读让记录**串页或丢内容**（这会让回滚还原错方块，属数据损坏）；
 * ② 驻留页数不受控（那等于换了个名字的全量列表）。</p>
 */
public class PagedRecordStoreTest {

    /** 内存载体：与文件载体同语义，省掉测试里的临时文件管理。 */
    private static final class MemorySink implements PagedRecordStore.PageSink {

        private final Map<Long, byte[]> pages = new HashMap<Long, byte[]>();
        private long nextOffset = 1L;
        private final Map<Long, Long> offsets = new HashMap<Long, Long>();
        private boolean closed;
        private boolean failWrites;
        private int writes;

        @Override
        public long append(long pageIndex, byte[] page) throws IOException {
            if (failWrites) {
                throw new IOException("disk full");
            }
            writes++;
            pages.put(Long.valueOf(pageIndex), page);
            long offset = nextOffset;
            offsets.put(Long.valueOf(pageIndex), Long.valueOf(offset));
            nextOffset += page.length;
            return offset;
        }

        @Override
        public byte[] read(long pageIndex, long offset) {
            byte[] page = pages.get(Long.valueOf(pageIndex));
            if (page == null || offsets.get(Long.valueOf(pageIndex)).longValue() != offset) {
                throw new IllegalStateException("Page " + pageIndex + " is missing");
            }
            return page;
        }

        @Override
        public void close() {
            closed = true;
            pages.clear();
        }
    }

    private static PagedRecordStore.Codec<String> strings() {
        return new PagedRecordStore.Codec<String>() {

            @Override
            public byte[] encode(String record) {
                return record.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }

            @Override
            public String decode(byte[] data) {
                return new String(data, java.nio.charset.StandardCharsets.UTF_8);
            }
        };
    }

    @Test
    public void everyRecordRoundTripsAcrossManyPages() throws Exception {
        MemorySink sink = new MemorySink();
        PagedRecordStore<String> store = new PagedRecordStore<String>(4, 2, sink, strings());
        List<String> expected = new ArrayList<String>();
        for (int index = 0; index < 97; index++) {
            String record = "record-" + index;
            expected.add(record);
            store.add(record);
        }

        assertEquals(97L, store.size());
        for (int index = 0; index < expected.size(); index++) {
            assertEquals("第 " + index + " 条必须与写入一致", expected.get(index), store.get(index));
        }
        store.close();
    }

    @Test
    public void outOfOrderAndRepeatedReadsStayCorrectAfterSpilling() throws Exception {
        MemorySink sink = new MemorySink();
        PagedRecordStore<String> store = new PagedRecordStore<String>(2, 1, sink, strings());
        for (int index = 0; index < 20; index++) {
            store.add("v" + index);
        }

        int[] order = { 19, 0, 13, 7, 7, 1, 18, 3 };
        for (int index : order) {
            assertEquals("乱序与重复读取必须取到同一条", "v" + index, store.get(index));
        }
        store.close();
    }

    /** 内存有界：驻留页数永远不超过构造时给的上界。 */
    @Test
    public void residentPagesNeverExceedTheBound() throws Exception {
        MemorySink sink = new MemorySink();
        PagedRecordStore<String> store = new PagedRecordStore<String>(8, 3, sink, strings());
        for (int index = 0; index < 500; index++) {
            store.add("payload-" + index);
            assertTrue("驻留页数必须始终有界，实际 " + store.getResidentPageCount(),
                store.getResidentPageCount() <= 3);
        }
        assertTrue("必须真的发生过溢出，否则本用例证明不了有界性", store.getSpilledBytes() > 0);
        store.close();
    }

    @Test
    public void boundsAndClosedStateAreEnforced() throws Exception {
        MemorySink sink = new MemorySink();
        PagedRecordStore<String> store = new PagedRecordStore<String>(2, 1, sink, strings());
        store.add("only");

        assertThrows(IndexOutOfBoundsException.class, () -> store.get(-1L));
        assertThrows(IndexOutOfBoundsException.class, () -> store.get(1L));
        assertThrows(IllegalArgumentException.class, () -> store.add(null));

        store.close();
        store.close();
        assertThrows(IllegalStateException.class, () -> store.add("late"));
        assertThrows(IllegalStateException.class, () -> store.get(0L));
        assertTrue("关闭必须释放载体", sink.closed);
    }

    @Test
    public void failedCloseRetainsCleanupResponsibilityWithoutReopeningTheStore() throws Exception {
        int[] attempts = { 0 };
        PagedRecordStore.PageSink sink = new PagedRecordStore.PageSink() {
            @Override public long append(long page, byte[] bytes) { return 0L; }
            @Override public byte[] read(long page, long offset) { return new byte[0]; }
            @Override public void close() throws IOException {
                attempts[0]++;
                if (attempts[0] == 1) throw new IOException("temporary close failure");
            }
        };
        PagedRecordStore<String> store = new PagedRecordStore<String>(1, 1, sink, strings());
        store.add("owned");
        assertThrows(IOException.class, store::close);
        assertThrows(IllegalStateException.class, () -> store.get(0L));
        store.close();
        store.close();
        assertEquals("只重试尚未成功的清理，成功后释放幂等", 2, attempts[0]);
    }

    @Test
    public void constructingWithInvalidBoundsIsRejected() {
        MemorySink sink = new MemorySink();
        assertThrows(IllegalArgumentException.class,
            () -> new PagedRecordStore<String>(0, 1, sink, strings()));
        assertThrows(IllegalArgumentException.class,
            () -> new PagedRecordStore<String>(1, 0, sink, strings()));
        assertThrows(IllegalArgumentException.class,
            () -> new PagedRecordStore<String>(1, 1, null, strings()));
    }

    /** 字节级：编码器抛出的 IOException 必须原样传播，不能被吞成空页。 */
    @Test
    public void codecFailuresPropagateInsteadOfSilentlyLosingRecords() throws Exception {
        MemorySink sink = new MemorySink();
        PagedRecordStore.Codec<String> failing = new PagedRecordStore.Codec<String>() {

            @Override
            public byte[] encode(String record) throws IOException {
                throw new IOException("encode failure");
            }

            @Override
            public String decode(byte[] data) {
                return "";
            }
        };
        PagedRecordStore<String> store = new PagedRecordStore<String>(1, 1, sink, failing);
        store.add("first");

        assertThrows(IOException.class, () -> store.add("second"));
        store.close();
    }

    /**
     * 回归防线（数据安全）：<b>溢出写失败不得丢记录</b>。
     *
     * <p>它挡住的是"先移出内存、再写文件"这种写法——那样在写失败时该页既不在内存也不在文件里，
     * 回滚依据被静默吞掉，而回滚是放置事务最后一道数据安全防线。正确顺序是先写成功再移出。</p>
     */
    @Test
    public void spillFailureKeepsThePageResidentInsteadOfLosingRecords() throws Exception {
        // 溢出载体**一律失败**：这样"要求腾位置"的那次追加必然走溢出路径并失败。
        // 注意第一页的创建不需要腾位置，因此 store.add("first") 仍会成功。
        PagedRecordStore.PageSink failingSink = new PagedRecordStore.PageSink() {

            @Override
            public long append(long pageIndex, byte[] page) throws IOException {
                throw new IOException("disk full");
            }

            @Override
            public byte[] read(long pageIndex, long offset) {
                throw new IllegalStateException("nothing should be read back in this test");
            }

            @Override
            public void close() {
                // no-op
            }
        };
        PagedRecordStore<String> store =
            new PagedRecordStore<String>(1, 1, failingSink, strings());
        store.add("first");

        // 第二页写入要求腾位置 → 溢出失败必须抛出去（不能静默降级）
        assertThrows(IOException.class, () -> store.add("second"));

        assertEquals("失败后已有的记录必须仍在内存里可读", "first", store.get(0L));
        assertEquals("失败的那次追加不得计入 size", 1L, store.size());
        store.close();
    }

    /**
     * 回归防线（数据丢失）：<b>"边写边读"下，未写满就被溢出的页必须能续写</b>。
     *
     * <p>审查者给出的复现路径：部分填充的最新页会被 get 路径的腾位选中并溢出；此后同一页号上
     * 的 add 若直接 new 空页，前面已写的记录就丢了，且再次溢出会覆盖旧偏移、让旧副本永久不可达。
     * 这里按同一序列复现：pageSize=2 / maxResident=2 下 add r0..r4 → get(3) → get(0) → add r5，
     * 然后必须能读回 r4。</p>
     */
    @Test
    public void partiallyFilledPageCanBeSpilledAndThenAppendedToAgain() throws Exception {
        MemorySink sink = new MemorySink();
        PagedRecordStore<String> store = new PagedRecordStore<String>(2, 2, sink, strings());
        for (int index = 0; index <= 4; index++) {
            store.add("r" + index);
        }

        assertEquals("r3", store.get(3L));
        assertEquals("r0", store.get(0L));

        store.add("r5");

        assertEquals("溢出过的部分页续写后，原有记录不得丢失", "r4", store.get(4L));
        assertEquals("r5", store.get(5L));
        for (int index = 0; index <= 5; index++) {
            assertEquals("r" + index, store.get(index));
        }
        store.close();
    }

    /**
     * 回归防线：溢出索引必须<b>跨扩容</b>仍然正确。
     *
     * <p>索引改成按下标增长的数组后，扩容本身成了新的出错面——写这个方法的第一版就漏了"把新数组
     * 交回调用方"，读回时仍看旧数组、长度恒为 0。这里用远超初始容量（16 页）的规模把它压出来：
     * 1000 条 / 每页 2 条 = 500 页，扩容要发生多次，且每一页都要能被正序与逆序读回。</p>
     */
    @Test
    public void spillIndexSurvivesManyArrayGrowths() throws Exception {
        MemorySink sink = new MemorySink();
        PagedRecordStore<String> store = new PagedRecordStore<String>(2, 3, sink, strings());
        for (int index = 0; index < 1000; index++) {
            store.add("v" + index);
        }

        assertEquals(1000L, store.size());
        for (int index = 0; index < 1000; index++) {
            assertEquals("正序第 " + index + " 条", "v" + index, store.get(index));
        }
        for (int index = 999; index >= 0; index--) {
            assertEquals("逆序第 " + index + " 条", "v" + index, store.get(index));
        }
        assertTrue("必须真的发生过溢出，否则本用例压不到扩容路径", store.getSpilledBytes() > 0);
        assertTrue("驻留页数仍必须有界", store.getResidentPageCount() <= 3);
        store.close();
    }

    /** 巨构的通知/回滚会重复扫账本；只读扫描不得让溢出文件随遍数继续增长。 */
    @Test
    public void repeatedScansDoNotRewriteCleanPages() throws Exception {
        MemorySink sink = new MemorySink();
        try (PagedRecordStore<String> store = new PagedRecordStore<String>(4, 2, sink, strings())) {
            int records = 97;
            for (int index = 0; index < records; index++) {
                store.add("record-" + index);
            }
            // 首次扫描使最后的驻留脏页也落盘；其后任何方向的读取都只应读，不应写。
            for (int index = 0; index < records; index++) {
                assertEquals("record-" + index, store.get(index));
            }
            assertEquals((records + 3) / 4, sink.writes);
            long bytes = store.getSpilledBytes();
            sink.failWrites = true;
            for (int pass = 0; pass < 3; pass++) {
                for (int index = records - 1; index >= 0; index--) {
                    assertEquals("record-" + index, store.get(index));
                }
                for (int index = 0; index < records; index++) {
                    assertEquals("record-" + index, store.get(index));
                }
            }
            assertEquals(bytes, store.getSpilledBytes());
            assertTrue(store.getResidentPageCount() <= 2);
        }
    }

    /** 部分页续写使旧副本失效；重写失败后仍须保留新增记录，不能退回旧副本。 */
    @Test
    public void failedRewriteRetainsAppendedPartialPage() throws Exception {
        MemorySink sink = new MemorySink();
        try (PagedRecordStore<String> store = new PagedRecordStore<String>(2, 1, sink, strings())) {
            store.add("r0");
            store.add("r1");
            store.add("r2");
            assertEquals("r0", store.get(0));
            store.add("r3");
            sink.failWrites = true;
            assertThrows(IOException.class, () -> store.get(0));
            assertEquals("r2", store.get(2));
            assertEquals("r3", store.get(3));
            sink.failWrites = false;
            assertEquals("r0", store.get(0));
            assertEquals("r2", store.get(2));
            assertEquals("r3", store.get(3));
        }
    }

    @Test
    public void byteArraysSurvivePageEncoding() throws Exception {
        MemorySink sink = new MemorySink();
        PagedRecordStore.Codec<byte[]> bytes = new PagedRecordStore.Codec<byte[]>() {

            @Override
            public byte[] encode(byte[] record) {
                return record;
            }

            @Override
            public byte[] decode(byte[] data) {
                return data;
            }
        };
        PagedRecordStore<byte[]> store = new PagedRecordStore<byte[]>(3, 1, sink, bytes);
        for (int index = 0; index < 30; index++) {
            store.add(new byte[] { (byte) index, (byte) (index + 1), (byte) (index + 2) });
        }

        assertArrayEquals(new byte[] { 7, 8, 9 }, store.get(7));
        assertArrayEquals(new byte[] { 29, 30, 31 }, store.get(29));
        store.close();
    }
}
