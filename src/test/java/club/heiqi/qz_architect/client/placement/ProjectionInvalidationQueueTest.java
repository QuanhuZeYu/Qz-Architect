package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.server.ObservationInvalidation;

public class ProjectionInvalidationQueueTest {

    @Test
    public void historicalWatermarksAreBoundedDuringContinuousPositionChurn() throws Exception {
        ProjectionInvalidationQueue queue = new ProjectionInvalidationQueue(4);
        for (int index = 0; index < 100; index++) {
            queue.enqueue(cell(1L, 0, index, 64, 0, index + 1L));
            queue.drain(4);
        }
        java.lang.reflect.Field field = ProjectionInvalidationQueue.class.getDeclaredField("latestSequences");
        field.setAccessible(true);
        assertTrue("已消费位置历史不能随使用时间无界积累", ((java.util.Map<?, ?>) field.get(queue)).size() <= 4);
    }

    @Test
    public void overflowRequestsProjectionResync() {
        ProjectionInvalidationQueue queue = new ProjectionInvalidationQueue(1);
        ObservationInvalidation first = cell(1L, 0, 0, 64, 0, 1L);
        ObservationInvalidation second = cell(1L, 0, 1, 64, 0, 2L);

        assertTrue(queue.enqueue(first));
        assertFalse(queue.enqueue(second));
        assertEquals(1, queue.drainOverflowedInvalidations().size());
        assertTrue(queue.drainOverflowedInvalidations().isEmpty());
    }

    private static ObservationInvalidation cell(long projectionId, int dimension, int x, int y, int z, long sequence) {
        return ObservationInvalidation.cell(projectionId,
            new ObservationInvalidation.CellKey(dimension, x, y, z),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, sequence);
    }
}
