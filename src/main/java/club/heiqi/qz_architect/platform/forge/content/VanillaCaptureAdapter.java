package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.SnapshotBatch;
import club.heiqi.qz_architect.core.capture.ContentAssembler;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;

/** 原版也经同一注册入口。来源 metadata 不泄漏到正式语义。 */
public final class VanillaCaptureAdapter implements CaptureJob.Interpreter {
    public interface Capability { RecordRef interpret(ForgeCaptureSource.Cell cell, ContentAssembler assembler) throws IOException; }
    private final ContentRegistry<Capability> registry = new ContentRegistry<>();
    public VanillaCaptureAdapter() {
        for (String identity : VanillaContracts.FULL_BLOCKS)
            registry.register(identity, "qz:vanilla", null, (cell, assembler) -> {
                if (cell.metadata != 0 || cell.nbt != null) return null;
                return assembler.content(cell.identity, SemanticValue.properties());
            });
    }
    public ContentRegistry<Capability> registry() { return registry; }
    @Override public void accept(SnapshotBatch snapshot, ContentAssembler assembler) throws IOException {
        ForgeCaptureSource.Batch batch = (ForgeCaptureSource.Batch) snapshot;
        RecordRef[] refs = new RecordRef[batch.cells.length];
        for (int i = 0; i < refs.length; i++) {
            ForgeCaptureSource.Cell cell = batch.cells[i]; Capability capability = registry.find(cell.identity);
            RecordRef ref = capability == null ? null : capability.interpret(cell, assembler);
            if (ref == null) {
                SemanticValue.Property[] properties = cell.nbt == null ? new SemanticValue.Property[] {
                    SemanticValue.property("platform", SemanticValue.text("forge")),
                    SemanticValue.property("game_version", SemanticValue.text("1.7.10")),
                    SemanticValue.property("mod_version", SemanticValue.text(cell.modVersion)),
                    SemanticValue.property("identity", SemanticValue.text(cell.identity)),
                    SemanticValue.property("metadata", SemanticValue.intValue(cell.metadata))
                } : new SemanticValue.Property[] {
                    SemanticValue.property("platform", SemanticValue.text("forge")),
                    SemanticValue.property("game_version", SemanticValue.text("1.7.10")),
                    SemanticValue.property("mod_version", SemanticValue.text(cell.modVersion)),
                    SemanticValue.property("identity", SemanticValue.text(cell.identity)),
                    SemanticValue.property("metadata", SemanticValue.intValue(cell.metadata)),
                    SemanticValue.property("data_type", SemanticValue.text("minecraft:nbt")),
                    SemanticValue.property("raw", SemanticValue.bytes(cell.nbt))
                };
                ref = assembler.source("forge:block_source", SemanticValue.properties(properties));
            }
            refs[i] = ref;
        }
        assembler.page(batch.pageX, batch.pageY, batch.pageZ, refs);
    }
}
