package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;

import club.heiqi.qz_architect.content.vanilla.VanillaBlockState;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.ContentAssembler;
import club.heiqi.qz_architect.core.capture.SnapshotBatch;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;

/** 原版内容经统一捕获扩展入口接入，来源 metadata 由此适配器解释为核心语义。 */
public final class VanillaCaptureAdapter implements CaptureJob.Interpreter {

    public interface Capability {

        RecordRef interpret(ForgeCaptureSource.Cell cell, ContentAssembler assembler) throws IOException;
    }

    private final ContentRegistry<Capability> registry = new ContentRegistry<>("capture:block");
    private final VanillaEntityCapture entities = new VanillaEntityCapture();

    public VanillaCaptureAdapter() {
        for (String identity : club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.identities()
            .keySet()) {
            Capability capability = identity.equals(VanillaContracts.BED) ? this::bed
                : identity.equals(VanillaContracts.CHEST) || identity.equals("minecraft:trapped_chest") ? this::chest
                    : this::block;
            registry.register(identity, "qz:vanilla", null, capability);
        }
    }

    private RecordRef block(ForgeCaptureSource.Cell cell, ContentAssembler assembler) throws IOException {
        SemanticValue state = ForgeSourceInput.capture(cell);
        RecordRef ref = assembler.content(ForgeSourceInput.contract(cell), state);
        remaining(cell, assembler, cell.nbt);
        return ref;
    }

    private RecordRef chest(ForgeCaptureSource.Cell cell, ContentAssembler assembler) throws IOException {
        SemanticValue state = ForgeSourceInput.capture(cell);
        RecordRef ref = assembler.content(ForgeSourceInput.contract(cell), state);
        SemanticValue inventory = InventoryCapture.chest(cell.nbt);
        if (inventory != null) assembler.attachment(cell.x, cell.y, cell.z, VanillaContracts.INVENTORY, inventory);
        remaining(cell, assembler, inventory == null ? cell.nbt : NbtSnapshot.remaining(cell.nbt, "Items"));
        return ref;
    }

    private RecordRef bed(ForgeCaptureSource.Cell cell, ContentAssembler assembler) throws IOException {
        SemanticValue state = ForgeSourceInput.capture(cell);
        String role = VanillaBlockState.text(state, "role");
        boolean head = VanillaContracts.HEAD.equals(role);
        VanillaBlockState.Facing facing = VanillaBlockState.Facing.read(VanillaBlockState.text(state, "facing"));
        RecordRef content = assembler.content(VanillaContracts.BED, state);
        // 组合按已解释方向关联实际格位；选区外床尾参与 key，组成成员取自实际捕获格位。
        long footX = cell.x - (head ? facing.x : 0), footZ = cell.z - (head ? facing.z : 0);
        String key = footX + "," + cell.y + "," + footZ + ":" + facing.value;
        RecordRef group = assembler.compositePart(VanillaContracts.BED, key, 2, cell.x, cell.y, cell.z, role, content);
        remaining(cell, assembler, cell.nbt);
        return group;
    }

    public ContentRegistry<Capability> registry() {
        return registry;
    }

    /** 来源身份和数据格式始终明确；已解释字段可由专用适配从独立副本剥离。 */
    public static SemanticValue source(ForgeCaptureSource.Cell cell, byte[] nbt) {
        java.util.ArrayList<SemanticValue.Property> properties = new java.util.ArrayList<>();
        properties.add(SemanticValue.property("platform", SemanticValue.text("forge")));
        properties.add(SemanticValue.property("game_version", SemanticValue.text("1.7.10")));
        properties.add(SemanticValue.property("mod_version", SemanticValue.text(cell.modVersion)));
        properties.add(SemanticValue.property("identity", SemanticValue.text(cell.identity)));
        properties.add(SemanticValue.property("metadata", SemanticValue.intValue(cell.metadata)));
        if (nbt != null) properties.add(SemanticValue.property("data", NbtSnapshot.raw(nbt)));
        return SemanticValue.properties(properties.toArray(new SemanticValue.Property[0]));
    }

    public static void remaining(ForgeCaptureSource.Cell cell, ContentAssembler assembler, byte[] nbt)
        throws IOException {
        if (nbt != null) assembler.attachment(cell.x, cell.y, cell.z, "forge:block_source", source(cell, nbt));
    }

    @Override
    public void accept(SnapshotBatch snapshot, ContentAssembler assembler) throws IOException {
        if (snapshot instanceof ForgeCaptureSource.UnitBatch) {
            for (ForgeCaptureSource.Batch part : ((ForgeCaptureSource.UnitBatch) snapshot).parts)
                accept(part, assembler);
            return;
        }
        if (snapshot instanceof ForgeCaptureSource.EntityBatch) {
            entities.accept((ForgeCaptureSource.EntityBatch) snapshot, assembler);
            return;
        }
        ForgeCaptureSource.Batch batch = (ForgeCaptureSource.Batch) snapshot;
        RecordRef[] refs = new RecordRef[batch.count];
        for (int i = 0; i < refs.length; i++) {
            ForgeCaptureSource.Cell cell = batch.cell(i);
            Capability capability = registry.find(cell.identity);
            RecordRef ref = capability == null ? null : capability.interpret(cell, assembler);
            if (ref == null) ref = assembler.content(ForgeSourceInput.contract(cell), ForgeSourceInput.capture(cell));
            {
                // 语义解释服务生存与展示；创造复原使用独立保留的完整现场资料，材料语义按自身职责消费。
                assembler.attachment(cell.x, cell.y, cell.z, "forge:creative_block_source", source(cell, cell.nbt));
            }
            refs[i] = ref;
        }
        assembler.pagePart(batch.pageX, batch.pageY, batch.pageZ, batch.offset, batch.pageCells, refs);
    }
}
