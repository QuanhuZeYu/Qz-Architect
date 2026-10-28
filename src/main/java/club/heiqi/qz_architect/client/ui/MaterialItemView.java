package club.heiqi.qz_architect.client.ui;

import java.util.Objects;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.image.ImageSource;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 材料读数与物品视觉分离：回执更新数量不替换图像来源，资源重载由图片服务统一处理。 */
final class MaterialItemView {
    private MaterialItemView(){}

    /** 每个可见位置最多保留一个来源，随所属节点释放；调用发生在绑定更新阶段。 */
    static final class Image {
        private String identity;
        private int damage;
        private ImageSource source;
        ImageSource update(InstancePort port,String identity,int damage){
            if(source==null||!Objects.equals(this.identity,identity)||this.damage!=damage){
                source=port.materialImage(new MaterialDemand.Row(identity,damage,1));
                this.identity=identity;this.damage=damage;
            }
            return source;
        }
        void clear(){identity=null;source=null;}
    }

    static SceneNode create(ScenePageContext page,InstancePort port,ReadableSignal<MaterialDemand.Row> material){
        Image image=new Image();
        MaterialDemand.Row initial=material.get();
        Signal<ImageSource> source=page.domain().signal(image.update(port,initial.identity,initial.damage));
        SceneNode icon=SceneImage.create(page,port.images(),source,
            ()->ImageOptions.defaults().size(Size.fill(1),Size.fill(1)).tooltip(true).alt(port.materialName(material.get())));
        // 物品视觉限于图标槽；祖先滚动裁剪与槽相交为空时，宿主不会再委托原版物品渲染。
        return SceneLayouts.overlay().clip(true).add(icon).own(image::clear)
            .bind(NodeBinding.value(material,(node,value)->source.set(image.update(port,value.identity,value.damage))));
    }
}
