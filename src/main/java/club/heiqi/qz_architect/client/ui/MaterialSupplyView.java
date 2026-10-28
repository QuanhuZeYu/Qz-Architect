package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 独立有界工作区；库存分页与背包槽位分别展示，滚动及操作沿用通用 scene 控件。 */
final class MaterialSupplyView {
    private MaterialSupplyView(){}
    static SceneNode create(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model){
        SceneNode container=PanelStyle.column();
        container.bind(NodeBinding.value(()->PanelStyle.em(page)*15,(node,height)->node.size(Size.fill(1),Size.fixed(height))));
        SceneNode toolbar=ui.actions(container);ui.heading(toolbar,"supply_title");
        ui.button(toolbar,()->text.text("refresh"),PanelStyle.ActionStyle.STANDARD,SceneCommand.of(model::canRead,model::refresh));
        SceneNode body=ui.scroll(container);body.padding(0);
        ui.label(body,"supply_hint",true);
        ui.text(body,()->model.moving.get()?text.text("supply_transferring"):model.loading.get()?text.text("supply_loading"):!model.available()?text.text("unavailable"):"",true);
        ui.text(body,()->model.locked()?text.text("supply_locked"):"",true);
        ui.text(body,model.problem,false);
        ui.text(body,()->{
            Materials.Result result=model.result.get();
            return result==null?"":text.text(model.filling.get()?"supply_filled":"supply_withdrawn",result.actualMoved,result.requested)
                +(result.code==Materials.Code.STALE?" · "+text.text("supply_changed"):"")
                +(result.message.isEmpty()?"":" · "+result.message);
        },false);
        ui.text(body,()->{Materials.Page data=model.snapshot.get();return data==null?"":data.message;},true);
        ui.text(body,()->{Materials.Page data=model.snapshot.get();return data==null?"":data.persistenceProblem;},false);
        SceneNode columns=PanelStyle.row(8);body.add(columns);
        columns.bind(NodeBinding.value(()->PanelStyle.panelWidth(page,94,60)<PanelStyle.em(page)*42?SceneNode.Axis.COLUMN:SceneNode.Axis.ROW,SceneNode::axis));
        SceneNode inventory=PanelStyle.cell(columns);ui.heading(inventory,"supply_inventory");
        ui.text(inventory,()->model.snapshot.get()!=null&&model.rows.get().isEmpty()?text.text("supply_inventory_empty"):"",true);
        SceneNode stored=PanelStyle.column();inventory.add(stored);
        stored.bind(NodeBinding.repeat(model.rows,row->row.key,row->stored(page,ui,text,model,row)));
        SceneNode backpack=PanelStyle.cell(columns);ui.heading(backpack,"supply_backpack");
        ui.text(backpack,()->model.snapshot.get()!=null&&model.sources.get().isEmpty()?text.text("supply_backpack_empty"):"",true);
        SceneNode sources=PanelStyle.column();backpack.add(sources);
        sources.bind(NodeBinding.repeat(model.sources,source->source.slot,source->source(page,ui,text,model,source)));
        container.add(ScenePagination.create(page,page.theme(),()->text.text("page",model.index.get()+1),
            ()->text.text("first_page"),SceneCommand.of(()->model.canRead()&&model.index.get()>0,model::first),
            ()->text.text("next_page"),SceneCommand.of(()->model.canRead()&&model.hasNext(),model::next)));
        return container;
    }
    private static SceneNode stored(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,ReadableSignal<Materials.Row> row){
        SceneNode holder=PanelStyle.column(),card=ui.card(holder);
        ui.ellipsis(card,()->row.get().identity,false);
        ui.text(card,()->text.text("supply_stored",row.get().stored),false);
        ui.text(card,()->details(text,row.get().damage,row.get().hasTag),true);
        ui.button(ui.actions(card),()->text.text("supply_withdraw"),PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(()->model.canTransfer()&&row.get().stored>0,()->model.withdraw(row.get())));
        holder.bind(NodeBinding.semantics(()->SceneSemantics.builder(SceneSemantics.Role.GROUP)
            .name(text.text("supply_stored_card",row.get().identity,row.get().stored)).build()));
        SceneTooltip.attach(page,holder,()->SceneTooltip.Content.text(row.get().identity+"\n"+row.get().key));
        return holder;
    }
    private static SceneNode source(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,ReadableSignal<Materials.Source> source){
        SceneNode holder=PanelStyle.column(),card=ui.card(holder);
        ui.ellipsis(card,()->source.get().name.isEmpty()?source.get().identity:source.get().name,false);
        ui.ellipsis(card,()->source.get().identity,true);
        ui.text(card,()->text.text("supply_source",source.get().slot+1,source.get().available),false);
        ui.text(card,()->details(text,source.get().damage,source.get().hasTag),true);
        ui.button(ui.actions(card),()->text.text("supply_fill"),PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(()->model.canTransfer()&&source.get().available>0,()->model.fill(source.get())));
        holder.bind(NodeBinding.semantics(()->SceneSemantics.builder(SceneSemantics.Role.GROUP)
            .name(text.text("supply_source_card",source.get().slot+1,source.get().name,source.get().available)).build()));
        SceneTooltip.attach(page,holder,()->SceneTooltip.Content.text(source.get().identity+"\n"+source.get().key));
        return holder;
    }
    private static String details(PanelText text,int damage,boolean hasTag){return text.text(hasTag?"supply_tagged":"supply_plain",damage);}
}
