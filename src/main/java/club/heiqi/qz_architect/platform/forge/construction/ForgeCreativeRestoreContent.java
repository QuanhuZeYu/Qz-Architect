package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;

import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryCodec;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;

/** 收集正式内容和来源备份；正式语义由共同核心解释，来源仅提供尚未覆盖的宿主字段。 */
final class ForgeCreativeRestoreContent {

    static final class Cell {

        final String identity, implementation;
        final int metadata;
        final NBTTagCompound tag;
        final ContentRecord semantic, sourceContext;
        final SemanticValue inventory;

        Cell(String identity, int metadata, NBTTagCompound tag) {
            this(identity, metadata, tag, "");
        }

        Cell(String identity, int metadata, NBTTagCompound tag, String implementation) {
            this(identity, metadata, tag, implementation, null, null, null);
        }

        Cell(String identity, int metadata, NBTTagCompound tag, String implementation, ContentRecord semantic,
            ContentRecord sourceContext, SemanticValue inventory) {
            this.identity = identity;
            this.metadata = metadata;
            this.tag = tag;
            this.implementation = java.util.Objects.requireNonNull(implementation);
            this.semantic = semantic;
            this.sourceContext = sourceContext;
            this.inventory = inventory;
        }
    }

    private ForgeCreativeRestoreContent() {}

    static SemanticValue field(SemanticValue value, String key) throws IOException {
        if (value == null || value.type != SemanticValue.Type.PROPERTIES) throw new IOException("恢复资料需要属性结构：" + key);
        SemanticValue result = value.propertyValues()
            .get(key);
        if (result == null) throw new IOException("恢复资料缺字段：" + key);
        return result;
    }

    static SemanticValue optional(SemanticValue value, String key) {
        return value != null && value.type == SemanticValue.Type.PROPERTIES ? value.propertyValues()
            .get(key) : null;
    }

    static String text(SemanticValue value, String key) throws IOException {
        SemanticValue result = field(value, key);
        if (result.type != SemanticValue.Type.TEXT) throw new IOException("恢复文本类型错误：" + key);
        return result.text();
    }

    static long number(SemanticValue value, String key, SemanticValue.Type type) throws IOException {
        SemanticValue result = field(value, key);
        if (result.type != type) throw new IOException("恢复数值类型错误：" + key);
        return result.bits();
    }

    static NBTTagCompound raw(SemanticValue value) throws IOException {
        if (!NbtSnapshot.DATA_TYPE.equals(text(value, "data_type"))
            || !NbtSnapshot.ENCODING.equals(text(value, "encoding"))) throw new IOException("未知来源NBT编码");
        SemanticValue bytes = field(value, "raw");
        if (bytes.type != SemanticValue.Type.BYTES) throw new IOException("来源NBT缺少字节");
        return NbtSnapshot.decode(bytes.bytes());
    }

    private static void platform(SemanticValue value) throws IOException {
        if (!"forge".equals(text(value, "platform")) || !"1.7.10".equals(text(value, "game_version")))
            throw new IOException("未知来源平台或游戏版本");
    }

    private static Cell source(SemanticValue value) throws IOException {
        platform(value);
        int metadata = Math.toIntExact(number(value, "metadata", SemanticValue.Type.INT));
        SemanticValue data = optional(value, "data");
        return new Cell(text(value, "identity"), metadata, data == null ? null : raw(data));
    }

    static final class Attachments {

        // 每个位置保留完整来源、剩余来源和库存三类引用，附件工作集大小固定。
        private final SemanticValue[] annex = new SemanticValue[3];
        private String unknown;
        private long unknownCount;

        void accept(ContentRecord record) throws IOException {
            int slot;
            if (record.contract.equals("forge:creative_block_source")) slot = 0;
            else if (record.contract.equals("forge:block_source")) slot = 1;
            else if (record.contract.equals(VanillaContracts.INVENTORY)) slot = 2;
            else {
                if (unknown == null) unknown = record.contract;
                unknownCount = Math.incrementExact(unknownCount);
                return;
            }
            if (annex[slot] != null) throw new IOException("重复来源或库存附加资料");
            annex[slot] = field(record.value, "data");
        }

        String problem() {
            return unknown == null ? null
                : "附加内容尚无恢复能力 contract=" + unknown + "，记录数=" + unknownCount + "；主体继续恢复";
        }
    }

    static Cell cell(ContentReader reader, long x, long y, long z, ContentRecord body) throws IOException {
        Attachments attachments = new Attachments();
        reader.readAttachments(x, y, z, attachments::accept);
        return cell(reader, x, y, z, body, attachments);
    }

    static Cell cell(ContentReader reader, long x, long y, long z, ContentRecord body, Attachments attachments)
        throws IOException {
        if (body.ref.partition.equals(ContentRecord.COMPOSITE)) {
            club.heiqi.qz_architect.core.construction.ConstructionData.Target position = new club.heiqi.qz_architect.core.construction.ConstructionData.Target(
                x,
                y,
                z,
                body.ref);
            body = club.heiqi.qz_architect.core.construction.ConstructionTargets
                .resolve(reader, position, body).content;
        }
        SemanticValue[] annex = attachments.annex;
        SemanticValue backup = annex[0] != null ? annex[0]
            : body.ref.partition.equals(ContentRecord.SOURCE) ? body.value : annex[1];
        Cell saved = backup == null ? null : source(backup);
        ContentRecord context = backup == null ? null
            : new ContentRecord(
                new club.heiqi.qz_architect.core.content.RecordRef(ContentRecord.SOURCE, 0),
                "forge:block_source",
                backup);
        NBTTagCompound tag = saved == null ? null : saved.tag;
        return new Cell(
            saved == null ? body.contract : saved.identity,
            saved == null ? 0 : saved.metadata,
            tag,
            "",
            body,
            context,
            annex[2]);
    }

    static NBTTagCompound item(SemanticValue value) throws IOException {
        return ForgeInventoryCodec.itemTag(value);
    }

    static NBTTagCompound entity(ContentRecord record, club.heiqi.qz_architect.core.space.SpatialTransform transform)
        throws IOException {
        if (!record.ref.partition.equals(ContentRecord.ENTITY)) throw new IOException("实体来源分区错误");
        SemanticValue data = field(record.value, "data");
        SemanticValue saved = record.contract.equals("forge:entity_source") ? data : optional(data, "source");
        NBTTagCompound source = saved == null ? null : raw(field(saved, "data"));
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent host = club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent
            .snapshot();
        club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation target = host.semantics()
            .interpret(record, transform);
        try {
            return host.encodeEntity(target, source);
        } catch (club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap missing) {
            throw new club.heiqi.qz_architect.core.construction.CreativeRestoreJob.CapabilityGap(
                missing.getMessage(),
                missing);
        }
    }
}
