package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CapturePreviewTest {

    @Test
    public void previewUsesWorldIdentityAndDimension() {
        Object world = new String("world");
        Object equalButDifferentWorld = new String("world");
        CaptureRegion region = CaptureRegion.between(1, 2, 3, 4, 5, 6);
        CapturePreview preview = new CapturePreview(world, -1, region);

        assertTrue(preview.belongsTo(world, -1));
        assertFalse(preview.belongsTo(equalButDifferentWorld, -1));
        assertFalse(preview.belongsTo(world, 0));
        assertSame(region, preview.getRegion());
    }

    @Test
    public void previewRejectsMissingIdentityOrRegion() {
        CaptureRegion region = CaptureRegion.between(0, 0, 0, 0, 0, 0);

        assertThrows(NullPointerException.class, () -> new CapturePreview(null, 0, region));
        assertThrows(NullPointerException.class, () -> new CapturePreview(new Object(), 0, null));
    }
}
