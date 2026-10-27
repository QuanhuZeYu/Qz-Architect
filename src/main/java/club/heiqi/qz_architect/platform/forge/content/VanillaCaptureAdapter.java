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

/** 原版也经正式捕获责任入口；映射由此专用适配负责，不把来源 metadata 交给核心猜。 */
public final class VanillaCaptureAdapter implements CaptureJob.Interpreter {
    public interface Capability { RecordRef interpret(ForgeCaptureSource.Cell cell, ContentAssembler assembler) throws IOException; }
    private final ContentRegistry<Capability> registry = new ContentRegistry<>("capture:block");
    private final VanillaEntityCapture entities = new VanillaEntityCapture();
    private static final String[] STAIR_FACING = { "east", "west", "south", "north" };
    private static final String[] BED_FACING = { "south", "west", "north", "east" };
    private static final int[] BED_X = { 0,-1,0,1 }, BED_Z = { 1,0,-1,0 };
    public VanillaCaptureAdapter() {
        for (String identity : VanillaContracts.FULL_BLOCKS) registry.register(identity, "qz:vanilla", null, (cell, assembler) -> {
            if (cell.metadata != 0) return null;
            RecordRef ref=assembler.content(cell.identity, SemanticValue.properties());
            remaining(cell, assembler, cell.nbt); return ref;
        });
        for (String identity : VanillaContracts.STAIRS) registry.register(identity, "qz:vanilla", null, (cell, assembler) -> {
            if (cell.metadata < 0 || cell.metadata > 7) return null;
            RecordRef ref=assembler.content(cell.identity, SemanticValue.properties(
                SemanticValue.property("facing", SemanticValue.text(STAIR_FACING[cell.metadata & 3])),
                SemanticValue.property("half", SemanticValue.text((cell.metadata & 4) == 0 ? "bottom" : "top"))));
            remaining(cell, assembler, cell.nbt); return ref;
        });
        for (String identity : new String[] { VanillaContracts.CHEST, "minecraft:trapped_chest" })
            registry.register(identity,"qz:vanilla",null,this::chest);
        registry.register(VanillaContracts.BED,"qz:vanilla",null,this::bed);
    }
    private RecordRef chest(ForgeCaptureSource.Cell cell, ContentAssembler assembler) throws IOException {
        String facing;
        switch (cell.metadata) { case 2: facing="north"; break; case 3: facing="south"; break;
            case 4: facing="west"; break; case 5: facing="east"; break; default: return null; }
        RecordRef ref=assembler.content(cell.identity,SemanticValue.properties(SemanticValue.property("facing",SemanticValue.text(facing))));
        SemanticValue inventory=InventoryCapture.chest(cell.nbt);
        if (inventory != null) assembler.attachment(cell.x,cell.y,cell.z,VanillaContracts.INVENTORY,inventory);
        remaining(cell,assembler,inventory == null ? cell.nbt : NbtSnapshot.remaining(cell.nbt,"Items"));
        return ref;
    }
    private RecordRef bed(ForgeCaptureSource.Cell cell, ContentAssembler assembler) throws IOException {
        if (cell.metadata < 0 || cell.metadata > 15) return null;
        int direction=cell.metadata & 3; boolean head=(cell.metadata & 8)!=0;
        String role=head ? VanillaContracts.HEAD : VanillaContracts.FOOT;
        RecordRef content=assembler.content(VanillaContracts.BED,SemanticValue.properties(
            SemanticValue.property("facing",SemanticValue.text(BED_FACING[direction])),
            SemanticValue.property("role",SemanticValue.text(role)),
            SemanticValue.property("occupied",SemanticValue.bool((cell.metadata & 4)!=0))));
        // BlockBed 使用 Direction.offsetX/offsetZ 从尾部走到头部；选区外尾部只参与 key，不成为实际组成。
        long footX=cell.x-(head ? BED_X[direction] : 0),footZ=cell.z-(head ? BED_Z[direction] : 0);
        String key=footX+","+cell.y+","+footZ+":"+direction;
        RecordRef group=assembler.compositePart(VanillaContracts.BED,key,2,cell.x,cell.y,cell.z,role,content);
        remaining(cell,assembler,cell.nbt); return group;
    }
    public ContentRegistry<Capability> registry() { return registry; }
    /** 来源身份和数据格式始终明确；已解释字段可由专用适配从独立副本剥离。 */
    public static SemanticValue source(ForgeCaptureSource.Cell cell, byte[] nbt) {
        java.util.ArrayList<SemanticValue.Property> properties=new java.util.ArrayList<>();
        properties.add(SemanticValue.property("platform",SemanticValue.text("forge")));
        properties.add(SemanticValue.property("game_version",SemanticValue.text("1.7.10")));
        properties.add(SemanticValue.property("mod_version",SemanticValue.text(cell.modVersion)));
        properties.add(SemanticValue.property("identity",SemanticValue.text(cell.identity)));
        properties.add(SemanticValue.property("metadata",SemanticValue.intValue(cell.metadata)));
        if (nbt != null) properties.add(SemanticValue.property("data",NbtSnapshot.raw(nbt)));
        return SemanticValue.properties(properties.toArray(new SemanticValue.Property[0]));
    }
    public static void remaining(ForgeCaptureSource.Cell cell, ContentAssembler assembler, byte[] nbt) throws IOException {
        if (nbt != null) assembler.attachment(cell.x,cell.y,cell.z,"forge:block_source",source(cell,nbt));
    }
    @Override public void accept(SnapshotBatch snapshot, ContentAssembler assembler) throws IOException {
        if (snapshot instanceof ForgeCaptureSource.UnitBatch) {
            for(ForgeCaptureSource.Batch part:((ForgeCaptureSource.UnitBatch)snapshot).parts)accept(part,assembler);
            return;
        }
        if (snapshot instanceof ForgeCaptureSource.EntityBatch) { entities.accept((ForgeCaptureSource.EntityBatch)snapshot,assembler); return; }
        ForgeCaptureSource.Batch batch=(ForgeCaptureSource.Batch)snapshot;
        RecordRef[] refs=new RecordRef[batch.count];
        for (int i=0;i<refs.length;i++) {
            ForgeCaptureSource.Cell cell=batch.cell(i); Capability capability=registry.find(cell.identity);
            RecordRef ref=capability == null ? null : capability.interpret(cell,assembler);
            if (ref == null) ref=assembler.source("forge:block_source",source(cell,cell.nbt));
            else {
                // 语义解释服务生存与展示；创造复原独立保留未剥离的现场资料，不能从材料语义反推完整状态。
                assembler.attachment(cell.x,cell.y,cell.z,"forge:creative_block_source",source(cell,cell.nbt));
            }
            refs[i]=ref;
        }
        assembler.pagePart(batch.pageX,batch.pageY,batch.pageZ,batch.offset,batch.pageCells,refs);
    }
}
