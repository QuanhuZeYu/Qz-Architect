package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.uilib.ui.host.minecraft.control.MinecraftInventory;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 需求、实例库存和背包同页对照；换轴保留节点与各区滚动状态。 */
final class MaterialWorkspaceView {
    private MaterialWorkspaceView(){}
    private static int spacing(ScenePageContext page){return Math.max(6,PanelStyle.em(page)*3/4);}

    static SceneNode create(ScenePageContext page,PanelStyle ui,PanelText text,MaterialDemandModel demand,MaterialSupplyModel supply,InstancePort port){
        Owner owner=page.scope().child();
        SceneNode container=PanelStyle.full(PanelStyle.column()).own(owner)
            .bind(NodeBinding.value(()->spacing(page),SceneNode::gap));
        MinecraftInventory<Materials.Source> slots=MaterialBackpackView.create(page,text,supply,port,
            ()->Math.max(1,PanelStyle.panelWidth(page)-2*(PanelStyle.shortViewport(page)?6:12)-spacing(page)*2
                -page.theme().get().metrics(club.heiqi.uilib.ui.scene.control.SceneControlMetrics.Kind.SCROLLBAR).scrollbarThickness*2));
        ReadableSignal<Integer> backpackWidth=page.domain().computed(owner,()->slots.width().get()+spacing(page)*2);
        // 800×600 优先对照需求和库存；背包在同页下方。宽度充足时展开为三栏。
        ReadableSignal<Boolean> wide=page.domain().computed(owner,()->PanelStyle.panelWidth(page)>=backpackWidth.get()+PanelStyle.em(page)*40+spacing(page)*2);
        ui.label(container,"supply_hint",true).bind(NodeBinding.value(()->!PanelStyle.shortViewport(page),SceneNode::visible));
        ReadableSignal<Boolean> paired=page.domain().computed(owner,()->PanelStyle.panelWidth(page)>=PanelStyle.em(page)*30+spacing(page)*2);
        SceneNode lists=PanelStyle.full(PanelStyle.row(0))
            .add(workspace(page,ui,MaterialDemandView.create(page,ui,text,demand,port)))
            .add(workspace(page,ui,MaterialSupplyView.inventory(page,ui,text,supply,port)));
        lists.bind(NodeBinding.value(()->spacing(page),SceneNode::gap));
        lists.bind(NodeBinding.value(paired,(node,sideBySide)->node.axis(sideBySide?SceneNode.Axis.ROW:SceneNode.Axis.COLUMN)
            .size(Size.fill(1),wide.get()?Size.fill(1).bounds(PanelStyle.em(page)*12,Integer.MAX_VALUE)
                :Size.fixed(PanelStyle.em(page)*(sideBySide?16:32)))));
        SceneNode backpack=workspace(page,ui,MaterialSupplyView.backpack(page,ui,slots.node()));
        backpack.bind(NodeBinding.value(wide,(node,sideBySide)->node.size(sideBySide?Size.fixed(backpackWidth.get()):Size.fill(1),
            sideBySide?Size.fill(1):Size.fixed(PanelStyle.em(page)*22))));
        SceneNode panes=PanelStyle.row(0).add(lists).add(backpack);
        panes.bind(NodeBinding.value(()->spacing(page),SceneNode::gap));
        panes.bind(NodeBinding.value(wide,(node,sideBySide)->node.axis(sideBySide?SceneNode.Axis.ROW:SceneNode.Axis.COLUMN)
            .size(Size.fill(1),sideBySide?Size.fill(1).bounds(PanelStyle.em(page)*12,Integer.MAX_VALUE):Size.natural())));
        container.add(SceneScrollArea.create(page,panes).node());
        return container;
    }

    private static SceneNode workspace(ScenePageContext page,PanelStyle ui,SceneNode content){
        return ui.workspace(content.bind(NodeBinding.value(()->spacing(page),SceneNode::padding)));
    }
}
