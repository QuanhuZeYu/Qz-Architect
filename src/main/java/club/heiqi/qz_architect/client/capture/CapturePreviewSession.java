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

    /**
     * 轴向微调：只替换范围，世界与维度沿用当前预览。
     *
     * <p>不走 begin/cancel：那会把一次连续调整拆成"取消再建"，中间任何失败都会丢掉已锁定状态。</p>
     */
    public void resize(CaptureRegion region) {
        Objects.requireNonNull(region, "region");
        if (preview == null) {
            throw new IllegalStateException("Cannot resize without an active capture preview");
        }
        preview = new CapturePreview(preview.worldIdentityOf(), preview.dimensionOf(), region);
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
