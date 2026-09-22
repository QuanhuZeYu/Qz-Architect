package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * §6.7 三所有者分离后的读取并发防线：ready 后 getCell 线程安全（缓存是唯一可变读路径、
 * 索引 seek 串行化），与单线程参考逐格一致；LRU-2 淘汰不损坏后续读取。
 * 这是「读取所有者分离后可挂 IO 域／worker」的行为依据，不写字面快照。
 */
public class IndexedBlueprintConcurrencyTest {

    private static final BlueprintDecodePolicy POLICY = BlueprintDecodePolicy.defaultPolicy();

    @Test
    public void concurrentReadsAgreeWithASingleThreadedReference() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(5);
        CubicCell[] expected = new CubicCell[5];
        IndexedBlueprint reference = validated(qzbp);
        for (int i = 0; i < 5; i++) expected[i] = reference.getCell(i);
        reference.close();

        IndexedBlueprint shared = validated(qzbp);
        int threads = 4;
        int readsPerThread = 200;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> workers = new ArrayList<Thread>();
        AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        for (int t = 0; t < threads; t++) {
            final long seed = t;
            Thread worker = new Thread(() -> {
                try {
                    Random random = new Random(seed);
                    start.await();
                    for (int i = 0; i < readsPerThread; i++) {
                        int cellIndex = random.nextInt(5);
                        assertEquals(expected[cellIndex], shared.getCell(cellIndex));
                    }
                } catch (Throwable problem) {
                    failure.compareAndSet(null, problem);
                }
            }, "indexed-read-" + t);
            worker.start();
            workers.add(worker);
        }
        start.countDown();
        for (Thread worker : workers) worker.join(30_000L);
        for (Thread worker : workers) assertFalse("读取线程未在期限内结束", worker.isAlive());
        assertNull("并发读取不得失败或串扰", failure.get());
        shared.close();
    }

    @Test
    public void cacheEvictionKeepsReadsCorrect() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(5);
        IndexedBlueprint blueprint = validated(qzbp);
        CubicCell[] expected = new CubicCell[5];
        for (int i = 0; i < 5; i++) expected[i] = blueprint.getCell(i);
        // 5 格横跳读远超 LRU-2 容量：淘汰不得损坏后续读取
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 5; i++) {
                assertEquals("淘汰后重读必须逐格一致", expected[i], blueprint.getCell(i));
            }
        }
        blueprint.close();
    }

    private static IndexedBlueprint validated(byte[] qzbp) throws Exception {
        IndexedBlueprint blueprint = new IndexedBlueprint(qzbp, POLICY);
        while (!blueprint.isReady()) blueprint.advance();
        return blueprint;
    }
}
