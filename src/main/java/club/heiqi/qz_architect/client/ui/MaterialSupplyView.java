package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 实例库存使用剩余宽度，背包保留九列正方格；两区独立滚动并在窄窗切换。 */
final class MaterialSupplyView {
    private MaterialSupplyView(){}
    private static int spacing(ScenePageContext page){return Math.max(6,PanelStyle.em(page)*3/4);}
    private static int slotSize(ScenePageContext page){return PanelStyle.em(page)*7/2;}
    private static int slotGap(ScenePageContext page){return Math.max(2,PanelStyle.em(page)/3);}
    private static int backpackWidth(ScenePageContext page){return slotSize(page)*9+slotGap(page)*8+spacing(page)*2;}
    static SceneNode create(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port){
        Owner owner=page.scope().child();
        SceneNode container=PanelStyle.full(PanelStyle.column()).own(owner)
            .bind(NodeBinding.value(()->spacing(page),SceneNode::gap));
        ReadableSignal<Boolean> wide=page.domain().computed(owner,()->PanelStyle.panelWidth(page)>=backpackWidth(page)+PanelStyle.em(page)*30);
        SceneNode heading=PanelStyle.column();ui.label(heading,"supply_hint",true);
        // 自然宽刷新动作只占自己的文字预算，说明在空间不足时整行换到上方。
        SceneNode refresh=PanelStyle.column().size(Size.natural(),Size.natural());
        SceneNode refreshLabel=PanelStyle.column().size(Size.natural(),Size.natural());ui.label(refreshLabel,"refresh",false);
        ui.retainedAction(refresh,()->text.text("refresh"),refreshLabel,model::available,
            SceneCommand.of(model::canRead,model::refresh),SceneAppearance.Role.OUTLINE);
        container.add(SceneLayouts.split(heading,refresh,()->new SceneLayouts.SplitOptions(PanelStyle.em(page)*24,spacing(page))));
        SceneNode chooser=ui.tabs(container);
        chooser.parent().bind(NodeBinding.value(()->!wide.get(),SceneNode::visible));
        choose(ui,text,model,chooser,true);choose(ui,text,model,chooser,false);
        SceneNode inventory=inventory(page,ui,text,model,port),backpack=backpack(page,ui,text,model,port,owner);
        inventory.bind(NodeBinding.value(()->wide.get()||!model.backpackSelected.get(),SceneNode::visible));
        backpack.bind(NodeBinding.value(()->wide.get()||model.backpackSelected.get(),SceneNode::visible));
        backpack.bind(NodeBinding.value(()->wide.get()?backpackWidth(page):0,
            (node,width)->node.size(width>0?Size.fixed(width):Size.fill(1),Size.fill(1))));
        container.add(PanelStyle.full(PanelStyle.row(0)).add(inventory).add(backpack)
            .bind(NodeBinding.value(()->spacing(page),SceneNode::gap)));
        return container;
    }
    static SceneNode status(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model){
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
        return feedback;
    }
    private static void choose(PanelStyle ui,PanelText text,MaterialSupplyModel model,SceneNode parent,boolean backpack){
        SceneNode label=PanelStyle.column().size(Size.natural(),Size.natural());ui.label(label,backpack?"supply_backpack":"supply_inventory",false);
        ui.entry(parent,()->text.text(backpack?"supply_backpack":"supply_inventory"),label,()->model.backpackSelected.get()==backpack,
            SceneCommand.of(()->true,()->model.backpackSelected.set(backpack)));
    }
    private static SceneNode workspace(ScenePageContext page,PanelStyle ui,SceneNode content){
        return ui.workspace(content.bind(NodeBinding.value(()->spacing(page),SceneNode::padding)));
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
        return workspace(page,ui,container);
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
            +details(text,row.get().damage,row.get().hasTag,row.get().key)));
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
        SceneNode body=PanelStyle.column().bind(NodeBinding.value(()->spacing(page),SceneNode::gap));
        container.add(SceneScrollArea.create(page,body,new SceneScrollArea.Options().axes(SceneScrollArea.Axes.BOTH)).node());
        ui.text(body,()->model.snapshot.get()!=null&&model.sources.get().isEmpty()?text.text("supply_backpack_empty"):"",true);
        SceneNode grid=PanelStyle.column().bind(NodeBinding.value(()->slotGap(page),SceneNode::gap));body.add(grid);
        // 九列身份固定，极窄窗口沿标准双轴视口滚动；数量在固定格内叠加。
        for(int start=9;start<Materials.MAX_SOURCES;start+=9)slotRow(page,ui,text,model,port,grid,slots,start);
        ui.heading(body,"supply_hotbar");slotRow(page,ui,text,model,port,body,slots,0);
        return workspace(page,ui,container);
    }
    private static void slotRow(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port,
            SceneNode parent,ReadableSignal<Materials.Source[]> slots,int start){
        SceneNode row=PanelStyle.row(0).size(Size.natural(),Size.natural())
            .bind(NodeBinding.value(()->slotGap(page),SceneNode::gap));parent.add(row);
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
        SceneNode holder=PanelStyle.column().own(owner).gap(0)
            .bind(NodeBinding.value(()->slotSize(page),(node,size)->node.size(Size.fixed(size),Size.fixed(size))));
        SceneNode content=SceneLayouts.overlay(),image=SceneLayouts.overlay();content.add(image);
        image.bind(NodeBinding.repeat(()->source.get()==null?Collections.emptyList():Collections.singletonList(source.get()),item->item.key,item->{
            Owner visual=page.scope().child();
            ReadableSignal<MaterialDemand.Row> display=page.domain().computed(visual,()->display(item.get().identity,item.get().damage));
            return SceneLayouts.center(icon(page,port,display)).own(visual);
        }));
        SceneNode badges=PanelStyle.full(PanelStyle.column()).gap(0)
            .bind(NodeBinding.value(()->Math.max(2,PanelStyle.em(page)/4),SceneNode::padding));content.add(badges);
        ui.text(badges,()->source.get()!=null&&source.get().hasTag?"*":"",true).size(Size.natural(),Size.natural());
        badges.add(new SceneNode().size(Size.fill(1),Size.fill(1)));
        SceneNode amount=PanelStyle.row(0);badges.add(amount);
        amount.add(new SceneNode().size(Size.fill(1),Size.natural()));
        ui.text(amount,()->source.get()==null?"":Integer.toString(source.get().available),false).size(Size.natural(),Size.natural());
        ReadableSignal<String> name=()->source.get()==null?text.text("supply_empty_slot",index+1):
            text.text("supply_source_card",index+1,itemName.get(),source.get().available);
        SceneNode action=ui.retainedAction(holder,name,content,()->source.get()!=null,
            SceneCommand.of(()->model.canTransfer()&&source.get()!=null,()->model.fill(source.get())),SceneAppearance.Role.OUTLINE)
            .size(Size.fill(1),Size.fill(1)).padding(0);
        SceneTooltip.attach(page,action,()->{
            Materials.Source item=source.get();
            return SceneTooltip.Content.text(item==null?text.text("supply_empty_slot",index+1):name.get()+"\n"+item.identity+"\n"
                +details(text,item.damage,item.hasTag,item.key));
        });
        return holder;
    }
    private static SceneNode icon(ScenePageContext page,InstancePort port,ReadableSignal<MaterialDemand.Row> display){
        return port.materialIcon(page,display).bind(NodeBinding.value(()->PanelStyle.em(page)*2,(node,size)->node.size(Size.fixed(size),Size.fixed(size))));
    }
    // 页面以注册身份生成轻量名称与基础图标；完整 NBT 与转移标签的精确比较归服务端。
    private static MaterialDemand.Row display(String identity,int damage){return new MaterialDemand.Row(identity,damage,1);}
    private static String details(PanelText text,int damage,boolean hasTag,String key){
        return text.text(hasTag?"supply_tagged":"supply_plain",damage)+(hasTag?" · #"+key.substring(Math.max(0,key.length()-8)):"");
    }
}
