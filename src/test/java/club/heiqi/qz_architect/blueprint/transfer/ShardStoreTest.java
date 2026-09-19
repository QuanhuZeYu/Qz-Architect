package club.heiqi.qz_architect.blueprint.transfer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

import org.junit.Test;

/**
 * 片存储的纯逻辑用例（S7-2a）。
 *
 * <p><b>核心判据是"逐字节等价"</b>：把逐 cell 的编码字节按片落盘再读回，拼接结果必须与直接拼接
 * 完全一致——这是"分片不改变数据"的唯一可执行证明，也是后续把整份路径换成片路径的前提。</p>
 */
public class ShardStoreTest {

    /** 计入整份摘要的 QZBP header 字节（测试只关心摘要口径，内容任意）。 */
    private static final byte[] HEADER = new byte[] { 0x51, 0x5A, 0x42, 0x50 };

    @Test
    public void shardsReassembleByteForByte() throws Exception {
        Path dir = Files.createTempDirectory("qz-shards");
        ShardPlan plan = ShardPlan.of(10L, 3);
        byte[][] cells = syntheticCells(10);
        ShardStore store = ShardStore.create(dir, plan, HEADER);
        try {
            for (int index = 0; index < cells.length; index++) {
                store.appendCell(index, cells[index]);
            }
            store.complete();

            assertEquals("10 个 cell、每片 3 个 ⇒ 4 片（末片 1 个）", 4, store.shardCount());
            ByteArrayOutputStream joined = new ByteArrayOutputStream();
            for (int shard = 0; shard < plan.shardCount(); shard++) {
                byte[] frame = store.readShardFrame(shard);
                ShardHeader header = ShardHeader.decode(frame);
                assertEquals(shard, header.shardIndex());
                assertEquals(plan.shardCount(), header.shardCount());
                assertEquals(plan.fromCell(shard), header.fromCell());
                assertEquals(plan.toCell(shard), header.toCell());
                assertEquals(store.shardPayloadBytes(shard), header.payloadBytes());
                joined.write(ShardHeader.payloadOf(frame));
            }
            assertArrayEquals("片拼接必须与直接拼接逐字节一致", concat(cells), joined.toByteArray());
            assertEquals(concat(cells).length, store.totalBytes());
        } finally {
            store.close();
        }
        deleteRecursively(dir);
    }

    @Test
    public void theOverallDigestMatchesTheDirectDigest() throws Exception {
        Path dir = Files.createTempDirectory("qz-shards");
        byte[][] cells = syntheticCells(7);
        ShardStore store = ShardStore.create(dir, ShardPlan.of(7L, 2), HEADER);
        try {
            for (int index = 0; index < cells.length; index++) {
                store.appendCell(index, cells[index]);
            }
            store.complete();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(HEADER);
            assertArrayEquals("整体摘要必须等于「header + 全部 cell 字节」的摘要",
                digest.digest(concat(cells)), store.overallDigest());
        } finally {
            store.close();
        }
        deleteRecursively(dir);
    }

    @Test
    public void closingRemovesTheTemporaryFile() throws Exception {
        Path dir = Files.createTempDirectory("qz-shards");
        ShardStore store = ShardStore.create(dir, ShardPlan.of(1L, 1), HEADER);
        Path file = store.file();
        assertTrue("临时件必须存在", Files.exists(file));
        store.appendCell(0L, new byte[] { 1, 2, 3 });
        store.complete();
        store.close();
        assertFalse("close 必须回收临时件", Files.exists(file));
        deleteRecursively(dir);
    }

    @Test
    public void readingAShardBeforeItIsWrittenFailsFast() throws Exception {
        Path dir = Files.createTempDirectory("qz-shards");
        ShardStore store = ShardStore.create(dir, ShardPlan.of(4L, 2), HEADER);
        try {
            store.appendCell(0L, new byte[] { 1 });
            store.appendCell(1L, new byte[] { 2 });
            assertThrows(IndexOutOfBoundsException.class, () -> store.readShardFrame(1));
            store.appendCell(2L, new byte[] { 3 });
            store.appendCell(3L, new byte[] { 4 });
            store.complete();
            assertThrows(IndexOutOfBoundsException.class, () -> store.readShardFrame(2));
        } finally {
            store.close();
        }
        deleteRecursively(dir);
    }

    @Test
    public void appendingAfterCompleteFailsFast() throws Exception {
        Path dir = Files.createTempDirectory("qz-shards");
        ShardStore store = ShardStore.create(dir, ShardPlan.of(1L, 1), HEADER);
        try {
            store.appendCell(0L, new byte[] { 1 });
            store.complete();
            assertThrows(IllegalStateException.class, () -> store.appendCell(0L, new byte[] { 2 }));
        } finally {
            store.close();
        }
        deleteRecursively(dir);
    }

    /**
     * 少喂一格不得静默收尾（第 64 路 R64-O3）。
     *
     * <p>旧实现 {@code complete()} 不校验完整性：片头声明的 cell 区间与载荷对不上，整体摘要照样算得出来，
     * 坏数据要到接收侧整体校验才暴露——等于把服务端的错推给客户端。</p>
     */
    @Test
    public void completingWithoutEveryCellIsRejected() throws Exception {
        Path dir = Files.createTempDirectory("qz-shards");
        ShardStore store = ShardStore.create(dir, ShardPlan.of(4L, 2), HEADER);
        try {
            store.appendCell(0L, new byte[] { 1 });
            store.appendCell(1L, new byte[] { 2 });
            assertThrows("少喂 cell 不得静默收尾", IOException.class, store::complete);
        } finally {
            store.close();
        }
        deleteRecursively(dir);
    }

    @Test
    public void cellsFedOutOfOrderAreRejected() throws Exception {
        Path dir = Files.createTempDirectory("qz-shards");
        ShardStore store = ShardStore.create(dir, ShardPlan.of(4L, 2), HEADER);
        try {
            store.appendCell(0L, new byte[] { 1 });
            assertThrows(IllegalArgumentException.class, () -> store.appendCell(2L, new byte[] { 3 }));
        } finally {
            store.close();
        }
        deleteRecursively(dir);
    }

    private static byte[][] syntheticCells(int count) {
        byte[][] cells = new byte[count][];
        for (int index = 0; index < count; index++) {
            cells[index] = new byte[5 + index];
            for (int offset = 0; offset < cells[index].length; offset++) {
                cells[index][offset] = (byte) (index * 31 + offset);
            }
        }
        return cells;
    }

    private static byte[] concat(byte[][] cells) {
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        for (byte[] cell : cells) {
            joined.write(cell, 0, cell.length);
        }
        return joined.toByteArray();
    }

    private static void deleteRecursively(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        Files.walk(dir)
            .sorted(java.util.Comparator.reverseOrder())
            .forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // 临时目录清理失败不阻断用例
                }
            });
    }
}
