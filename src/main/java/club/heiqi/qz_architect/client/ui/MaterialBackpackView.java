package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.ui.host.minecraft.control.MinecraftInventory;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 只解释服务端材料快照；背包排版、覆盖层和槽位交互由 Minecraft 宿主组件维护。 */
final class MaterialBackpackView {

    private MaterialBackpackView() {}

    static MinecraftInventory<Materials.Source> create(ScenePageContext page, PanelText text, MaterialSupplyModel model,
        InstancePort port, ReadableSignal<Integer> availableWidth, ReadableSignal<String> selectedKey) {
        MaterialItemView.Image[] images = new MaterialItemView.Image[MinecraftInventory.SLOT_COUNT];
        for (int i = 0; i < images.length; i++) images[i] = new MaterialItemView.Image();
        Signal<List<MinecraftInventory.Slot<Materials.Source>>> slots = page.domain()
            .signal(Collections.emptyList());
        MinecraftInventory<Materials.Source> inventory = MinecraftInventory.create(
            page,
            port.images(),
            slots,
            () -> options(page, text, availableWidth.get()),
            page.theme(),
            model::canTransfer,
            model::fill);
        inventory.node()
            .bind(NodeBinding.value(() -> new Snapshot(model.sources.get(), selectedKey.get()), (node, snapshot) -> {
                List<Materials.Source> values = snapshot.sources;
                List<MinecraftInventory.Slot<Materials.Source>> next = new ArrayList<>();
                boolean[] occupied = new boolean[images.length];
                for (Materials.Source item : values) {
                    occupied[item.slot] = true;
                    MaterialDemand.Row material = item.material();
                    String problem = item.displayProblem();
                    String itemName = MaterialItemView.name(port, material, problem);
                    next.add(
                        new MinecraftInventory.Slot<>(
                            item.slot,
                            item,
                            images[item.slot].update(port, material, problem),
                            item.available,
                            text.text("supply_source_card", item.slot + 1, itemName, item.available),
                            MaterialItemView.tooltip(port, material, problem) + "\n"
                                + item.identity
                                + "\n"
                                + details(text, item.damage, item.hasTag, item.key)
                                + (item.key.equals(snapshot.selected) ? "\n" + text.text("preparation_match") : ""),
                            (item.key.equals(snapshot.selected) ? "✓" : "") + (item.hasTag ? "*" : "")));
                }
                for (int i = 0; i < images.length; i++) if (!occupied[i]) images[i].clear();
                slots.set(Collections.unmodifiableList(next));
            }))
            .own(() -> { for (MaterialItemView.Image image : images) image.clear(); });
        return inventory;
    }

    private static final class Snapshot {

        final List<Materials.Source> sources;
        final String selected;

        Snapshot(List<Materials.Source> sources, String selected) {
            this.sources = sources;
            this.selected = selected;
        }
    }

    private static MinecraftInventory.Options options(ScenePageContext page, PanelText text, int availableWidth) {
        float em = page.theme()
            .get().textStyle.logicalEm;
        int gap = Math.round(em / 3), side = Math.max(
            Math.round(em * 2.5f),
            Math.min(
                Math.round(em * 3.5f),
                (availableWidth - gap * (MinecraftInventory.COLUMNS - 1)) / MinecraftInventory.COLUMNS));
        // 大字号优先让九列在可用宽度内完整呈现；更窄时沿现有双轴视口显露。
        return MinecraftInventory.Options.defaults()
            .sizing(side / em, Math.min(2, side / em), 1f / 3, .75f)
            .labels(text.text("supply_hotbar"), index -> text.text("supply_empty_slot", index + 1));
    }

    static String details(PanelText text, int damage, boolean hasTag, String key) {
        return text.text(hasTag ? "supply_tagged" : "supply_plain", damage)
            + (hasTag ? " · #" + key.substring(Math.max(0, key.length() - 8)) : "");
    }
}
