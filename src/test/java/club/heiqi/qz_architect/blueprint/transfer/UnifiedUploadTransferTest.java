package club.heiqi.qz_architect.blueprint.transfer;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;
import club.heiqi.qz_architect.blueprint.io.QzbpCellRanges;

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
        UploadReception reception = new UploadReception(directory, shards.plan(), qzbp.length,
            shards.headerBytes(), shards.overallDigest());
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
        UploadReception reception = new UploadReception(directory, shards.plan(), qzbp.length,
            shards.headerBytes(), BlueprintDigest.sha256(new byte[] { 1, 2, 3 }));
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
        UploadReception reception = new UploadReception(directory, shards.plan(), qzbp.length,
            shards.headerBytes(), shards.overallDigest());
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

    /**
     * 声明片数的资源成本超出声明字节预算即明确拒绝，且发生在分配位图与三个 per-shard 数组之前
     * （审查 P1-4：{@code totalBytes=1 + cellCount=100000000 + cellsPerShard=1} 曾可申请约 2e9 字节）。
     */
    @Test
    public void anImpossiblePlanIsRejectedBeforeAllocating() throws Exception {
        Path directory = Files.createTempDirectory("upload-plan-budget");
        // 每片至少承载 1 个完整 cell、每个 cell 至少 1 字节：1 字节预算容不下 1 亿片
        assertThrows(BlueprintFormatException.class, () -> new UploadReception(
            directory, ShardPlan.of(100_000_000L, 1), 1L, new byte[0], BlueprintDigest.sha256(new byte[] { 1 })));
    }

    /**
     * 收片累计量受声明总长预算约束：超出在<b>接收期</b>即失败，而不是收齐后按实际累计量整包分配、
     * 再在交付时才发现长度不符（审查 P1-5）。
     */
    @Test
    public void shardsBeyondTheDeclaredBudgetFailDuringReception() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(4);
        UploadShards shards = UploadShards.of(qzbp, POLICY, 2, 1024 * 1024);
        Path directory = Files.createTempDirectory("upload-budget");
        // 声明比真实档案少 1 字节：第二片必然越过预算
        UploadReception reception = new UploadReception(
            directory, shards.plan(), qzbp.length - 1, shards.headerBytes(), shards.overallDigest());
        try {
            assertTrue(reception.accept(shards.frame(0)));
            assertFalse("超出声明预算的片必须在接收期失败", reception.accept(shards.frame(1)));
            assertNotNull(reception.failure());
        } finally {
            reception.close();
        }
    }

    /**
     * 多个各自合法的 cell 合片超通道容量时收缩计划，而不是让整份蓝图提交失败（审查 P2-6）：
     * 片边界仍落在完整 cell 边界，且每片载荷都装得进容量。
     */
    @Test
    public void overfullGroupsShrinkThePlanInsteadOfFailingTheUpload() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(4);
        QzbpCellRanges ranges = QzbpCellRanges.scan(qzbp, POLICY);
        int widestCell = 0;
        for (long cell = 0; cell < ranges.cellCount(); cell++) {
            widestCell = Math.max(widestCell, ranges.lengthOf(cell));
        }
        // 容量恰放得下一个 cell、放不下任何两个：声明的 64 cell/片必须收缩到 1
        UploadShards shards = UploadShards.of(qzbp, POLICY, 64, widestCell);
        assertEquals(4, shards.shardCount());
        assertEquals(1, shards.plan().cellsPerShard());
        for (int shard = 0; shard < shards.shardCount(); shard++) {
            assertTrue(ShardHeader.payloadOf(shards.frame(shard)).length <= widestCell);
        }
    }

    @Test
    public void missingShardsAreTrackedAndCancelCleansOnlyThisSession() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(4);
        UploadShards shards = UploadShards.of(qzbp, POLICY, 2, 1024 * 1024);
        Path directory = Files.createTempDirectory("upload-cancel");
        UploadReception reception = new UploadReception(directory, shards.plan(), qzbp.length,
            shards.headerBytes(), shards.overallDigest());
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
