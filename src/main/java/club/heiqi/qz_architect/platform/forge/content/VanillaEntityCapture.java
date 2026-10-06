package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.capture.ContentAssembler;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;

/** 独立实体捕获责任；原版 EntityList 的 Item 来源身份只在此映射到 minecraft:item 正式内容。
 * 首轮未声明骑乘关系能力，Riding 等来源字段原样保留，不标成已经解释的关系。 */
public final class VanillaEntityCapture {
    public interface Capability { boolean interpret(ForgeCaptureSource.EntityCell entity, ContentAssembler assembler) throws IOException; }
    private final ContentRegistry<Capability> registry=new ContentRegistry<>("capture:entity");
    public VanillaEntityCapture() {
        registry.register("Item","qz:vanilla",null,(entity,assembler) -> {
            if (!entity.sourceClass.equals("net.minecraft.entity.item.EntityItem")) return false;
            NBTTagCompound tag=NbtSnapshot.decode(entity.nbt);
            if (!tag.hasKey("Item",10)) return false;
            SemanticValue item=InventoryCapture.item(tag.getCompoundTag("Item"));
            if (item==null) return false;
            // Pos 使用 Entity 的 posY+ySize 编码，保留该原始字段，不把偏移来源误称为已解释的实际点。
            SemanticValue data=SemanticValue.properties(SemanticValue.property("item",item),
                SemanticValue.property("source",source(entity,NbtSnapshot.remaining(entity.nbt,"Item","Rotation","UUIDMost","UUIDLeast"))));
            assembler.entity(entity.source,entity.sequence,entity.x,entity.y,entity.z,entity.yaw,entity.pitch,VanillaContracts.DROPPED_ITEM,data);
            return true;
        });
    }
    public ContentRegistry<Capability> registry() { return registry; }
    public void accept(ForgeCaptureSource.EntityBatch batch, ContentAssembler assembler) throws IOException {
        for (ForgeCaptureSource.EntityCell entity:batch.entities) {
            // 最终以独立快照位置筛选，选区外记录不占用来源UUID集合。
            if (!Double.isFinite(entity.x)||!Double.isFinite(entity.y)||!Double.isFinite(entity.z)
                || entity.x<0||entity.y<0||entity.z<0||entity.x>=batch.sizeX||entity.y>=batch.sizeY||entity.z>=batch.sizeZ) continue;
            Capability capability=registry.find(entity.identity);
            if (capability==null || !capability.interpret(entity,assembler))
                assembler.entity(entity.source,entity.sequence,entity.x,entity.y,entity.z,entity.yaw,entity.pitch,"forge:entity_source",source(entity,entity.nbt));
        }
    }
    private static SemanticValue source(ForgeCaptureSource.EntityCell entity,byte[] nbt) {
        return SemanticValue.properties(SemanticValue.property("platform",SemanticValue.text("forge")),
            SemanticValue.property("game_version",SemanticValue.text("1.7.10")),
            SemanticValue.property("identity",SemanticValue.text(entity.identity)),
            SemanticValue.property("entity_class",SemanticValue.text(entity.sourceClass)),
            SemanticValue.property("data",NbtSnapshot.raw(nbt)));
    }
}
