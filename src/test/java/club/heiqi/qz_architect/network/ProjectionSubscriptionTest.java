package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 连接代与订阅失效：旧回包不得覆盖新观察，失效是终局且保留首个原因。 */
public class ProjectionSubscriptionTest {
    @Test public void newerEpochSupersedesOlderResponses() {
        ConnectionEpoch current = ConnectionEpoch.of(2L);

        assertTrue(current.accepts(ConnectionEpoch.of(2L)));
        assertTrue(current.accepts(current.next()));
        assertFalse("旧连接的回包不得被接受", current.accepts(ConnectionEpoch.of(1L)));
        assertEquals(ConnectionEpoch.of(3L), current.next());
    }

    @Test public void activeSubscriptionAcceptsItsOwnEpochAndReportsNoReason() {
        ProjectionSubscription subscription = ProjectionSubscription.active(41L, 0, ConnectionEpoch.of(5L));

        assertTrue(subscription.isActive());
        assertNull(subscription.invalidationReason());
        assertTrue(subscription.accepts(ConnectionEpoch.of(5L)));
        assertFalse("更旧的连接代回包不得被接受", subscription.accepts(ConnectionEpoch.of(4L)));
        assertEquals(41L, subscription.projectionId());
        assertEquals(0, subscription.dimension());
    }

    @Test public void invalidationKeepsTheFirstReasonAndStopsAccepting() {
        ProjectionSubscription subscription = ProjectionSubscription.active(41L, 0, ConnectionEpoch.of(5L));

        subscription.invalidate(ProjectionSubscription.InvalidationReason.RULE_GENERATION);
        assertFalse(subscription.isActive());
        assertEquals(ProjectionSubscription.InvalidationReason.RULE_GENERATION, subscription.invalidationReason());

        subscription.invalidate(ProjectionSubscription.InvalidationReason.DIMENSION);
        assertEquals("首个失效原因即终局", ProjectionSubscription.InvalidationReason.RULE_GENERATION,
            subscription.invalidationReason());
        assertFalse("失效后不得再接受任何回包", subscription.accepts(ConnectionEpoch.of(5L)));
    }
}
