package club.heiqi.qz_architect.blueprint.transfer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ShardBitmapTest {

    @Test
    public void anEmptyBitmapMissesEveryShard() {
        ShardBitmap bitmap = ShardBitmap.of(5);
        assertArrayEquals(new int[] {0, 1, 2, 3, 4}, bitmap.missingShards());
        assertEquals(0, bitmap.receivedCount());
        assertEquals(5, bitmap.missingCount());
        assertFalse(bitmap.isComplete());
    }

    @Test
    public void markingIsIdempotentAndCountsOnce() {
        ShardBitmap bitmap = ShardBitmap.of(3);
        assertTrue(bitmap.markReceived(1));
        assertFalse(bitmap.markReceived(1));
        assertEquals(1, bitmap.receivedCount());
        assertArrayEquals(new int[] {0, 2}, bitmap.missingShards());
    }

    @Test
    public void aFullyMarkedBitmapIsCompleteWithNoMissingShard() {
        ShardBitmap bitmap = ShardBitmap.of(64);
        for (int shardIndex = 0; shardIndex < 64; shardIndex++) {
            bitmap.markReceived(shardIndex);
        }
        assertTrue(bitmap.isComplete());
        assertEquals(0, bitmap.missingShards().length);
    }

    @Test
    public void shardIndexesBeyondTheWordBoundaryAreTrackedIndependently() {
        ShardBitmap bitmap = ShardBitmap.of(130);
        bitmap.markReceived(0);
        bitmap.markReceived(63);
        bitmap.markReceived(64);
        bitmap.markReceived(129);
        assertTrue(bitmap.isReceived(63));
        assertTrue(bitmap.isReceived(64));
        assertTrue(bitmap.isReceived(129));
        assertFalse(bitmap.isReceived(65));
        assertEquals(4, bitmap.receivedCount());
        assertEquals(126, bitmap.missingCount());
        assertArrayEquals(new int[] {1, 2, 3, 4, 5}, java.util.Arrays.copyOf(bitmap.missingShards(), 5));
    }

    @Test(expected = IllegalArgumentException.class)
    public void aNonPositiveShardCountIsRejected() {
        ShardBitmap.of(0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void anOutOfRangeShardIndexIsRejectedOnMark() {
        ShardBitmap.of(4).markReceived(4);
    }

    @Test(expected = IllegalArgumentException.class)
    public void anOutOfRangeShardIndexIsRejectedOnRead() {
        ShardBitmap.of(4).isReceived(-1);
    }
}
