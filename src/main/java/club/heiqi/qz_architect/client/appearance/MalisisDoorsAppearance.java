package club.heiqi.qz_architect.client.appearance;

import java.util.LinkedHashSet;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.content.MalisisDoorsStateCodec;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** MalisisDoors 的可选内容扩展；来源注册名、正式合同与职责提供者各自保持明确身份。 */
@SideOnly(Side.CLIENT)
public final class MalisisDoorsAppearance {

    private static boolean snapshotsInstalled;

    private MalisisDoorsAppearance() {}

    public static void install(VanillaBlockAppearance models) {
        if (!Loader.isModLoaded("malisisdoors")) return;
        installSnapshots();
        MalisisDoorsResources.install();
        ContentRegistry<VanillaBlockAppearance.Renderer> registry = models.registry();
        Set<String> names = new LinkedHashSet<>();
        for (Definition definition : MalisisDoorsContracts.definitions()) {
            names.add(definition.identity);
            names.add(definition.contract);
        }
        for (String name : names) {
            Definition declared = MalisisDoorsContracts.source(name);
            if (declared == null) declared = MalisisDoorsContracts.contract(name);
            // 静态外观归原版能力；模组仅为自己的语义合同接入同一模型，保留来源身份的既有注册。
            if ("minecraft:trapdoor".equals(declared.identity)) {
                if (!name.equals(declared.identity))
                    registry.register(name, "malisisdoors:appearance", null, models::vanilla);
                continue;
            }
            VanillaBlockAppearance.Renderer previous = registry.find(name);
            registry.register(
                name,
                "malisisdoors:appearance",
                previous == null ? null : "qz:vanilla",
                (part, cell, terrain) -> {
                    BlockAccess.State state = AppearanceStates.resolve(part.blockContent, cell.record);
                    if (state == null) return null;
                    String identity = Block.blockRegistry.getNameForObject(state.block);
                    Definition definition = MalisisDoorsContracts.source(identity);
                    if (definition == null) return null;
                    if (!state.block.getClass()
                        .getName()
                        .startsWith("net.malisis.doors."))
                        return previous == null ? null : previous.compile(part, cell, terrain);
                    return compile(models, definition.identity, state, part, cell, terrain);
                });
        }
    }

    private static synchronized void installSnapshots() {
        if (snapshotsInstalled) return;
        Set<String> names = new LinkedHashSet<>();
        for (Definition definition : MalisisDoorsContracts.definitions()) {
            names.add(definition.identity);
            names.add(definition.contract);
        }
        for (String name : names) {
            AppearanceStates.registry()
                .register(name, "malisisdoors:states", null, MalisisDoorsAppearance::state);
            AppearanceSnapshots.registry()
                .register(name, "malisisdoors:snapshot", null, MalisisDoorsSnapshot::extract);
            MalisisDoorsAppearanceTransform.register(name);
        }
        snapshotsInstalled = true;
    }

    private static BlockAccess.State state(ContentRecord record) {
        String identity;
        int metadata;
        if (ContentRecord.ENTRY.equals(record.ref.partition)) {
            identity = MalisisDoorsStateCodec.identity(record);
            metadata = MalisisDoorsStateCodec.metadata(record);
        } else {
            SemanticValue source = record.value;
            SemanticValue platform = AppearanceSnapshots.field(source, "platform"),
                version = AppearanceSnapshots.field(source, "game_version");
            if (platform == null || version == null
                || !"forge".equals(platform.text())
                || !"1.7.10".equals(version.text())) return null;
            SemanticValue name = AppearanceSnapshots.field(source, "identity"),
                number = AppearanceSnapshots.field(source, "metadata");
            if (name == null || name.type != SemanticValue.Type.TEXT
                || number == null
                || number.type != SemanticValue.Type.INT) return null;
            identity = name.text();
            metadata = (int) number.bits();
        }
        if (identity == null || metadata < 0 || metadata > 15 || MalisisDoorsContracts.source(identity) == null)
            return null;
        Block block = Block.getBlockFromName(identity);
        return block == null || block == Blocks.air ? null : new BlockAccess.State(block, metadata);
    }

    private static AppearanceMesh compile(VanillaBlockAppearance models, String identity, BlockAccess.State state,
        PreviewPart part, PreviewPart.Cell cell, boolean terrain) {
        MalisisDoorsModelContext context = new MalisisDoorsModelContext(identity, state, part, cell, terrain, models);
        AppearanceMesh.Builder output = AppearanceMesh.builder();
        return MalisisDoorsDoorModels.append(context, output) || MalisisDoorsSpecialModels.append(context, output)
            ? output.build()
            : null;
    }
}
