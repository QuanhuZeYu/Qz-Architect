package club.heiqi.qz_architect.platform.forge.content;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.item.Item;

import club.heiqi.qz_architect.content.vanilla.VanillaMaterialSemantics;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 宿主只核对物品可用性；业务成本唯一来自正式内容规则。 */
public final class VanillaMaterialItems {

    private VanillaMaterialItems() {}

    public static final class Installation {

        public final List<Material> materials, returned;
        public final boolean dependent;
        public final String problem;

        Installation(List<Material> materials, List<Material> returned, boolean dependent, String problem) {
            this.materials = Collections.unmodifiableList(new ArrayList<>(materials));
            this.returned = Collections.unmodifiableList(new ArrayList<>(returned));
            this.dependent = dependent;
            this.problem = problem;
        }
    }

    public static Installation installation(String identity, int metadata) {
        SemanticValue state = ForgeVanillaStateCodec.decodeSpatial(identity, metadata);
        if (state == null)
            return new Installation(Collections.emptyList(), Collections.emptyList(), false, "宿主来源状态不可映射");
        VanillaMaterialSemantics.Requirements value = VanillaMaterialSemantics.resolve(identity, state);
        return checked(value.materials, value.returned, value.dependent, value.problem);
    }

    static Installation checked(List<Material> materials, List<Material> returned, boolean dependent) {
        return checked(materials, returned, dependent, "");
    }

    private static Installation checked(List<Material> materials, List<Material> returned, boolean dependent,
        String problem) {
        for (Material material : materials) if (!registered(material.identity))
            return new Installation(materials, returned, dependent, "安装物品尚未注册：" + material.identity);
        for (Material material : returned) if (!registered(material.identity))
            return new Installation(materials, returned, dependent, "安装产物尚未注册：" + material.identity);
        return new Installation(materials, returned, dependent, problem);
    }

    static boolean registered(String identity) {
        Object item = Item.itemRegistry.getObject(identity);
        return item instanceof Item && identity.equals(Item.itemRegistry.getNameForObject(item));
    }

    static void add(List<Material> target, String identity, int damage, long count) {
        target.add(new Material(identity, damage, count));
    }
}
