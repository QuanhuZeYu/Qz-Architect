package club.heiqi.qz_architect.blueprint.transfer;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;

/**
 * 统一双向传输的完整性质防线（§8.1/§8.2）：片边界完整 cell、回程逐字节一致、单 cell 超容量明确拒绝、
 * 乱序/重复可校验接收、同片号冲突拒绝不静默覆盖、整体摘要屏障不产出半成品、取消只清本会话资源。
 */
public class UnifiedUploadTransferTest {

    private static final BlueprintDecodePolicy POLICY = BlueprintDecodePolicy.defaultPolicy();

    @Test
    public void framesCarryCompleteCellBoundariesAndRoundTripExactly() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(4);
        UploadShards shards = UploadShards.of(qzbp, POLICY, 2, 1024 * 1024);
        assertEquals(2, shards.shardCount());
        byte[] reassembled = new byte[qzbp.length];
        int cursor = 0;
        byte[] headerBytes = shards.headerBytes();
        System.arraycopy(headerBytes, 0, reassembled, 0, headerBytes.length);
        cursor = headerBytes.length;
        for (int shard = 0; shard < shards.shardCount(); shard++) {
            byte[] frame = shards.frame(shard);
            ShardHeader header = ShardHeader.decode(frame);
            // 片边界落在完整 cell 边界
            assertEquals(shard * 2L, header.fromCell());
            assertEquals(Math.min(4L, shard * 2L + 2L), header.toCell());
            byte[] payload = ShardHeader.payloadOf(frame);
            System.arraycopy(payload, 0, reassembled, cursor, payload.length);
            cursor += payload.length;
        }
        assertArrayEquals("统一计划回程必须逐字节一致", qzbp, reassembled);
        assertArrayEquals("整体摘要把 header 纳入同一口径", BlueprintDigest.sha256(qzbp), shards.overallDigest());
    }

    @Test
    public void singleCellOverTheChannelCapacityIsRejected() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(2);
        assertThrows(IllegalArgumentException.class, () -> UploadShards.of(qzbp, POLICY, 1, 1));
    }

    @Test
    public void receptionAcceptsOutOfOrderAndDuplicatesButRejectsConflict() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(4);
        UploadShards shards = UploadShards.of(qzbp, POLICY, 2, 1024 * 1024);
        Path directory = Files.createTempDirectory("upload-reception");
        UploadReception reception = new UploadReception(directory, shards.plan(), shards.headerBytes(),
            shards.overallDigest());
        try {
            byte[] second = shards.frame(1);
            byte[] first = shards.frame(0);
            assertTrue(reception.accept(second));
            assertTrue(reception.accept(first));
            assertTrue("重复片可校验接收（重传会重发）", reception.accept(second));
            assertTrue(reception.isComplete());
            // 同片号不同载荷：冲突拒绝，不静默覆盖
            byte[] conflicting = ShardHeader.of(1, 2, 2L, 4L, 3, ShardHeader.crc32(new byte[] { 9, 9, 9 }))
                .frame(new byte[] { 9, 9, 9 });
            assertFalse("冲突载荷必须拒绝", reception.accept(conflicting));
            assertNotNull(reception.failure());
            assertThrows(IllegalStateException.class, reception::assemble);
        } finally {
            reception.close();
        }
    }

    @Test
    public void overallDigestIsTheBarrierAgainstHalfProducts() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(4);
        UploadShards shards = UploadShards.of(qzbp, POLICY, 2, 1024 * 1024);
        Path directory = Files.createTempDirectory("upload-digest");
        UploadReception reception = new UploadReception(directory, shards.plan(), shards.headerBytes(),
            BlueprintDigest.sha256(new byte[] { 1, 2, 3 }));
        try {
            for (int shard = 0; shard < shards.shardCount(); shard++) {
                assertTrue(reception.accept(shards.frame(shard)));
            }
            assertThrows("整体摘要不符不得产出半成品", BlueprintFormatException.class, reception::assemble);
            assertThrows(IllegalStateException.class, reception::assemble);
        } finally {
            reception.close();
        }
    }

    @Test
    public void completeReceptionAssemblesExactlyOnce() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(3);
        UploadShards shards = UploadShards.of(qzbp, POLICY, 2, 1024 * 1024);
        Path directory = Files.createTempDirectory("upload-assemble");
        UploadReception reception = new UploadReception(directory, shards.plan(), shards.headerBytes(),
            shards.overallDigest());
        try {
            for (int shard = 0; shard < shards.shardCount(); shard++) {
                assertTrue(reception.accept(shards.frame(shard)));
            }
            assertArrayEquals(qzbp, reception.assemble());
            assertThrows("来源只能开放一次", IllegalStateException.class, reception::assemble);
        } finally {
            reception.close();
        }
    }

    @Test
    public void missingShardsAreTrackedAndCancelCleansOnlyThisSession() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(4);
        UploadShards shards = UploadShards.of(qzbp, POLICY, 2, 1024 * 1024);
        Path directory = Files.createTempDirectory("upload-cancel");
        UploadReception reception = new UploadReception(directory, shards.plan(), shards.headerBytes(),
            shards.overallDigest());
        assertTrue(reception.accept(shards.frame(0)));
        assertArrayEquals("缺片位图驱动断点续传", new int[] { 1 }, reception.missingShards());
        assertFalse(reception.isComplete());
        assertThrows(IllegalStateException.class, reception::assemble);
        reception.close();
        reception.close(); // close 幂等
        Path root = directory.resolve(".qz-architect-temporary");
        if (Files.exists(root)) {
            try (java.util.stream.Stream<Path> entries = Files.list(root)) {
                assertEquals("取消只清本会话资源：临时片存储必须收敛清理", 0L, entries.count());
            }
            Files.delete(root);
        }
        Files.delete(directory);
    }
}
