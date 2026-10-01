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
import club.heiqi.qz_architect.blueprint.model.ComponentData;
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
        // 1024 而不是 512：本类 bootstrap 指向临时目录，reload 会把这份显式值留在<b>进程级运行态</b>上，
        // 污染同 JVM 的其它测试类（客户端用例读到 512 后，2×2×2 的蓝图都会被判超限）。取值只要仍能验
        // 「浮点形态读成整数」，就选不会卡住别的用例的那个。
        "  maxDimension: 1024.0",
        "  maxCellCount: 4.096E3",
        "  maxStringBytes: 131072",
        "  maxTotalStringBytes: 4194304",
        "  maxTotalStates: 65536",
        "  maxPropertiesPerState: 64",
        "  maxTotalProperties: 262144",
        "  maxDiscreteYawSteps: 64",
        "  maxTileEntityPayloadBytes: 1048576",
        "  maxDecompressedTileEntityPayloadBytes: 4194304",
        "  maxManifestEntries: 17",
        "") + "\n";

    @After
    public void restoreRuntimeSnapshot() {
        ServerPlacementConfig.reload();
    }

    /**
     * 内置默认：各项取<b>值域上限</b>（用户 2026-09-19 裁定「默认下可创建大小 == 可放置大小，且都是
     * 几乎无上限水平」）。此前这里断言 16MiB / 16 / 512 / 4096 一类的保守值，实机后果正是「本地能创建、
     * 放到服务端却被拒」。
     */
    @Test
    public void aDefaultsMatchTheApprovedLimits() {
        assertEquals(Integer.MAX_VALUE, ServerPlacementConfig.getMaxQzbpBytes());
        assertEquals(512, ServerPlacementConfig.getMaxNbtDepth());
        assertEquals(64, ServerPlacementConfig.getCellsPerShard());
        assertEquals(Integer.MAX_VALUE, ServerPlacementConfig.getMaxTileEntityPayloadBytes());
        assertEquals(Integer.MAX_VALUE, ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
        assertEquals(Long.MAX_VALUE, ServerPlacementConfig.getMaxManifestEntries());
        assertEquals(BlueprintDecodePolicy.defaultPolicy(), ServerPlacementConfig.decodePolicy());
        // exceedsMaxQzbpBytes 的「为真」路径在默认下不可达（形参是 int、上限也是 int 域），收紧运行态的
        // 验证放在 c 用例——本用例是 @FixMethodOrder 的第一条，此时配置层还没 bootstrap，cannot 用它。
        assertFalse("默认已是 int 域上限，int 形参无法超过它",
            ServerPlacementConfig.exceedsMaxQzbpBytes(Integer.MAX_VALUE));
    }

    @Test
    public void bLegacyFloatingPointFormsLoadAsIntegersAndNonIntegralFallsBackPerKey() throws Exception {
        File configDir = temporaryFolder.newFolder("config");
        File yaml = new File(configDir, QzArchitectConfigBootstrap.YAML_FILE_NAME);
        Files.write(yaml.toPath(), LEGACY_YAML.getBytes(StandardCharsets.UTF_8));

        ConfigManager manager = QzArchitectConfigBootstrap.bootstrap(configDir);

        assertEquals("1.6777216E7 必须读成整数 16777216", Long.valueOf(16777216L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_QZBP_BYTES));
        assertEquals("1024.0 必须读成整数 1024", Long.valueOf(1024L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_DIMENSION));
        assertEquals("4.096E3 必须读成整数 4096", Long.valueOf(4096L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_CELL_COUNT));
        assertEquals("16.5 不是整数值：该键回落内置默认（现为原版解析器硬深度 512）", Long.valueOf(512L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_NBT_DEPTH));
        assertEquals("非法键的拒绝不得牵连同文件的合法键", Long.valueOf(131072L),
            QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_STRING_BYTES));
        assertTrue("按非整数值修复前必须留下原文件备份", hasBrokenBackup(configDir));

        ServerPlacementConfig.reload();
        assertEquals(16777216, ServerPlacementConfig.getMaxQzbpBytes());
        assertEquals(512, ServerPlacementConfig.getMaxNbtDepth());
        assertEquals(131072L, ServerPlacementConfig.decodePolicy().getMaxStringBytes());
        assertEquals(17L, QzArchitectConfigBootstrap.longValue(QzArchitectConfigSchema.MAX_MANIFEST_ENTRIES).longValue());
        assertEquals(17L, ServerPlacementConfig.getMaxManifestEntries());
        assertEquals(17L, ServerPlacementConfig.decodePolicy().getMaxManifestEntries());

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
        ComponentData data = new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, encode(payload));
        int payloadLength = data.getPayload().length;
        long original = ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes();

        assertTrue("前置条件：运行态上限应远大于本例载荷",
            ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes() > payloadLength);
        adapter.validate(data);

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, (long) payloadLength - 1);
        assertThrows("构造之后收紧运行态，同一实例必须立即拒绝",
            MalformedBlueprintException.class, () -> adapter.validate(data));

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, (long) payloadLength);
        adapter.validate(data);

        // qzbp 闸门的正向路径：默认不可达（int 形参无法超过 int 域上限），收紧运行态才验得到
        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_QZBP_BYTES, 1024L);
        assertFalse(ServerPlacementConfig.exceedsMaxQzbpBytes(1024));
        assertTrue(ServerPlacementConfig.exceedsMaxQzbpBytes(1025));
        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_QZBP_BYTES,
            (long) ServerPlacementConfig.DEFAULT_MAX_QZBP_BYTES);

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
        BlueprintDecodePolicy strict = BlueprintDecodePolicy.defaultPolicy();

        // 前置条件改为「运行态起点由运行态值决定」：本类的 LEGACY_YAML 里 maxDimension 是显式值（1024.0），
        // 所以它不等于静态默认（现为 Long.MAX_VALUE）——原断言假设两者相等，在默认值翻转后不再成立。
        assertEquals("前置条件：单人本地读取跟着运行态起点",
            original, ClientDecodePolicies.localRead(true).getMaxDimension());
        // 默认已是不设卡：多人路径取 permissive()，与静态默认同为 Long.MAX_VALUE，所以是 >= 而非 >
        assertTrue("多人时本地不设卡（判断留给服务端）",
            ClientDecodePolicies.localRead(false).getMaxDimension() >= strict.getMaxDimension());

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DIMENSION, 1024L);
        assertEquals("放宽运行态后，单人本地读取必须跟着放宽（否则会「能捕获、打不开」）",
            1024L, ClientDecodePolicies.localRead(true).getMaxDimension());
        assertTrue("多人本地读取同样不设卡",
            ClientDecodePolicies.localRead(false).getMaxDimension() >= 1024L);

        setRuntimeInteger(manager, QzArchitectConfigSchema.MAX_DIMENSION, original);
        assertEquals("恢复后回到原值", original, ClientDecodePolicies.localRead(true).getMaxDimension());
        assertEquals("静态默认本身不受运行态影响（它只是基准，不是生效值）",
            strict.getMaxDimension(), BlueprintDecodePolicy.defaultPolicy().getMaxDimension());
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
        assertTrue("键清单必须含 server.cellsPerShard", paths.contains("server.cellsPerShard"));

        QzArchitectConfigSchema.Range range =
            QzArchitectConfigSchema.range(QzArchitectConfigSchema.CELLS_PER_SHARD);
        assertNotNull("取值域必须可查（否则读值恒回落默认、指令入口拒绝）", range);
        assertEquals(1L, range.min());
        assertEquals("取值域上限必须是 int 域上限", (long) Integer.MAX_VALUE, range.max());
        assertNotNull(QzArchitectConfigSchema.rangeOfPath("server.cellsPerShard"));
    }

    /** 防止配置只落盘不生效，以及毫秒换算窄化或越界后污染当前预算。 */
    @Test
    public void fPlacementBudgetChangesThroughTheCommandAuthority() {
        ServerConfigMutationService service = ServerConfigMutationService.fromBootstrap();
        String path = "server." + QzArchitectConfigSchema.PLACEMENT_BUDGET_MILLIS;
        assertEquals(10_000_000L, ServerPlacementConfig.getPlacementBudgetNanos());
        try {
            assertTrue(service.set(path, "17").isSuccess());
            assertEquals(17_000_000L, ServerPlacementConfig.getPlacementBudgetNanos());
            assertTrue(service.set(path, Integer.toString(Integer.MAX_VALUE)).isSuccess());
            assertEquals(Integer.MAX_VALUE * 1_000_000L, ServerPlacementConfig.getPlacementBudgetNanos());
            assertFalse(service.set(path, "0").isSuccess());
            assertFalse(service.set(path, "1.5").isSuccess());
            assertFalse(service.set(path, Long.toString((long) Integer.MAX_VALUE + 1L)).isSuccess());
            assertEquals(Integer.MAX_VALUE * 1_000_000L, ServerPlacementConfig.getPlacementBudgetNanos());
        } finally {
            assertTrue(service.set(path, "10").isSuccess());
        }
    }

    @Test
    public void fRefundObservationLimitsUseTheCommandAuthorityAndSignalChanges() {
        ServerConfigMutationService service = ServerConfigMutationService.fromBootstrap();
        String[] keys = { QzArchitectConfigSchema.REFUND_FILE_BYTES,
            QzArchitectConfigSchema.REFUND_QUEUE_RECORDS, QzArchitectConfigSchema.REFUND_QUEUE_BYTES };
        int[] values = {8192, 2, 4096};
        int[] defaults = {262144, 128, 524288};
        int[] changes = {0};
        Runnable listener = () -> changes[0]++;
        ServerPlacementConfig.addRefundListener(listener);
        try {
            for (int i = 0; i < keys.length; i++) {
                String path = "server." + keys[i];
                assertTrue(QzArchitectConfigSchema.paths().contains(path));
                assertTrue(service.set(path, Integer.toString(values[i])).isSuccess());
                assertFalse(service.set(path, Long.toString((long) defaults[i] + 1L)).isSuccess());
            }
            ServerPlacementConfig.RefundLimits limits = ServerPlacementConfig.refundLimits();
            assertEquals(8192, limits.fileBytes);
            assertEquals(2, limits.queueRecords);
            assertEquals(4096, limits.queueBytes);
            assertEquals(3, changes[0]);
            ServerPlacementConfig.reload();
            assertEquals("相同配置不产生伪变更", 3, changes[0]);
        } finally {
            ServerPlacementConfig.removeRefundListener(listener);
            for (int i = 0; i < keys.length; i++) service.set("server." + keys[i], Integer.toString(defaults[i]));
        }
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

    @Test
    public void iSegmentActionPlanningDefaultsOnAndAcceptsOnlyZeroOrOne() {
        assertTrue(ServerPlacementConfig.isSegmentActionPlanningEnabled());
        assertTrue(QzArchitectConfigSchema.paths().contains("server." + QzArchitectConfigSchema.SEGMENT_ACTION_PLANNING));
        assertEquals(0L, QzArchitectConfigSchema.range(QzArchitectConfigSchema.SEGMENT_ACTION_PLANNING).min());
        assertEquals(1L, QzArchitectConfigSchema.range(QzArchitectConfigSchema.SEGMENT_ACTION_PLANNING).max());

        ConfigManager manager = QzArchitectConfigBootstrap.manager();
        try {
            setRuntimeInteger(manager, QzArchitectConfigSchema.SEGMENT_ACTION_PLANNING, 0L);
            assertFalse(ServerPlacementConfig.isSegmentActionPlanningEnabled());
            setRuntimeInteger(manager, QzArchitectConfigSchema.SEGMENT_ACTION_PLANNING, 1L);
            assertTrue(ServerPlacementConfig.isSegmentActionPlanningEnabled());
            ServerConfigMutationService service = ServerConfigMutationService.fromBootstrap();
            assertFalse(service.set("server." + QzArchitectConfigSchema.SEGMENT_ACTION_PLANNING, "2").isSuccess());
        } finally {
            setRuntimeInteger(manager, QzArchitectConfigSchema.SEGMENT_ACTION_PLANNING, 1L);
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
        draft.setDraft(QzArchitectConfigSchema.path(QzArchitectConfigSchema.MAX_MANIFEST_ENTRIES), Long.valueOf(Long.MAX_VALUE));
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
