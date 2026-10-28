package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneMasterDetail;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 转移工作区占满正文；两侧独立滚动，窄窗切换来源，背包槽位身份在刷新前后保持稳定。 */
final class MaterialSupplyView {
    private MaterialSupplyView(){}
    static SceneNode create(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port){
        Owner owner=page.scope().child();
        SceneNode container=PanelStyle.full(PanelStyle.column()).own(owner);
        ReadableSignal<Boolean> wide=page.domain().computed(owner,()->PanelStyle.panelWidth(page)>=PanelStyle.em(page)*64);
        SceneNode toolbar=PanelStyle.row(container),heading=PanelStyle.cell(toolbar);
        ui.label(heading,"supply_hint",true);
        SceneNode refresh=PanelStyle.column();ui.label(refresh,"refresh",false);
        ui.retainedAction(toolbar,()->text.text("refresh"),refresh,model::available,SceneCommand.of(model::canRead,model::refresh));
        SceneNode chooser=ui.tabs(container);
        chooser.parent().bind(NodeBinding.value(()->!wide.get(),SceneNode::visible));
        choose(ui,text,model,chooser,true);choose(ui,text,model,chooser,false);
        SceneNode inventory=inventory(page,ui,text,model,port),backpack=backpack(page,ui,text,model,port,owner);
        container.add(SceneMasterDetail.create(page,inventory,backpack,()->
            new SceneMasterDetail.Policy(wide.get(),wide.get()||model.backpackSelected.get(),1,1,0,0)).gap(12));
        SceneNode status=PanelStyle.column().gap(2);
        ui.text(status,()->model.moving.get()?text.text("supply_transferring"):model.loading.get()?text.text("supply_loading"):!model.available()?text.text("unavailable"):"",true);
        ui.text(status,()->model.locked()?text.text("supply_locked"):"",true);
        ui.text(status,model.problem,false);
        ui.text(status,()->{
            Materials.Result result=model.result.get();
            return result==null?"":text.text(model.filling.get()?"supply_filled":"supply_withdrawn",result.actualMoved,result.requested)
                +(result.code==Materials.Code.STALE?" · "+text.text("supply_changed"):"")
                +(result.message.isEmpty()?"":" · "+result.message);
        },false);
        ui.text(status,()->{Materials.Page data=model.snapshot.get();return data==null?"":data.message;},true);
        ui.text(status,()->{Materials.Page data=model.snapshot.get();return data==null?"":data.persistenceProblem;},false);
        SceneNode feedback=SceneScrollArea.create(page,status).node();
        feedback.bind(NodeBinding.value(()->PanelStyle.em(page)*4,(node,height)->node.size(Size.fill(1),Size.natural().bounds(0,height))));
        container.add(feedback);
        return container;
    }
    private static void choose(PanelStyle ui,PanelText text,MaterialSupplyModel model,SceneNode parent,boolean backpack){
        SceneNode label=PanelStyle.column();ui.label(label,backpack?"supply_backpack":"supply_inventory",false);
        ui.entry(parent,()->text.text(backpack?"supply_backpack":"supply_inventory"),label,()->model.backpackSelected.get()==backpack,
            SceneCommand.of(()->true,()->model.backpackSelected.set(backpack)));
    }
    private static SceneNode inventory(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port){
        SceneNode container=PanelStyle.full(PanelStyle.column());ui.heading(container,"supply_inventory");
        ui.label(container,"supply_withdraw_hint",true);
        SceneNode body=ui.scroll(container);body.padding(0);
        ui.text(body,()->model.snapshot.get()!=null&&model.rows.get().isEmpty()?text.text("supply_inventory_empty"):"",true);
        SceneNode rows=PanelStyle.column();body.add(rows);
        rows.bind(NodeBinding.repeat(model.rows,row->row.key,row->stored(page,ui,text,model,port,row)));
        container.add(ScenePagination.create(page,page.theme(),()->text.text("page",model.index.get()+1),
            ()->text.text("first_page"),SceneCommand.of(()->model.canRead()&&model.index.get()>0,model::first),
            ()->text.text("next_page"),SceneCommand.of(()->model.canRead()&&model.hasNext(),model::next)));
        return container;
    }
    private static SceneNode stored(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port,ReadableSignal<Materials.Row> row){
        Owner owner=page.scope().child();
        ReadableSignal<MaterialDemand.Row> display=page.domain().computed(owner,()->display(row.get().identity,row.get().damage));
        ReadableSignal<String> name=page.domain().computed(owner,()->port.materialName(display.get()));
        SceneNode holder=PanelStyle.column().own(owner),card=ui.card(holder);card.padding(0);
        SceneNode content=PanelStyle.row(8);
        content.add(icon(page,port,display));
        SceneNode names=PanelStyle.cell(content);ui.ellipsis(names,name,false);
        ui.ellipsis(names,()->details(text,row.get().damage,row.get().hasTag,row.get().key),true);
        SceneNode amount=PanelStyle.column().size(Size.natural(),Size.natural());content.add(amount);
        ui.text(amount,()->text.text("supply_stored",row.get().stored),false);
        ui.label(amount,"supply_withdraw",true);
        SceneNode action=ui.retainedAction(card,()->text.text("supply_stored_card",name.get(),row.get().stored),content,()->row.get().stored>0,
            SceneCommand.of(()->model.canTransfer()&&row.get().stored>0,()->model.withdraw(row.get()))).size(Size.fill(1),Size.natural());
        SceneTooltip.attach(page,action,()->SceneTooltip.Content.text(name.get()+"\n"+row.get().identity+"\n"
            +details(text,row.get().damage,row.get().hasTag,row.get().key)+"\n"+text.text("supply_withdraw_hint")));
        return holder;
    }
    private static SceneNode backpack(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port,Owner owner){
        ReadableSignal<Materials.Source[]> slots=page.domain().computed(owner,()->{
            Materials.Source[] values=new Materials.Source[Materials.MAX_SOURCES];
            for(Materials.Source source:model.sources.get())values[source.slot]=source;
            return values;
        });
        SceneNode container=PanelStyle.full(PanelStyle.column());ui.heading(container,"supply_backpack");
        ui.label(container,"supply_fill_hint",true);
        SceneNode body=PanelStyle.column();
        container.add(SceneScrollArea.create(page,body,new SceneScrollArea.Options().axes(SceneScrollArea.Axes.BOTH)).node());
        ui.text(body,()->model.snapshot.get()!=null&&model.sources.get().isEmpty()?text.text("supply_backpack_empty"):"",true);
        // 保持真实九列槽位；极窄窗口沿标准双轴视口滚动，焦点自动随框架滚入可见区。
        for(int start=9;start<Materials.MAX_SOURCES;start+=9)slotRow(page,ui,text,model,port,body,slots,start);
        ui.heading(body,"supply_hotbar");slotRow(page,ui,text,model,port,body,slots,0);
        return container;
    }
    private static void slotRow(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port,
            SceneNode parent,ReadableSignal<Materials.Source[]> slots,int start){
        SceneNode row=PanelStyle.row(0).size(Size.natural(),Size.natural())
            .bind(NodeBinding.value(()->Math.max(2,PanelStyle.em(page)/4),SceneNode::gap));parent.add(row);
        for(int slot=start;slot<start+9;slot++)row.add(slot(page,ui,text,model,port,slots,slot));
    }
    private static SceneNode slot(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port,
            ReadableSignal<Materials.Source[]> slots,int index){
        Owner owner=page.scope().child();
        ReadableSignal<Materials.Source> source=page.domain().computed(owner,()->slots.get()[index]);
        ReadableSignal<String> itemName=page.domain().computed(owner,()->{
            Materials.Source item=source.get();
            return item==null?"":!item.name.isEmpty()&&!item.name.equals(item.identity)?item.name:port.materialName(display(item.identity,item.damage));
        });
        SceneNode holder=PanelStyle.column().own(owner),card=ui.card(holder);card.padding(0);
        holder.bind(NodeBinding.value(()->PanelStyle.em(page)*3,(node,width)->node.size(Size.fixed(width),Size.natural())));
        SceneNode content=PanelStyle.column().gap(0),image=PanelStyle.column().gap(0);
        image.bind(NodeBinding.value(()->PanelStyle.em(page)*2,(node,size)->node.size(Size.fill(1),Size.fixed(size))));content.add(image);
        image.bind(NodeBinding.repeat(()->source.get()==null?Collections.emptyList():Collections.singletonList(source.get()),item->item.key,item->{
            Owner visual=page.scope().child();
            ReadableSignal<MaterialDemand.Row> display=page.domain().computed(visual,()->display(item.get().identity,item.get().damage));
            return SceneLayouts.center(icon(page,port,display)).own(visual);
        }));
        ui.text(content,()->source.get()==null?"—":Integer.toString(source.get().available)+(source.get().hasTag?" *":""),false);
        ReadableSignal<String> name=()->source.get()==null?text.text("supply_empty_slot",index+1):
            text.text("supply_source_card",index+1,itemName.get(),source.get().available);
        SceneNode action=ui.retainedAction(card,name,content,()->source.get()!=null,SceneCommand.of(()->model.canTransfer()&&source.get()!=null,()->model.fill(source.get())))
            .size(Size.fill(1),Size.natural()).bind(NodeBinding.value(()->Math.max(2,PanelStyle.em(page)/4),SceneNode::padding));
        SceneTooltip.attach(page,action,()->{
            Materials.Source item=source.get();
            return SceneTooltip.Content.text(item==null?text.text("supply_empty_slot",index+1):name.get()+"\n"+item.identity+"\n"
                +details(text,item.damage,item.hasTag,item.key)+"\n"+text.text("supply_fill_hint"));
        });
        return holder;
    }
    private static SceneNode icon(ScenePageContext page,InstancePort port,ReadableSignal<MaterialDemand.Row> display){
        return port.materialIcon(page,display).bind(NodeBinding.value(()->PanelStyle.em(page)*2,(node,size)->node.size(Size.fixed(size),Size.fixed(size))));
    }
    // 仅为轻量名称和基础图标提供注册身份；标签参与转移的精确比较仍归服务端，不在页面重建完整 NBT。
    private static MaterialDemand.Row display(String identity,int damage){return new MaterialDemand.Row(identity,damage,1);}
    private static String details(PanelText text,int damage,boolean hasTag,String key){
        return text.text(hasTag?"supply_tagged":"supply_plain",damage)+(hasTag?" · #"+key.substring(Math.max(0,key.length()-8)):"");
    }
}
