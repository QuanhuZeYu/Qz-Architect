package club.heiqi.qz_architect.integration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
import club.heiqi.qz_architect.client.placement.ClientDecodePolicies;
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
        assertEquals(64, ServerPlacementConfig.getCellsPerShard());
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
        // 载荷是"有实体 id 的最小 NBT"：真实 payload 一定有 id（原版 writeToNBT 写入），
        // 而解码加固层拒绝没有 id 的 payload。放开上限时按本例载荷实际长度给值，避免把
        // 用例的成败押在某个 NBT 编码长度上。
        NBTTagCompound payload = new NBTTagCompound();
        payload.setString("id", "test:config_te");
        TileEntityData data = new TileEntityData(encode(payload));
        int payloadLength = data.getPayload().length;
        long original = ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes();

        assertEquals("前置条件：运行态上限应远大于本例载荷",
            4 * 1024 * 1024, ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
        adapter.validate(data);

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, (long) payloadLength - 1);
        assertThrows("构造之后收紧运行态，同一实例必须立即拒绝",
            MalformedBlueprintException.class, () -> adapter.validate(data));

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, (long) payloadLength);
        adapter.validate(data);

        // 回写现场值：运行态是**进程级静态量**，不还原会让同 JVM 的其它用例读到被本用例改小的限额
        //（本文件既有口径，见 writeBackStringBytes 的注释）。独立审查实测：当前测试集合里删掉这两行
        // 依然全绿，所以它保护的是"未来读者 / 未来用例"的状态泄漏风险，不是当前某条防线——如实标注，
        // 免得后来者以为它是承重结构。
        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, original);
        assertEquals("恢复后回到原值", original, ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
    }

    /**
     * 回归防线（阻塞缺陷）：客户端<b>档案读取</b>必须与捕获侧同用运行态策略。
     *
     * <p>曾经的裂缝：捕获侧（单人）读运行态 policy，档案读取走与配置无关的静态 strict 默认。
     * 运维按文档把 {@code maxDimension} 调大后，细长巨构能被采样落盘，却在档案里读不出头部
     * （显示「尺寸未知」）、点开只报一句与真实原因不符的失败——「能捕获、打不开」。</p>
     *
     * <p>本用例把运行态放宽到能容下 1024 长的蓝图，再断言 {@code ClientDecodePolicies.localRead(true)}
     * 放行、{@code localRead(false)}（多人：客户端本地不设卡）同样放行；随后收紧回默认并断言
     * 运行态策略确实收窄。策略取值每次实时，因此不依赖执行顺序。</p>
     */
    @Test
    public void dClientLocalReadFollowsTheRuntimePolicyInsteadOfAStaticDefault() {
        ConfigManager manager = QzArchitectConfigBootstrap.manager();
        long original = ServerPlacementConfig.decodePolicy().getMaxDimension();
        BlueprintDecodePolicy strict = BlueprintDecodePolicy.strictDefaults();

        assertEquals("前置条件：静态默认与运行态起点一致",
            strict.getMaxDimension(), ClientDecodePolicies.localRead(true).getMaxDimension());
        assertTrue("多人时本地不设卡（判断留给服务端）",
            ClientDecodePolicies.localRead(false).getMaxDimension() > strict.getMaxDimension());

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DIMENSION, 1024L);
        assertEquals("放宽运行态后，单人本地读取必须跟着放宽（否则会「能捕获、打不开」）",
            1024L, ClientDecodePolicies.localRead(true).getMaxDimension());
        assertTrue("多人本地读取同样不设卡",
            ClientDecodePolicies.localRead(false).getMaxDimension() >= 1024L);

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DIMENSION, original);
        assertEquals("恢复后回到原值", original, ClientDecodePolicies.localRead(true).getMaxDimension());
        assertEquals("静态默认本身不受运行态影响（它只是基准，不是生效值）",
            strict.getMaxDimension(), BlueprintDecodePolicy.strictDefaults().getMaxDimension());
    }

    /**
     * S7-4 片上界：默认 64，且必须在 schema 的键清单与取值域里。
     *
     * <p>第 65 路 R65-I1 实测：这三条（默认值 / KEYS / RANGES）各自都有变异在全仓 545 例下存活——键被删出
     * 白名单会让 {@code /qz_architect config set} 报「未知键」，取值域被删会让读值恒回落默认。同仓其它 12 个
     * 键都有断言，本键不该是唯一没有的。</p>
     */
    @Test
    public void eCellsPerShardDefaultsTo64AndIsInTheSchema() {
        assertEquals(64, ServerPlacementConfig.getCellsPerShard());

        List<String> paths = QzArchitectConfigSchema.paths();
        assertEquals("键清单必须正好 18 个（12 个解码限额 + 片上界 + 5 个区块供给键）", 18, paths.size());
        assertTrue("键清单必须含 server.cellsPerShard", paths.contains("server.cellsPerShard"));

        QzArchitectConfigSchema.Range range =
            QzArchitectConfigSchema.range(QzArchitectConfigSchema.CELLS_PER_SHARD);
        assertNotNull("取值域必须可查（否则读值恒回落默认、指令入口拒绝）", range);
        assertEquals(1L, range.min());
        assertEquals("取值域上限必须是 int 域上限", (long) Integer.MAX_VALUE, range.max());
        assertNotNull(QzArchitectConfigSchema.rangeOfPath("server.cellsPerShard"));
    }

    /** S7-4 片上界的运行态写入必须立即生效（第 65 路 R65-I1 的 M19 防线）。 */
    @Test
    public void fCellsPerShardFollowsTheRuntimeWrite() {
        ConfigManager manager = QzArchitectConfigBootstrap.manager();
        assertNotNull("本用例依赖已 bootstrap 的服务端配置权威", manager);
        int original = ServerPlacementConfig.getCellsPerShard();
        try {
            setRuntimeInteger(manager, QzArchitectConfigSchema.CELLS_PER_SHARD, 3L);
            assertEquals("写入后必须立即生效（运行内存为权威）", 3, ServerPlacementConfig.getCellsPerShard());
        } finally {
            setRuntimeInteger(manager, QzArchitectConfigSchema.CELLS_PER_SHARD, original);
        }
    }

    /**
     * 区块供给层五个键：默认值、白名单、取值域必须齐备。
     *
     * <p>这五个键决定「捕获会不会把服务端卡住」以及「缺区块是等一等还是当场失败」，而服主唯一的现场调节
     * 手段是 {@code /qz_architect config set}——键被删出白名单就会报「未知键」，取值域被删就会让读值恒回落
     * 默认，两者都是静默失效。所以与 cellsPerShard 一样，三条各自要有断言。</p>
     */
    @Test
    public void gChunkSupplyKeysAreInTheSchemaWithTheirDefaults() {
        assertEquals("每 tick 发起数默认取「一批约 8 块」", 8, ServerPlacementConfig.getChunksPerTick());
        assertEquals(256, ServerPlacementConfig.getMaxResidentChunks());
        assertEquals(30000L, ServerPlacementConfig.getChunkLoadTimeoutMillis());
        assertEquals("自动重试默认 3 次（首次尝试之外）", 3, ServerPlacementConfig.getChunkLoadRetries());
        assertEquals("生成限额默认不额外设卡（裁定 ① 允许生成）",
            (long) Integer.MAX_VALUE, ServerPlacementConfig.getMaxGeneratedChunks());

        List<String> paths = QzArchitectConfigSchema.paths();
        String[] keys = {
            QzArchitectConfigSchema.CHUNKS_PER_TICK,
            QzArchitectConfigSchema.MAX_RESIDENT_CHUNKS,
            QzArchitectConfigSchema.CHUNK_LOAD_TIMEOUT_MILLIS,
            QzArchitectConfigSchema.CHUNK_LOAD_RETRIES,
            QzArchitectConfigSchema.MAX_GENERATED_CHUNKS,
        };
        for (String key : keys) {
            assertTrue("键清单必须含 server." + key, paths.contains("server." + key));
            assertNotNull("取值域必须可查（否则读值恒回落默认、指令入口拒绝）" + key,
                QzArchitectConfigSchema.range(key));
            assertNotNull(QzArchitectConfigSchema.rangeOfPath("server." + key));
        }
        assertEquals(1L, QzArchitectConfigSchema.range(QzArchitectConfigSchema.CHUNKS_PER_TICK).min());
        assertEquals(1L, QzArchitectConfigSchema.range(QzArchitectConfigSchema.MAX_RESIDENT_CHUNKS).min());
        assertEquals((long) Integer.MAX_VALUE,
            QzArchitectConfigSchema.range(QzArchitectConfigSchema.MAX_GENERATED_CHUNKS).max());
    }

    /** 供给限额改后必须立即生效：捕获正在跑的时候服主也能把顿卡压下去，不许「需重启」。 */
    @Test
    public void hChunkSupplyKeysFollowTheRuntimeWrite() {
        ConfigManager manager = QzArchitectConfigBootstrap.manager();
        assertNotNull("本用例依赖已 bootstrap 的服务端配置权威", manager);
        int original = ServerPlacementConfig.getChunksPerTick();
        try {
            setRuntimeInteger(manager, QzArchitectConfigSchema.CHUNKS_PER_TICK, 2L);
            assertEquals("写入后必须立即生效（运行内存为权威）", 2, ServerPlacementConfig.getChunksPerTick());
        } finally {
            setRuntimeInteger(manager, QzArchitectConfigSchema.CHUNKS_PER_TICK, original);
        }
    }

    /** 走指令同款写路径：draft/save 落盘后刷新运行态（{@code ServerConfigMutationService.applyToRuntime} 的等价物）。 */
    private static void setRuntimeInteger(ConfigManager manager, String key, long value) {
        DraftBuffer draft = manager.openDraft();
        draft.setDraft(QzArchitectConfigSchema.path(key), Long.valueOf(value));
        assertTrue("运行态写路径必须成功", manager.save(draft).isSuccess());
        ServerPlacementConfig.reload();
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
