package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;

public class CaptureReceptionTest {

    private static byte[] frameOf(int shardIndex, int shardCount, byte[] payload) {
        return ShardHeader.of(
            shardIndex, shardCount, shardIndex, shardIndex + 1L, payload.length, ShardHeader.crc32(payload))
            .frame(payload);
    }

    @Test
    public void receivedShardsSurviveAReopenAndOnlyMissingOnesRemain() throws Exception {
        Path game = Files.createTempDirectory("qz-reception");
        byte[] first = new byte[] {1, 2, 3};
        byte[] second = new byte[] {4, 5};

        CaptureReception reception = CaptureReception.open(game.toFile(), 7L, 2);
        assertTrue(reception.accept(0, frameOf(0, 2, first)));

        CaptureReception reopened = CaptureReception.open(game.toFile(), 7L, 2);
        assertTrue(reopened.isReceived(0));
        assertFalse(reopened.isReceived(1));
        assertEquals(1, reopened.receivedCount());
        assertArrayEquals(new int[] {1}, reopened.missingShards());

        reopened.accept(1, frameOf(1, 2, second));
        assertTrue(reopened.isComplete());
        assertArrayEquals(new byte[] {9, 9, 1, 2, 3, 4, 5}, reopened.assemble(new byte[] {9, 9}));
    }

    @Test
    public void aTamperedShardIsRejectedAndNeverStored() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-tampered");
        CaptureReception reception = CaptureReception.open(game.toFile(), 8L, 1);
        byte[] frame = frameOf(0, 1, new byte[] {1, 2, 3});
        frame[frame.length - 1] ^= 0x7F;
        try {
            reception.accept(0, frame);
            fail("篡改过的片必须被拒绝");
        } catch (BlueprintFormatException expected) {
            assertEquals("片校验失败不得落盘", 0, reception.receivedCount());
        }
    }

    @Test
    public void aDuplicateShardIsReportedAsNotNew() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-duplicate");
        CaptureReception reception = CaptureReception.open(game.toFile(), 9L, 2);
        byte[] frame = frameOf(0, 2, new byte[] {1});
        assertTrue(reception.accept(0, frame));
        assertFalse(reception.accept(0, frame));
        assertEquals(1, reception.receivedCount());
    }

    @Test
    public void aShardWhoseHeaderDoesNotMatchTheRequestedIndexIsRejected() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-mismatch");
        CaptureReception reception = CaptureReception.open(game.toFile(), 10L, 2);
        try {
            reception.accept(1, frameOf(0, 2, new byte[] {1}));
            fail("片头片号与请求片号不一致必须被拒绝");
        } catch (BlueprintFormatException expected) {
            assertEquals(0, reception.receivedCount());
        }
    }

    @Test
    public void aMalformedStoredShardIsDroppedOnReopen() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-malformed");
        CaptureReception reception = CaptureReception.open(game.toFile(), 11L, 2);
        reception.accept(0, frameOf(0, 2, new byte[] {1, 2, 3}));
        Path stored = reception.directory().resolve("shard-0.bin");
        byte[] truncated = new byte[] {1, 2, 3};
        Files.write(stored, truncated);

        CaptureReception reopened = CaptureReception.open(game.toFile(), 11L, 2);
        assertEquals("坏片必须在接管阶段被丢弃", 0, reopened.receivedCount());
        assertFalse(Files.exists(stored));
    }

    @Test
    public void assembleRefusesAnIncompleteReception() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-incomplete");
        CaptureReception reception = CaptureReception.open(game.toFile(), 12L, 2);
        reception.accept(0, frameOf(0, 2, new byte[] {1}));
        try {
            reception.assemble(new byte[] {0});
            fail("未到齐不得拼接");
        } catch (IllegalStateException expected) {
            assertEquals(1, reception.receivedCount());
        }
    }

    @Test
    public void discardRemovesTheWholeSessionDirectory() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-discard");
        CaptureReception reception = CaptureReception.open(game.toFile(), 13L, 1);
        reception.accept(0, frameOf(0, 1, new byte[] {1}));
        Path directory = reception.directory();
        assertTrue(Files.isDirectory(directory));
        reception.discard();
        assertFalse("丢弃必须整目录删除，不产出半成品", Files.exists(directory));
    }

    @Test
    public void aFreshSessionDirectoryIsCreatedOnOpen() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-fresh");
        CaptureReception reception = CaptureReception.open(game.toFile(), 14L, 3);
        assertTrue(Files.isDirectory(reception.directory()));
        assertEquals(3, reception.shardCount());
        assertArrayEquals(new int[] {0, 1, 2}, reception.missingShards());
    }

    @Test
    public void pruneRemovesOnlySessionsOlderThanTheRetentionWindow() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-prune");
        CaptureReception fresh = CaptureReception.open(game.toFile(), 31L, 1);
        fresh.accept(0, frameOf(0, 1, new byte[] {1}));
        CaptureReception stale = CaptureReception.open(game.toFile(), 32L, 1);

        long now = System.currentTimeMillis();
        Files.setLastModifiedTime(
            stale.directory(), java.nio.file.attribute.FileTime.fromMillis(now - 1_000L));
        Files.setLastModifiedTime(fresh.directory(), java.nio.file.attribute.FileTime.fromMillis(now));

        int removed = CaptureReception.prune(game.toFile(), 500L, now);

        assertEquals("只清理超过保留窗口的会话", 1, removed);
        assertFalse(Files.exists(stale.directory()));
        assertTrue("窗口内的会话必须保留（同一 requestId 可续收）", Files.isDirectory(fresh.directory()));
        assertTrue(fresh.isReceived(0));
    }

    @Test
    public void pruneIgnoresForeignEntriesAndAMissingRoot() throws Exception {
        Path game = Files.createTempDirectory("qz-reception-prune-empty");
        long now = System.currentTimeMillis();
        assertEquals("没有暂存根目录时清理数为 0", 0, CaptureReception.prune(game.toFile(), 1L, now));

        Path root = game.resolve("qz_architect").resolve("capture-pending");
        Files.createDirectories(root);
        Files.write(root.resolve("not-a-session.txt"), new byte[] {1});
        assertEquals("非会话条目不得被当成会话清理", 0, CaptureReception.prune(game.toFile(), 1L, now));
        assertTrue("外来文件必须原样保留", Files.exists(root.resolve("not-a-session.txt")));
    }

    @Test(expected = IllegalArgumentException.class)
    public void aNonPositiveShardCountIsRejected() throws IOException {
        Path game = Files.createTempDirectory("qz-reception-zero");
        CaptureReception.open(game.toFile(), 15L, 0);
    }
}
