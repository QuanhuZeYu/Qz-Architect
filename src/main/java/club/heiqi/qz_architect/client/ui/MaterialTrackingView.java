package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 模式和更新阶段合并为摘要；待校验等非零缺口仍直接展示。 */
final class MaterialTrackingView {

    private MaterialTrackingView() {}

    static void add(ScenePageContext context, SceneNode parent, PanelStyle ui, PanelText text,
        MaterialPreparationModel model) {
        SceneNode summary = ui.ellipsis(parent, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            if (page == null) return "";
            String scope = text.text("materials_scope",
                text.text(page.tracking == Tracking.STATIC ? "tracking_static_short" : "tracking_dynamic_short"),
                text.text(page.remaining ? "materials_remaining" : "materials_total"));
            return page.remaining && page.complete ? scope + " · "
                + text.text(page.refreshing ? "materials_refreshing" : "materials_current") : scope;
        }, true).size(Size.fill(1), Size.natural());
        SceneTooltip.attach(context, summary, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            return SceneTooltip.Content.text(page == null ? "" : text.text("materials_scope",
                text.text(page.tracking == Tracking.STATIC ? "tracking_static" : "tracking_dynamic"),
                text.text(page.remaining ? "materials_remaining" : "materials_total"))
                + (page.remaining ? "\n" + verification(text, page) : ""));
        });
        ui.text(parent, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            return page == null || !page.remaining || page.unverified == 0 && page.unloaded == 0
                && page.conflicts == 0 && page.unsupported == 0 ? "" : verification(text, page);
        }, true);
    }

    private static String verification(PanelText text, MaterialPreparation.Page page) {
        String result = text.text("materials_verification", page.unverified, page.unloaded, page.conflicts, page.unsupported);
        return page.tracking == Tracking.STATIC && page.complete && page.unverified > 0
            ? result + " · " + text.text("materials_static_verify_hint") : result;
    }
}
