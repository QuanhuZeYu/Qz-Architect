package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.ui.ClientState;
import club.heiqi.uilib.ui.reactive.ReadableSignal;

/** 客户端 HUD 关注状态机；投影进度只更新内容，不改焦点。 */
public final class HudFocusController {
    private final ClientState<HudFocus> focus = ClientState.create(HudFocus.none());
    private HudFocus selectedFocus = HudFocus.none();
    private final ClientState<OperationFocus> activeOperationSignal = ClientState.create(null);
    private OperationFocus activeOperation;
    private HudFocus focusBeforeOperation;

    public ReadableSignal<HudFocus> focus() { return focus; }

    public HudFocus current() { return selectedFocus; }

    public ReadableSignal<OperationFocus> activeOperationSignal() { return activeOperationSignal; }

    public OperationFocus activeOperation() { return activeOperation; }

    public boolean hasActiveOperation() { return activeOperation != null; }

    public void selectProjection(long projectionId) {
        if (activeOperation != null) {
            focusBeforeOperation = HudFocus.projection(projectionId);
        }
        updateFocus(projectionId);
    }

    private void updateFocus(long projectionId) {
        selectedFocus = HudFocus.projection(projectionId);
        focus.set(selectedFocus);
    }

    public void beginOperation(OperationFocus value) {
        if (value == null) return;
        if (activeOperation == null) {
            focusBeforeOperation = selectedFocus;
        }
        activeOperation = value;
        activeOperationSignal.set(value);
        if (value.getProjectionId() > 0L) {
            updateFocus(value.getProjectionId());
        }
    }

    public void finishOperation(OperationFocus value) {
        if (value != null && value.equals(activeOperation)) {
            activeOperation = null;
            activeOperationSignal.set(null);
            HudFocus previous = focusBeforeOperation;
            focusBeforeOperation = null;
            long restoreId = previous != null && previous.isSelected()
                ? previous.getProjectionId() : value.getProjectionId();
            selectProjection(restoreId);
        }
    }

    /** 进度包没有焦点写权限，保留该显式入口作为防回归契约。 */
    public void onProjectionProgress(long projectionId) {
        // 进度只更新事实，不拥有用户关注对象的写权限。
    }

    public void invalidateProjection(long projectionId) {
        if (projectionId <= 0L) return;
        if (focusBeforeOperation != null && focusBeforeOperation.getProjectionId() == projectionId) {
            focusBeforeOperation = HudFocus.none();
        }
        if (activeOperation != null && activeOperation.getProjectionId() == projectionId) {
            HudFocus previous = focusBeforeOperation;
            activeOperation = null;
            activeOperationSignal.set(null);
            focusBeforeOperation = null;
            if (selectedFocus.getProjectionId() == projectionId) {
                updateFocus(previous == null ? 0L : previous.getProjectionId());
            }
        } else if (selectedFocus.getProjectionId() == projectionId) {
            updateFocus(0L);
        }
    }
}
