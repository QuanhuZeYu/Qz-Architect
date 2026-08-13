package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CapturePreviewSessionTest {

    @Test
    public void beginKeepsPreviewUntilConfirmAndThenClearsIt() {
        CapturePreviewSession session = new CapturePreviewSession();
        CapturePreview preview = new CapturePreview(new Object(), 0, CaptureRegion.between(0, 0, 0, 1, 1, 1));

        session.begin(preview);

        assertTrue(session.isActive());
        assertSame(preview, session.getPreview());
        assertSame(preview, session.confirm());
        assertFalse(session.isActive());
        assertTrue(session.getPreview() == null);
    }

    @Test
    public void cancelClearsPreviewAndInactiveSessionCannotFinish() {
        CapturePreviewSession session = new CapturePreviewSession();
        CapturePreview preview = new CapturePreview(new Object(), 0, CaptureRegion.between(0, 0, 0, 0, 0, 0));
        session.begin(preview);

        assertSame(preview, session.cancel());
        assertFalse(session.isActive());
        assertThrows(IllegalStateException.class, session::confirm);
        assertThrows(IllegalStateException.class, session::cancel);
    }

    @Test
    public void activeSessionCannotBeReplacedSilently() {
        CapturePreviewSession session = new CapturePreviewSession();
        session.begin(new CapturePreview(new Object(), 0, CaptureRegion.between(0, 0, 0, 0, 0, 0)));

        assertThrows(
            IllegalStateException.class,
            () -> session.begin(new CapturePreview(new Object(), 0, CaptureRegion.between(1, 1, 1, 1, 1, 1))));
    }
}
