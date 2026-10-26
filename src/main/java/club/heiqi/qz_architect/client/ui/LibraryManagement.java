package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 蓝图库管理沿用正式编辑与模态控件；确认身份在打开时固定，取消是默认焦点。 */
final class LibraryManagement {
    private LibraryManagement() {}

    static void editor(SceneNode parent,PanelStyle ui,LibraryBrowser model,ReadableSignal<Boolean> interactive) {
        SceneNode group=PanelStyle.column(); parent.add(group);
        group.bind(NodeBinding.value(()->model.selected.get()!=null,SceneNode::visible));
        SceneNode card=ui.card(group);
        ui.heading(card,"library_name");
        ui.label(card,"library_name_hint",true);
        card.add(ui.field(model.name,()->!model.actionable() || model.loading.get() || model.deleting(),submission->model.name.accept(submission,submission.text)));
        SceneNode save=ui.button(card,()->ToolText.trackedText("library_save"),PanelStyle.ActionStyle.PRIMARY,()->{
            if(interactive.get())model.rename();
        });
        save.bind(NodeBinding.value(()->interactive.get() && model.canRename(),SceneNode::enabled));
    }

    static SceneNode confirmation(ScenePageContext page,PanelStyle ui,LibraryBrowser model) {
        SceneNode header=PanelStyle.column(); ui.heading(header,"library_delete_title");
        SceneNode body=PanelStyle.full(PanelStyle.column()).scrollable(true).clip(true);
        ui.text(body,()->model.selected.get()==null?"":ToolText.trackedText("library_delete_target",model.selected.get().name),false);
        ui.label(body,"library_delete_hint",true);
        ui.label(body,"library_delete_references",true);
        ui.text(body,()->model.operating.get()?ToolText.trackedText("library_deleting"):model.actionProblem.get(),true);
        SceneNode footer=PanelStyle.row(8);
        footer.bind(NodeBinding.value(()->page.viewportWidth().get()>=PanelStyle.em(page)*36,
            (node,wide)->node.axis(wide?SceneNode.Axis.ROW:SceneNode.Axis.COLUMN)));
        SceneNode cancel=ui.button(footer,()->ToolText.trackedText("cancel"),PanelStyle.ActionStyle.STANDARD,model::cancelDelete);
        cancel.bind(NodeBinding.value(()->!model.operating.get(),SceneNode::enabled));
        SceneNode confirm=ui.button(footer,()->ToolText.trackedText("library_delete_confirm"),PanelStyle.ActionStyle.DANGER,model::delete);
        confirm.bind(NodeBinding.value(()->model.actionable() && !model.loading.get(),SceneNode::enabled));
        return SceneDialog.create(page,page.theme(),model::deleting,
            ()->new SceneDialog.Options(ToolText.trackedText("library_delete_title"),PanelStyle.em(page)*38,
                Math.max(1,Math.min(page.viewportHeight().get(),PanelStyle.em(page)*26))),
            new SceneDialog.Content(header,body,footer,cancel,model::cancelDelete));
    }
}
