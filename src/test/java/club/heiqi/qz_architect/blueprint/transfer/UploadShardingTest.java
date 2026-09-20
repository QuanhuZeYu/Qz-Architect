package club.heiqi.qz_architect.blueprint.transfer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.BitSet;
import java.util.Random;

import org.junit.Test;

/**
 * 上传分片的地基：规划、乱序重组、断点续传位图。
 *
 * <p><b>为什么要有它</b>：2026-09-20 实机暴露——放置上传整包发送 27,047,028 字节，撞上 UILib 的 16 MiB
 * 逻辑上限，异常从 {@code drawScreen} 逃出。分片此前只实现了下发方向。这一层是上传方向的地基，
 * 用纯 JVM 用例把「乱序 / 重复 / 缺片 / 越界 / 长度不符」压住——它们在网络抖动下都会真实出现。</p>
 */
public class UploadShardingTest {

    @Test
    public void planSplitsByBytesAndPutsTheRemainderOnTheLastShard() {
        long total = 27_047_028L;
        UploadPlan plan = UploadPlan.of(total);

        // 27_047_028 / 524_288 = 51.58…（首版这里手算成了 53，被本断言抓住）
        assertEquals(52, plan.shardCount());
        assertEquals(0, plan.offsetOf(0));
        assertEquals(UploadPlan.SHARD_BYTES, plan.lengthOf(0));
        assertEquals(UploadPlan.SHARD_BYTES, plan.offsetOf(1));
        assertEquals(27_047_028L - 51L * UploadPlan.SHARD_BYTES, (long) plan.lengthOf(51));

        // 每一片的长度之和必须精确等于总字节——差一个字节就是数据损坏
        long sum = 0L;
        for (int i = 0; i < plan.shardCount(); i++) {
            sum += plan.lengthOf(i);
        }
        assertEquals(total, sum);
    }

    @Test
    public void planHandlesExactMultiplesAndRejectsNonPositive() {
        UploadPlan exact = UploadPlan.of(2L * UploadPlan.SHARD_BYTES);
        assertEquals(2, exact.shardCount());
        assertEquals(UploadPlan.SHARD_BYTES, exact.lengthOf(1));

        UploadPlan single = UploadPlan.of(1L);
        assertEquals(1, single.shardCount());
        assertEquals(1, single.lengthOf(0));

        assertThrows(IllegalArgumentException.class, () -> UploadPlan.of(0L));
        assertThrows(IllegalArgumentException.class, () -> UploadPlan.of(-1L));
    }

    @Test
    public void planRejectsShardIndexOutOfRange() {
        UploadPlan plan = UploadPlan.of(1000L);

        assertThrows(IllegalArgumentException.class, () -> plan.offsetOf(1));
        assertThrows(IllegalArgumentException.class, () -> plan.lengthOf(-1));
    }

    @Test
    public void assemblerRebuildsThePayloadWhenShardsArriveOutOfOrder() {
        byte[] payload = randomBytes(27_047_028L);
        UploadPlan plan = UploadPlan.of(payload.length);
        UploadAssembler assembler = UploadAssembler.forPlan(plan);

        // 逆序抵达：按片号落位必须与顺序抵达等价
        for (int i = plan.shardCount() - 1; i >= 0; i--) {
            assembler.accept(i, slice(payload, plan, i));
        }

        assertTrue(assembler.isComplete());
        assertEquals(plan.shardCount(), assembler.receivedShards());
        assertArrayEquals(payload, assembler.assemble());
    }

    @Test
    public void assemblerIgnoresDuplicateShardsButRejectsBadLengthAndIndex() {
        byte[] payload = randomBytes(3L * UploadPlan.SHARD_BYTES + 7L);
        UploadPlan plan = UploadPlan.of(payload.length);
        UploadAssembler assembler = UploadAssembler.forPlan(plan);

        byte[] first = slice(payload, plan, 0);
        assembler.accept(0, first);
        assembler.accept(0, first);
        assertEquals("重复片必须被忽略，不得重复计数", 1, assembler.receivedShards());

        assertThrows("长度不符是协议错，不是网络抖动",
            IllegalArgumentException.class, () -> assembler.accept(1, new byte[1]));
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(plan.shardCount(), first));
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(-1, first));
    }

    @Test
    public void incompleteUploadReportsItsMissingShardsInsteadOfAssembling() {
        byte[] payload = randomBytes(5L * UploadPlan.SHARD_BYTES);
        UploadPlan plan = UploadPlan.of(payload.length);
        UploadAssembler assembler = UploadAssembler.forPlan(plan);

        assembler.accept(0, slice(payload, plan, 0));
        assembler.accept(2, slice(payload, plan, 2));
        assembler.accept(4, slice(payload, plan, 4));

        assertFalse(assembler.isComplete());
        assertEquals(3, assembler.receivedShards());
        assertThrows(IllegalStateException.class, assembler::assemble);

        // 断点续传：位图必须精确反映已收片，客户端据此只补发缺的那两片
        BitSet bitmap = assembler.receivedBitmap();
        assertTrue(bitmap.get(0));
        assertFalse(bitmap.get(1));
        assertTrue(bitmap.get(2));
        assertFalse(bitmap.get(3));
        assertTrue(bitmap.get(4));

        assembler.accept(1, slice(payload, plan, 1));
        assembler.accept(3, slice(payload, plan, 3));
        assertTrue(assembler.isComplete());
        assertArrayEquals(payload, assembler.assemble());
    }

    private static byte[] slice(byte[] payload, UploadPlan plan, int shardIndex) {
        int offset = plan.offsetOf(shardIndex);
        int length = plan.lengthOf(shardIndex);
        byte[] shard = new byte[length];
        System.arraycopy(payload, offset, shard, 0, length);
        return shard;
    }

    private static byte[] randomBytes(long size) {
        byte[] bytes = new byte[(int) size];
        new Random(20260920L).nextBytes(bytes);
        return bytes;
    }
}
