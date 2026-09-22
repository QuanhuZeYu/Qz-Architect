package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import net.minecraft.nbt.NBTTagCompound;

/** 旧回归的数据夹具迁到规范材料值；不向生产保留三字段身份构造器。 */
public final class MaterialTestValues {
    private MaterialTestValues() {}
    public static MaterialIdentity identity(String name,int damage,String tag) {
        if (name.startsWith("item.")) name = name.substring(5);
        if (name.indexOf(':') < 0) name = "minecraft:" + name;
        if (tag == null) return MaterialIdentities.identity(name,damage,null);
        boolean exact = tag.startsWith("stack:");
        NBTTagCompound nbt = MaterialIdentities.parseFingerprint(exact ? tag.substring(6) : tag);
        if (nbt == null) {
            MaterialIdentity base = MaterialIdentities.identity(name,damage,null);
            return new MaterialIdentity(new BlueprintContent(base.getContent().getState(),new ComponentData[] {
                new ComponentData(MaterialIdentities.ROOT_TAG,MaterialIdentities.NBT_SCHEMA,null,
                    tag.getBytes(java.nio.charset.StandardCharsets.UTF_8)) }));
        }
        if (exact) return MaterialIdentities.identity(name,damage,nbt);
        NBTTagCompound root = new NBTTagCompound(); root.setTag(RequiredItemStack.BLOCK_ENTITY_TAG,nbt);
        return MaterialIdentities.identity(name,damage,root);
    }
    public static java.util.Map<MaterialRequirement, Long> requirements(java.util.Map<MaterialIdentity, Long> identities) {
        java.util.Map<MaterialRequirement, Long> result = new java.util.LinkedHashMap<MaterialRequirement, Long>();
        identities.forEach((identity,amount) -> result.put(requirement(identity),amount));
        return result;
    }
    public static java.util.Map<MaterialRequirement, Long> exactRequests(java.util.Map<MaterialIdentity, Long> identities) {
        java.util.Map<MaterialRequirement, Long> result = new java.util.LinkedHashMap<MaterialRequirement, Long>();
        identities.forEach((identity,amount) -> result.put(MaterialRequirement.exact(identity),amount));
        return result;
    }
    public static MaterialRequirement requirement(MaterialIdentity identity) {
        return identity.getContent().getComponent(MaterialIdentities.BLOCK_ENTITY_TAG) != null
            ? MaterialRequirement.matching(identity,MaterialIdentities.BLOCK_ENTITY_TAG)
            : MaterialRequirement.matching(identity);
    }
}
