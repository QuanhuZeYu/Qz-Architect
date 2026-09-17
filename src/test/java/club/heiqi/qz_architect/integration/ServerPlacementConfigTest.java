package club.heiqi.qz_architect.integration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.After;
import org.junit.ClassRule;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runners.MethodSorters;

import club.heiqi.config.runtime.ConfigManager;
import club.heiqi.config.runtime.DraftBuffer;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 服务器安全配置：未 bootstrap 时全量回落内置默认且不得读成 0；bootstrap 后验证 12 键从历史 NUMBER 落盘形态
 * 迁到 INTEGER 的读值、逐键拒绝与整数落盘形态。
 *
 * <p>{@link QzArchitectConfigBootstrap} 是进程级单例（同一 JVM 只允许一次 bootstrap），因此用例顺序用
 * {@link FixMethodOrder} 固定：先验未启动时的默认值，再建一份「升级现场」文件走真实启动路径。现场里
 * {@code maxStringBytes} 取一个非默认的合法值，用来证明非法键的拒绝没有牵连同文件的其它键。</p>
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class ServerPlacementConfigTest {

    @ClassRule
    public static final TemporaryFolder temporaryFolder = new TemporaryFolder();

    /**
     * 升级现场：历史 NUMBER 落盘的三种形态（{@code 1.6777216E7} / {@code 512.0} / {@code 4.096E3}）都要读成整数，
     * {@code maxNbtDepth: 16.5} 是非整数形态（INTEGER 严格读拒绝该键），{@code maxStringBytes: 131072}
     * 是非默认的合法值（证明拒绝不牵连其它键）。
     */
    private static final String LEGACY_YAML = String.join("\n",
        "server:",
        "  maxQzbpBytes: 1.6777216E7",
        "  maxNbtDepth: 16.5",
        "  maxDimension: 512.0",
        "  maxCellCount: 4.096E3",
        "  maxStringBytes: 131072",
        "  maxTotalStringBytes: 4194304",
        "  maxTotalStates: 65536",
        "  maxPropertiesPerState: 64",
        "  maxTotalProperties: 262144",
        "  maxDiscreteYawSteps: 64",
        "  maxTileEntityPayloadBytes: 1048576",
        "  maxDecompressedTileEntityPayloadBytes: 4194304",
        "") + "\n";

    @After
    public void restoreRuntimeSnapshot() {
        ServerPlacementConfig.reload();
    }

    @Test
    public void aDefaultsMatchTheApprovedLimits() {
        assertEquals(16 * 1024 * 1024, ServerPlacementConfig.getMaxQzbpBytes());
        assertEquals(16, ServerPlacementConfig.getMaxNbtDepth());
        assertEquals(1024 * 1024, ServerPlacementConfig.getMaxTileEntityPayloadBytes());
        assertEquals(4 * 1024 * 1024, ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
        assertEquals(BlueprintDecodePolicy.strictDefaults(), ServerPlacementConfig.decodePolicy());
        assertFalse(ServerPlacementConfig.exceedsMaxQzbpBytes(16 * 1024 * 1024));
        assertTrue(ServerPlacementConfig.exceedsMaxQzbpBytes(16 * 1024 * 1024 + 1));
    }

    @Test
    public void bLegacyFloatingPointFormsLoadAsIntegersAndNonIntegralFallsBackPerKey() throws Exception {
        File configDir = temporaryFolder.newFolder("config");
        File yaml = new File(configDir, QzArchitectConfigBootstrap.YAML_FILE_NAME);
        Files.write(yaml.toPath(), LEGACY_YAML.getBytes(StandardCharsets.UTF_8));

        ConfigManager manager = QzArchitectConfigBootstrap.bootstrap(configDir);

        assertEquals("1.6777216E7 必须读成整数 16777216", Long.valueOf(16777216L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_QZBP_BYTES));
        assertEquals("512.0 必须读成整数 512", Long.valueOf(512L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_DIMENSION));
        assertEquals("4.096E3 必须读成整数 4096", Long.valueOf(4096L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_CELL_COUNT));
        assertEquals("16.5 不是整数值：该键回落内置默认", Long.valueOf(16L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_NBT_DEPTH));
        assertEquals("非法键的拒绝不得牵连同文件的合法键", Long.valueOf(131072L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_STRING_BYTES));
        assertTrue("按非整数值修复前必须留下原文件备份", hasBrokenBackup(configDir));

        ServerPlacementConfig.reload();
        assertEquals(16777216, ServerPlacementConfig.getMaxQzbpBytes());
        assertEquals(16, ServerPlacementConfig.getMaxNbtDepth());
        assertEquals(131072L, ServerPlacementConfig.decodePolicy().getMaxStringBytes());

        assertTrue("整表保存必须成功", manager.save(manager.openDraft()).isSuccess());
        String saved = new String(Files.readAllBytes(yaml.toPath()), StandardCharsets.UTF_8);
        assertTrue("首次保存后必须落成十进制整数形态：" + saved, saved.contains("maxQzbpBytes: 16777216"));
        assertFalse("不得再出现指数形态", saved.contains("1.6777216E7"));
        assertFalse("不得再出现小数点形态", saved.contains("16.5"));

        writeBackStringBytes(manager);
    }

    /**
     * 回归防线：限额适配器必须<b>每次调用读运行态</b>，不得在构造期固化。
     *
     * <p>曾经的缺陷形态是「{@code MinecraftTileEntityDataAdapter} 无参构造把两个限额存进 final 字段」，
     * 于是指令改了运行态、回执却说「需重启」——用户 2026-09-17 裁定配置真源在运行内存，改完必须立即生效。
     * 本用例先造一个适配器，再经由与 {@code /qz_architect config set} 同一条路径（draft/save + reload）
     * 收紧与放开运行态，断言<b>同一个实例</b>的判定随之改变。</p>
     */
    @Test
    public void cTileEntityAdaptersFollowRuntimeChangesMadeAfterConstruction() throws Exception {
        ConfigManager manager = QzArchitectConfigBootstrap.manager();
        MinecraftTileEntityDataAdapter adapter = new MinecraftTileEntityDataAdapter();
        TileEntityData data = new TileEntityData(encode(new NBTTagCompound()));

        assertEquals("前置条件：运行态上限应远大于本例载荷",
            4 * 1024 * 1024, ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
        adapter.validate(data);

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, 1L);
        assertThrows("构造之后收紧运行态，同一实例必须立即拒绝",
            MalformedBlueprintException.class, () -> adapter.validate(data));

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, 8L);
        adapter.validate(data);
    }

    /** 走指令同款写路径：draft/save 落盘后刷新运行态（{@code ServerConfigMutationService.applyToRuntime} 的等价物）。 */
    private static void setRuntimeInteger(ConfigManager manager, String key, long value) {
        DraftBuffer draft = manager.openDraft();
        draft.setDraft(QzArchitectConfigSchema.path(key), Long.valueOf(value));
        assertTrue("运行态写路径必须成功", manager.save(draft).isSuccess());
        ServerPlacementConfig.reload();
        assertEquals(value, ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
    }

    private static byte[] encode(NBTTagCompound nbt) throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        CompressedStreamTools.write(nbt, output);
        output.flush();
        return bytes.toByteArray();
    }

    /** 把非默认的现场值写回默认，避免同 JVM 内的其它测试读到被本用例改过的运行态快照。 */
    private static void writeBackStringBytes(ConfigManager manager) {
        DraftBuffer draft = manager.openDraft();
        draft.setDraft(QzArchitectConfigSchema.path(QzArchitectConfigSchema.MAX_STRING_BYTES), Long.valueOf(65536L));
        assertTrue(manager.save(draft).isSuccess());
        ServerPlacementConfig.reload();
        assertEquals(65536L, ServerPlacementConfig.decodePolicy().getMaxStringBytes());
    }

    private static boolean hasBrokenBackup(File configDir) {
        File[] files = configDir.listFiles();
        if (files == null) {
            return false;
        }
        for (File file : files) {
            if (file.getName().startsWith(QzArchitectConfigBootstrap.YAML_FILE_NAME + ".broken-")) {
                return true;
            }
        }
        return false;
    }
}
