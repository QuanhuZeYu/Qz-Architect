package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.uilib.ui.host.minecraft.control.MinecraftInventory;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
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
        MinecraftInventory<Materials.Source> slots=MaterialBackpackView.create(page,text,supply,port);
        ReadableSignal<Integer> backpackWidth=page.domain().computed(owner,()->slots.width().get()+spacing(page)*2);
        // 两个材料列表各保留文字空间，另外预留外壳与页签内边距；背包宽度由宿主组件提供。
        ReadableSignal<Boolean> wide=page.domain().computed(owner,()->PanelStyle.panelWidth(page)>=backpackWidth.get()+PanelStyle.em(page)*52+spacing(page)*2);
        SceneNode heading=PanelStyle.column();ui.label(heading,"supply_hint",true);
        SceneNode refresh=PanelStyle.column().size(Size.natural(),Size.natural());
        SceneNode refreshLabel=PanelStyle.column().size(Size.natural(),Size.natural());ui.label(refreshLabel,"refresh",false);
        ui.retainedAction(refresh,()->text.text("refresh"),refreshLabel,supply::available,
            SceneCommand.of(supply::canRead,supply::refresh),SceneAppearance.Role.OUTLINE);
        container.add(SceneLayouts.split(heading,refresh,()->new SceneLayouts.SplitOptions(PanelStyle.em(page)*24,spacing(page))));
        SceneNode panes=PanelStyle.row(0).add(workspace(page,ui,MaterialDemandView.create(page,ui,text,demand,port),wide,()->0))
            .add(workspace(page,ui,MaterialSupplyView.inventory(page,ui,text,supply,port),wide,()->0))
            .add(workspace(page,ui,MaterialSupplyView.backpack(page,ui,slots.node()),wide,backpackWidth));
        panes.bind(NodeBinding.value(()->spacing(page),SceneNode::gap));
        panes.bind(NodeBinding.value(wide,(node,sideBySide)->node.axis(sideBySide?SceneNode.Axis.ROW:SceneNode.Axis.COLUMN)
            .size(Size.fill(1),sideBySide?Size.fill(1).bounds(PanelStyle.em(page)*20,Integer.MAX_VALUE):Size.natural())));
        container.add(SceneScrollArea.create(page,panes).node());
        return container;
    }

    private static SceneNode workspace(ScenePageContext page,PanelStyle ui,SceneNode content,ReadableSignal<Boolean> wide,ReadableSignal<Integer> preferredWidth){
        return ui.workspace(content.bind(NodeBinding.value(()->spacing(page),SceneNode::padding)))
            .bind(NodeBinding.value(wide,(node,sideBySide)->{
                int width=preferredWidth.get(),em=PanelStyle.em(page);
                // 窄窗保留可操作的独立视口，外层滚动负责访问同页其余区域。
                node.size(sideBySide&&width>0?Size.fixed(width):Size.fill(1),
                    sideBySide?Size.fill(1).bounds(em*20,Integer.MAX_VALUE):Size.fixed(em*24));
            }));
    }
}
