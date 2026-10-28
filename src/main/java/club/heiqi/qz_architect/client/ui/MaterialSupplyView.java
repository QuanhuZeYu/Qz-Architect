package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.host.minecraft.control.MinecraftInventory;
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
    static SceneNode create(ScenePageContext page,PanelStyle ui,PanelText text,MaterialSupplyModel model,InstancePort port){
        Owner owner=page.scope().child();
        SceneNode container=PanelStyle.full(PanelStyle.column()).own(owner)
            .bind(NodeBinding.value(()->spacing(page),SceneNode::gap));
        MinecraftInventory<Materials.Source> slots=MaterialBackpackView.create(page,text,model,port);
        ReadableSignal<Integer> backpackWidth=page.domain().computed(owner,()->slots.width().get()+spacing(page)*2);
        ReadableSignal<Boolean> wide=page.domain().computed(owner,()->PanelStyle.panelWidth(page)>=backpackWidth.get()+PanelStyle.em(page)*30);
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
        SceneNode inventory=inventory(page,ui,text,model,port),backpack=backpack(page,ui,model,slots.node());
        inventory.bind(NodeBinding.value(()->wide.get()||!model.backpackSelected.get(),SceneNode::visible));
        backpack.bind(NodeBinding.value(()->wide.get()||model.backpackSelected.get(),SceneNode::visible));
        backpack.bind(NodeBinding.value(()->wide.get()?backpackWidth.get():0,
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
        feedback.bind(NodeBinding.value(()->PanelStyle.em(page)*4,(node,height)->node.size(Size.fill(1),Size.fixed(height))));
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
    private static SceneNode backpack(ScenePageContext page,PanelStyle ui,MaterialSupplyModel model,SceneNode slots){
        SceneNode container=PanelStyle.full(PanelStyle.column());ui.heading(container,"supply_backpack");
        ui.label(container,"supply_fill_hint",true);
        SceneNode body=PanelStyle.column().bind(NodeBinding.value(()->spacing(page),SceneNode::gap));
        body.add(slots);
        container.add(SceneScrollArea.create(page,body,new SceneScrollArea.Options().axes(SceneScrollArea.Axes.BOTH)).node());
        return workspace(page,ui,container);
    }
    private static SceneNode icon(ScenePageContext page,InstancePort port,ReadableSignal<MaterialDemand.Row> display){
        return port.materialIcon(page,display).bind(NodeBinding.value(()->PanelStyle.em(page)*2,(node,size)->node.size(Size.fixed(size),Size.fixed(size))));
    }
    // 页面以注册身份生成轻量名称与基础图标；完整 NBT 与转移标签的精确比较归服务端。
    private static MaterialDemand.Row display(String identity,int damage){return new MaterialDemand.Row(identity,damage,1);}
    private static String details(PanelText text,int damage,boolean hasTag,String key){
        return MaterialBackpackView.details(text,damage,hasTag,key);
    }
}
