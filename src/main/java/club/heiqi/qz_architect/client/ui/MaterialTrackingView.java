package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 模式、统计范围和校验未知量就近呈现，不把完整计算误作完整世界校验。 */
final class MaterialTrackingView {

    private MaterialTrackingView() {}

    static void add(SceneNode parent, PanelStyle ui, PanelText text, MaterialPreparationModel model) {
        ui.text(parent, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            return page == null ? "" : text.text("materials_scope",
                text.text(page.tracking == Tracking.STATIC ? "tracking_static" : "tracking_dynamic"),
                text.text(page.remaining ? "materials_remaining" : "materials_total"));
        }, false);
        ui.text(parent, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            return page == null || !page.remaining || !page.complete ? ""
                : text.text(page.refreshing ? "materials_refreshing" : "materials_current");
        }, true);
        ui.text(parent, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            return page == null || !page.remaining ? "" : text.text("materials_verification",
                page.unverified, page.unloaded, page.conflicts, page.unsupported);
        }, true);
    }
}
