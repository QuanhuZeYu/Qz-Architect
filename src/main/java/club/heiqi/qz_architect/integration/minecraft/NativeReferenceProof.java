package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import net.minecraft.item.Item;

/** 原生数字引用的本端绑定证明；没有证明的引用只能留在 archive 内容中。 */
public final class NativeReferenceProof {
    private final ContentId type;
    private NativeReferenceProof(ContentId type) { this.type = type; }
    public static NativeReferenceProof none() { return new NativeReferenceProof(null); }
    public static NativeReferenceProof trusted(ContentId type) { return new NativeReferenceProof(Objects.requireNonNull(type, "type")); }
    public static NativeReferenceProof forItem(Item item) {
        Objects.requireNonNull(item, "item");
        return trusted(ContentId.parse(MaterialIdentities.registryName(item)));
    }
    public boolean proves(ContentId candidate) { return type != null && type.equals(candidate); }
    public boolean isNone() { return type == null; }
}
