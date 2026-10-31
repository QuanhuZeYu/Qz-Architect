package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;

import net.minecraft.block.Block;

import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.core.capture.ContentAssembler;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;
import cpw.mods.fml.common.Loader;

/**
 * 平台装配时核对实际注册项，后台消费宿主采集的独立身份、状态及来源字节。
 * 原版替换按真实实现启用；已注册来源的解释能力由原提供者维护。
 */
public final class MalisisDoorsCaptureAdapter {

    private MalisisDoorsCaptureAdapter() {}

    public static void register(ContentRegistry<VanillaCaptureAdapter.Capability> registry) {
        if (!Loader.isModLoaded("malisisdoors")) return;
        for (Definition definition : MalisisDoorsContracts.definitions()) {
            Block block = (Block) Block.blockRegistry.getObject(definition.identity);
            if (block == null || !definition.identity.equals(Block.blockRegistry.getNameForObject(block))
                || !implementation(
                    block.getClass()
                        .getName())
                || registry.find(definition.identity) != null) continue;
            registry.register(
                definition.identity,
                "malisisdoors:capture",
                null,
                (cell, assembler) -> interpret(cell, assembler, definition));
        }
    }

    private static boolean implementation(String name) {
        return name != null && name.startsWith("net.malisis.doors.");
    }

    private static RecordRef interpret(ForgeCaptureSource.Cell cell, ContentAssembler assembler, Definition definition)
        throws IOException {
        if (!implementation(cell.implementation)) return null;
        SemanticValue state = ForgeSourceInput.capture(cell);
        RecordRef content = assembler.content(definition.contract, state);
        // 配置、命名材质与局部关系已经投影为正式语义；共同入口另存完整来源作为未知字段备份。
        VanillaCaptureAdapter.remaining(cell, assembler, cell.nbt);
        return content;
    }
}
