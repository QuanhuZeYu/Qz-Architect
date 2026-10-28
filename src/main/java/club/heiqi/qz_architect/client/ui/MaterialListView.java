package club.heiqi.qz_architect.client.ui;

import java.util.List;
import java.util.function.Function;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneScrollbar;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 材料行按可见范围准备，离屏行释放图片与绑定；数据页和操作资格仍归模型。 */
final class MaterialListView {
    private MaterialListView(){}
    static <T,K> SceneNode create(ScenePageContext page,ReadableSignal<List<T>> items,Function<T,K> key,Function<ReadableSignal<T>,SceneNode> row){
        SceneVirtualList<T,K> list=SceneVirtualList.create(page,items,key,row,
            ()->new SceneVirtualList.Options().estimatedRowHeight(PanelStyle.em(page)*5).overscan(PanelStyle.em(page)*3));
        return PanelStyle.full(PanelStyle.row(0)).add(list.node()).add(SceneScrollbar.create(page,list.node()));
    }
}
