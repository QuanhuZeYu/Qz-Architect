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

    private MaterialItemView() {}

    /** 每个可见位置最多保留一个来源，随所属节点释放；调用发生在绑定更新阶段。 */
    static final class Image {

        private MaterialDemand.Row material;
        private String problem;
        private ImageSource source;

        ImageSource update(InstancePort port, MaterialDemand.Row material) {
            return update(port, material, "");
        }

        ImageSource update(InstancePort port, MaterialDemand.Row material, String problem) {
            if (source == null || !Objects.equals(this.problem, problem)
                || this.material != material && this.material.compareItem(material) != 0) {
                source = problem.isEmpty() ? port.materialImage(material) : unavailable(material, problem);
            }
            this.material = material;
            this.problem = problem;
            return source;
        }

        void clear() {
            material = null;
            problem = null;
            source = null;
        }
    }

    static String fallbackName(MaterialDemand.Row material, String reason) {
        return material.identity + "（" + reason + "）";
    }

    static String name(InstancePort port, MaterialDemand.Row material, String problem) {
        return problem.isEmpty() ? port.materialName(material) : fallbackName(material, problem);
    }

    static String tooltip(InstancePort port, MaterialDemand.Row material, String problem) {
        return problem.isEmpty() ? port.materialTooltip(material) : fallbackName(material, problem);
    }

    static ImageSource unavailable(MaterialDemand.Row material, String reason) {
        return new UnavailableImage(fallbackName(material, reason));
    }

    private static final class UnavailableImage extends ImageSource {

        UnavailableImage(String reason) {
            super(Kind.INVALID, reason, null, null);
        }
    }

    static SceneNode create(ScenePageContext page, InstancePort port, ReadableSignal<MaterialDemand.Row> material) {
        return create(page, port, material, () -> "");
    }

    static SceneNode create(ScenePageContext page, InstancePort port, ReadableSignal<MaterialDemand.Row> material,
        ReadableSignal<String> problem) {
        Image image = new Image();
        Signal<ImageSource> source = page.domain()
            .signal(image.update(port, material.get(), problem.get()));
        SceneNode icon = SceneImage.create(
            page,
            port.images(),
            source,
            () -> ImageOptions.defaults()
                .size(Size.fill(1), Size.fill(1))
                .tooltip(true)
                .alt(name(port, material.get(), problem.get())));
        // 物品视觉限于图标槽；祖先滚动裁剪与槽相交为空时，宿主不会再委托原版物品渲染。
        SceneNode node = SceneLayouts.overlay()
            .clip(true)
            .add(icon)
            .own(image::clear)
            .bind(
                NodeBinding.value(
                    () -> image.update(port, material.get(), problem.get()),
                    (target, value) -> source.set(value)));
        return node;
    }
}
