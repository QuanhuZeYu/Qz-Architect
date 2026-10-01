package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 会话换代必须让上一会话的排队任务失效，否则旧连接的回调会在新会话里照常执行。 */
public class SessionEpochsTest {

    @Test public void advancingInvalidatesQueuedTokens() {
        SessionEpochs epochs = new SessionEpochs();
        ConnectionEpoch queued = epochs.current();

        ConnectionEpoch next = epochs.advance();

        assertFalse("上一会话的排队任务必须作废", epochs.isCurrent(queued));
        assertTrue(epochs.isCurrent(next));
        assertEquals(next, epochs.current());
        assertTrue("新代号必须比旧代号新", next.compareTo(queued) > 0);
    }

    @Test public void tokensFromTheCurrentSessionRemainValid() {
        SessionEpochs epochs = new SessionEpochs();
        ConnectionEpoch token = epochs.current();

        assertTrue(epochs.isCurrent(token));
        assertFalse("不是本会话的代号不得通过", epochs.isCurrent(null));
        assertFalse(epochs.isCurrent(ConnectionEpoch.of(-1L)));
    }
}
