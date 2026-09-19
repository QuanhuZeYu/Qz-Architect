package club.heiqi.qz_architect.blueprint.transfer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ShardRetryPolicyTest {

    @Test
    public void theBackoffDoublesAndStopsAtTheSingleTimeout() {
        ShardRetryPolicy policy = ShardRetryPolicy.of(5, 100L, 1000L);
        assertEquals(100L, policy.delayMillis(1));
        assertEquals(200L, policy.delayMillis(2));
        assertEquals(400L, policy.delayMillis(3));
        assertEquals(800L, policy.delayMillis(4));
        assertEquals(1000L, policy.delayMillis(5));
        assertEquals(1000L, policy.delayMillis(60));
    }

    @Test
    public void theLastAttemptHasNoSuccessor() {
        ShardRetryPolicy policy = ShardRetryPolicy.of(3, 100L, 1000L);
        assertTrue(policy.hasNextAttempt(1));
        assertTrue(policy.hasNextAttempt(2));
        assertFalse(policy.hasNextAttempt(3));
    }

    @Test
    public void aZeroBackoffRetriesImmediately() {
        assertEquals(0L, ShardRetryPolicy.of(2, 0L, 1000L).delayMillis(3));
    }

    @Test
    public void theDefaultsAreTheFallbackWhenTheConfigurationIsMissing() {
        ShardRetryPolicy defaults = ShardRetryPolicy.defaults();
        assertEquals(ShardRetryPolicy.DEFAULT_MAX_ATTEMPTS, defaults.maxAttempts());
        assertEquals(ShardRetryPolicy.DEFAULT_BACKOFF_BASE_MILLIS, defaults.backoffBaseMillis());
        assertEquals(ShardRetryPolicy.DEFAULT_TIMEOUT_MILLIS, defaults.timeoutMillis());
    }

    @Test(expected = IllegalArgumentException.class)
    public void aNonPositiveMaxAttemptsIsRejected() {
        ShardRetryPolicy.of(0, 1L, 1L);
    }

    @Test(expected = IllegalArgumentException.class)
    public void aNegativeBackoffBaseIsRejected() {
        ShardRetryPolicy.of(1, -1L, 1L);
    }

    @Test(expected = IllegalArgumentException.class)
    public void aNonPositiveTimeoutIsRejected() {
        ShardRetryPolicy.of(1, 1L, 0L);
    }

    @Test(expected = IllegalArgumentException.class)
    public void anAttemptBelowOneIsRejected() {
        ShardRetryPolicy.defaults().delayMillis(0);
    }
}
