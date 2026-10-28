package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 有界分页网格；卡片随实际约束换行，名称、图像与尺寸分别跟踪宿主资源和主题变化。 */
final class MaterialDemandView {
    private MaterialDemandView(){}
    static SceneNode create(ScenePageContext page,PanelStyle ui,PanelText text,MaterialDemandModel model,InstancePort port,MaterialSupplyModel supply){
        SceneNode container=PanelStyle.full(PanelStyle.column()),body=ui.scroll(container);body.padding(0);
        SceneNode demand=create(page,ui,text,model,port);
        // 整个工作面可滚动，短窗口仍可到达总需求与供应区；两区各自保留有界视口。
        demand.bind(NodeBinding.value(()->PanelStyle.em(page)*18,(node,height)->node.size(Size.fill(1),Size.fixed(height))));
        body.add(demand);body.add(MaterialSupplyView.create(page,ui,text,supply));
        return container;
    }
    static SceneNode create(ScenePageContext page,PanelStyle ui,PanelText text,MaterialDemandModel model,InstancePort port){
        SceneNode container=PanelStyle.full(PanelStyle.column());
        SceneNode toolbar=PanelStyle.row(8);container.add(toolbar);
        toolbar.add(SceneSearchField.create(page,model.search,page.theme(),submission->{
            model.search.accept(submission,submission.text);model.search(submission.text);
        },SceneTextField.SubmitPolicy.INPUT,()->text.text("materials_search"),()->text.text("search_clear"),()->{
            model.search.reset("");model.search("");
        }).node.bind(NodeBinding.value(model::available,SceneNode::enabled)));
        ui.button(toolbar,()->text.text("refresh"),PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(()->model.available()&&!model.loading.get(),model::first));
        ui.label(container,"materials_scope",true);
        ui.text(container,()->model.known.get()?text.text(model.unresolved.get()>0?"materials_partial":"materials_complete",model.unresolved.get()):"",true);
        SceneNode body=ui.scroll(container);body.padding(0);
        ui.text(body,()->{
            if(!model.available())return text.text("materials_unavailable");
            if(model.loading.get())return text.text("materials_loading");
            if(!model.problem.get().isEmpty())return model.problem.get();
            return model.known.get()&&model.rows.get().isEmpty()?text.text(model.search.text().get().isEmpty()?"materials_empty":"materials_no_match"):"";
        },true);
        SceneNode grid=SceneLayouts.wrap(()->Math.max(6,PanelStyle.em(page)*3/4));body.add(grid);
        grid.bind(NodeBinding.value(model::available,SceneNode::visible));
        grid.bind(NodeBinding.repeat(model.rows,MaterialDemand.Row::key,row->card(page,ui,text,port,row)));
        container.add(ScenePagination.create(page,page.theme(),()->text.text("page",model.index.get()+1),
            ()->text.text("first_page"),SceneCommand.of(()->model.available()&&!model.loading.get()&&model.index.get()>0,model::first),
            ()->text.text("next_page"),SceneCommand.of(()->model.available()&&!model.loading.get()&&model.next.get()!=null,model::next)));
        return container;
    }
    private static SceneNode card(ScenePageContext page,PanelStyle ui,PanelText text,InstancePort port,ReadableSignal<MaterialDemand.Row> row){
        SceneNode holder=PanelStyle.column();SceneNode card=ui.card(holder);
        holder.bind(NodeBinding.value(()->Math.max(1,Math.min(PanelStyle.em(page)*13,PanelStyle.panelWidth(page,94,60)-PanelStyle.em(page)*3)),
            (node,width)->node.size(Size.fixed(width),Size.natural())));
        SceneNode top=PanelStyle.row(8);card.add(top);
        top.add(port.materialIcon(page,row).bind(NodeBinding.value(()->PanelStyle.em(page)*3,(node,size)->node.size(Size.fixed(size),Size.fixed(size)))));
        SceneNode quantity=PanelStyle.cell(top);ui.label(quantity,"materials_required",true);
        ui.text(quantity,()->Long.toString(row.get().count),false);
        ui.ellipsis(card,()->port.materialName(row.get()),false);
        ui.ellipsis(card,()->row.get().identity,true);
        holder.bind(NodeBinding.semantics(()->SceneSemantics.builder(SceneSemantics.Role.GROUP)
            .name(text.text("materials_card",port.materialName(row.get()),row.get().count)).build()));
        SceneTooltip.attach(page,holder,()->SceneTooltip.Content.text(port.materialName(row.get())+"\n"+row.get().identity+" : "+row.get().damage));
        return holder;
    }
}
