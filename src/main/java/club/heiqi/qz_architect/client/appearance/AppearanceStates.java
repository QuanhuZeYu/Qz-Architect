package club.heiqi.qz_architect.client.appearance;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 按正式合同或完整来源身份匹配状态能力；未知身份返回空，由上层显示占位。 */
final class AppearanceStates {

    interface Capability {

        BlockAccess.State resolve(ContentRecord record);
    }

    private static final ContentRegistry<Capability> REGISTRY = new ContentRegistry<>("appearance-state");

    private AppearanceStates() {}

    static ContentRegistry<Capability> registry() {
        return REGISTRY;
    }

    static long revision() {
        return REGISTRY.revision();
    }

    static BlockAccess.State resolve(ContentRecord record) {
        return resolve(club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.snapshot(), record);
    }

    static BlockAccess.State resolve(club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content,
        ContentRecord record) {
        if (record == null) return null;
        if (content.supports(record)) return common(content, record);
        String identity = record.contract;
        if ("forge:block_source".equals(record.contract)) {
            SemanticValue name = AppearanceSnapshots.field(record.value, "identity");
            if (name == null || name.type != SemanticValue.Type.TEXT) return null;
            identity = name.text();
        }
        Capability capability = REGISTRY.find(identity);
        return capability == null ? null : capability.resolve(record);
    }

    static BlockAccess.State common(club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content,
        ContentRecord record) {
        try {
            String identity = content.installationIdentity(record);
            int metadata = content.metadata(record);
            if (identity == null || metadata < 0) return null;
            net.minecraft.block.Block block = net.minecraft.block.Block.getBlockFromName(identity);
            return block == null || !identity.equals(net.minecraft.block.Block.blockRegistry.getNameForObject(block))
                ? null
                : new BlockAccess.State(block, metadata);
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException("共同外观状态解释失败", error);
        }
    }
}
