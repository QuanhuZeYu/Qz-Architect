package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;

/** 已核实的 Et Futurum 信标仅扩展现场光束分段，效果与物品安装仍服从原版契约。 */
final class ForgeBeaconReplacement {

    static final String HOST = "etfuturum:beacon", CONTRACT = "minecraft:beacon";
    private static final String BLOCK = "ganymedes01.etfuturum.blocks.BlockNewBeacon";
    private static final String TILE = "ganymedes01.etfuturum.tileentities.TileEntityNewBeacon";
    private static final String VERSION = "2.6.60-GTNH";
    private static final String SOURCE_GAP = "来源状态尚未声明完整语义规则";
    private static final Set<String> FIELDS = new HashSet<>(Arrays.asList("id", "x", "y", "z", "Levels", "Primary", "Secondary"));
    private static final Set<String> LEGACY = new HashSet<>(Arrays.asList(
        "block_entity", "properties", "semantic_complete", "semantic_gap", "source_variant"));

    private ForgeBeaconReplacement() {}

    static boolean host(String identity, Block block) {
        return HOST.equals(identity) && block != null && BLOCK.equals(block.getClass().getName());
    }

    static String installationProblem(Block block) {
        if (!host(HOST, block)) return "";
        try {
            // 宿主配置没有接入本项目的版本信号，安装准入每次查询真实模式，不缓存成本假设。
            // 当前只确认 mode=0 的替换件与原版物品对应；其它模式保留明确能力缺口。
            int mode = Class.forName("ganymedes01.etfuturum.configuration.configs.ConfigWorld", true, block.getClass().getClassLoader())
                .getField("tileReplacementMode").getInt(null);
            return mode == 0 ? "" : "Et Futurum 信标替换模式尚未声明材料与安装映射：" + mode;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("读取 Et Futurum 信标替换模式失败", error);
        }
    }

    private static boolean configuration(int metadata, NBTTagCompound data) {
        if (metadata != 0 || data == null || !data.hasKey("id", 8) || !data.getString("id").equals("etfuturum.beacon")
            || !data.hasKey("Primary", 3) || !data.hasKey("Secondary", 3)) return false;
        for (Object key : data.func_150296_c()) {
            if (!FIELDS.contains(key) || !key.equals("id") && !data.hasKey((String) key, 3)) return false;
        }
        return true;
    }

    static boolean observed(int metadata, TileEntity tile, NBTTagCompound data) {
        return tile != null && TILE.equals(tile.getClass().getName()) && configuration(metadata, data);
    }

    static String contract(ForgeCaptureSource.Cell cell) throws IOException {
        return HOST.equals(cell.identity) && BLOCK.equals(cell.implementation) && VERSION.equals(cell.modVersion)
            && configuration(cell.metadata, cell.nbt == null ? null : NbtSnapshot.decode(cell.nbt)) ? CONTRACT : cell.identity;
    }

    static boolean legacy(ContentRecord record) {
        return ContentRecord.ENTRY.equals(record.ref.partition) && HOST.equals(record.contract);
    }

    static boolean source(SemanticValue source, int metadata, NBTTagCompound data) {
        return HOST.equals(SemanticFields.text(source, "identity"))
            && "forge".equals(SemanticFields.text(source, "platform"))
            && "1.7.10".equals(SemanticFields.text(source, "game_version"))
            && VERSION.equals(SemanticFields.text(source, "mod_version")) && configuration(metadata, data);
    }

    static ContentRecord project(ContentRecord record, SemanticValue source, NBTTagCompound data) throws IOException {
        // 旧卡的 complete 只表示捕获已结束，通用缺口不能阻止有来源凭据的正式输入投影。
        // 仅消除本适配器已解释的来源缺口；未知字段、额外配置及差异来源继续保留原记录。
        if (!source(source, SemanticFields.integer(source, "metadata", -1), data)
            || SemanticFields.integer(record.value, "source_variant", -1) != 0
            || !SOURCE_GAP.equals(SemanticFields.text(record.value, "semantic_gap"))
            || !LEGACY.containsAll(record.value.propertyValues().keySet())) return record;
        SemanticValue properties = ForgeSemanticNbt.project(data);
        if (!properties.equals(SemanticFields.get(record.value, "properties"))) return record;
        SemanticValue state = ForgeVanillaStateCodec.decodeSpatial(CONTRACT, 0);
        state = SemanticFields.with(state, "properties", properties);
        state = SemanticFields.with(state, "block_entity", SemanticValue.bool(true));
        state = ForgeBeaconEffects.normalize(state);
        return new ContentRecord(record.ref, CONTRACT, SemanticFields.with(state, ForgeSourceInput.COMPLETE, SemanticValue.bool(true)));
    }
}
