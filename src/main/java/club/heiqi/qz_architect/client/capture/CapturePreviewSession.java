package club.heiqi.qz_architect.client.capture;

import java.util.Objects;

/** Small client-side state holder for the confirmable capture preview. */
public final class CapturePreviewSession {

    private CapturePreview preview;

    public boolean isActive() {
        return preview != null;
    }

    public CapturePreview getPreview() {
        return preview;
    }

    public void begin(CapturePreview preview) {
        Objects.requireNonNull(preview, "preview");
        if (this.preview != null) {
            throw new IllegalStateException("A capture preview is already active");
        }
        this.preview = preview;
    }

    public CapturePreview confirm() {
        return finish("confirm");
    }

    public CapturePreview cancel() {
        return finish("cancel");
    }

    public void clear() {
        preview = null;
    }

    private CapturePreview finish(String action) {
        if (preview == null) {
            throw new IllegalStateException("Cannot " + action + " without an active capture preview");
        }
        CapturePreview finished = preview;
        preview = null;
        return finished;
    }
}
