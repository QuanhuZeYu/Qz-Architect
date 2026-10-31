package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;

import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryCodec;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 创造复原消费共同核心的目标语义；来源只补充宿主未知字段，编码缺口独立反馈。 */
final class ForgeSemanticRestore {

    private final ForgeBlockContent host = ForgeBlockContent.snapshot();

    ForgeCreativeRestoreContent.Cell transform(BodyReader reader, long x, long y, long z, ContentRecord outer,
        ForgeCreativeRestoreContent.Cell source, SpatialTransform transform, long workspaceLimit) throws IOException {
        if (source.semantic == null) throw new IllegalStateException("创造格位缺少正式内容上下文 @ " + x + "," + y + "," + z);
        Interpretation target = host.semantics()
            .interpret(source.semantic, source.sourceContext, transform);
        if (target.state == null || !target.semanticComplete)
            throw gap(source.semantic, x, y, z, target.problem == null ? "蓝图语义资料不完整" : target.problem);
        String identity = host.installationIdentity(target);
        int metadata = host.encode(target);
        if (identity == null || metadata < 0) throw gap(source.semantic, x, y, z, "当前宿主不能编码目标语义姿态");
        // 身份编辑后，旧类型的私有字段与 TE 类型不能污染新类型。
        NBTTagCompound base = identity.equals(source.identity) ? source.tag : null;
        NBTTagCompound tag;
        try {
            tag = host.encodeTag(target, base, transform, x, y, z);
            if (source.inventory != null) {
                if (tag == null) throw gap(source.semantic, x, y, z, "宿主未提供正式库存的方块实体编码");
                tag.setTag("Items", ForgeInventoryCodec.write(source.inventory, "Slot", false));
            }
        } catch (ForgeBlockContent.HostEncodingGap missing) {
            throw gap(source.semantic, x, y, z, missing.getMessage());
        }
        return new ForgeCreativeRestoreContent.Cell(
            identity,
            metadata,
            tag,
            source.implementation,
            source.semantic,
            source.sourceContext,
            source.inventory);
    }

    private static CreativeRestoreJob.CapabilityGap gap(ContentRecord content, long x, long y, long z, String reason) {
        return new CreativeRestoreJob.CapabilityGap(
            reason + " contract=" + content.contract + " @ " + x + "," + y + "," + z);
    }
}
