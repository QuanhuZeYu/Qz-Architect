package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;

import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.capture.ContentAssembler;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;

/**
 * 实体捕获经独立扩展入口接入；此适配器将 EntityList 的 Item 映射为 minecraft:item 内容。
 * 骑乘关系留在 Riding 等来源字段中原样保存。
 */
public final class VanillaEntityCapture {

    public interface Capability {

        boolean interpret(ForgeCaptureSource.EntityCell entity, ContentAssembler assembler) throws IOException;
    }

    private final ContentRegistry<Capability> registry = new ContentRegistry<>("capture:entity");

    public VanillaEntityCapture() {
        ForgePlaceableEntityInput.install(this);
        ForgeVehicleInput.install(this);
        registry.register(club.heiqi.qz_architect.platform.forge.construction.ForgeEtFuturumBoatHost.BOAT_ID, "qz:etfuturum_boat", null, new ForgeEtFuturumBoatInput());
        registry.register("Item", "qz:vanilla", null, (entity, assembler) -> {
            if (!entity.sourceClass.equals("net.minecraft.entity.item.EntityItem")) return false;
            NBTTagCompound tag = NbtSnapshot.decode(entity.nbt);
            if (!tag.hasKey("Item", 10)) return false;
            SemanticValue item = InventoryCapture.item(tag.getCompoundTag("Item"));
            if (item == null) return false;
            // Pos 使用 Entity 的 posY+ySize 编码并原样保留；实际点采用宿主独立采集的位置。
            SemanticValue data = SemanticValue.properties(
                SemanticValue.property("item", item),
                SemanticValue.property("properties", ForgeSemanticNbt.project(tag)),
                SemanticValue.property(
                    "pose",
                    club.heiqi.qz_architect.core.space.EntityPose
                        .from(entity.x, entity.y, entity.z, entity.yaw, entity.pitch)),
                SemanticValue.property("source", source(entity, entity.nbt)));
            assembler.entity(
                entity.source,
                entity.sequence,
                entity.x,
                entity.y,
                entity.z,
                entity.yaw,
                entity.pitch,
                VanillaContracts.DROPPED_ITEM,
                data);
            return true;
        });
    }

    public ContentRegistry<Capability> registry() {
        return registry;
    }

    public void accept(ForgeCaptureSource.EntityBatch batch, ContentAssembler assembler) throws IOException {
        for (ForgeCaptureSource.EntityCell entity : batch.entities) {
            // 按独立快照位置完成选区筛选，通过后登记来源 UUID 去重。
            if (!Double.isFinite(entity.x) || !Double.isFinite(entity.y)
                || !Double.isFinite(entity.z)
                || entity.x < 0
                || entity.y < 0
                || entity.z < 0
                || entity.x >= batch.sizeX
                || entity.y >= batch.sizeY
                || entity.z >= batch.sizeZ) continue;
            Capability capability = registry.find(entity.identity);
            if (capability == null || !capability.interpret(entity, assembler)) assembler.entity(
                entity.source,
                entity.sequence,
                entity.x,
                entity.y,
                entity.z,
                entity.yaw,
                entity.pitch,
                "qz:entity",
                SemanticValue.properties(
                    SemanticValue.property("identity", SemanticValue.text(entity.identity)),
                    SemanticValue.property("properties", ForgeSemanticNbt.project(NbtSnapshot.decode(entity.nbt))),
                    SemanticValue.property(
                        "pose",
                        club.heiqi.qz_architect.core.space.EntityPose
                            .from(entity.x, entity.y, entity.z, entity.yaw, entity.pitch)),
                    SemanticValue.property("semantic_gap", SemanticValue.text("该实体扩展尚未声明行为与宿主输出能力")),
                    SemanticValue.property("source", source(entity, entity.nbt))));
        }
    }

    static SemanticValue source(ForgeCaptureSource.EntityCell entity, byte[] nbt) {
        return SemanticValue.properties(
            SemanticValue.property("platform", SemanticValue.text("forge")),
            SemanticValue.property("game_version", SemanticValue.text("1.7.10")),
            SemanticValue.property("identity", SemanticValue.text(entity.identity)),
            SemanticValue.property("entity_class", SemanticValue.text(entity.sourceClass)),
            SemanticValue.property("data", NbtSnapshot.raw(nbt)));
    }
}
