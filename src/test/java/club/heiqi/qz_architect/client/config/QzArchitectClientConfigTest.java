package club.heiqi.qz_architect.client.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runners.MethodSorters;

import club.heiqi.config.Config;
import club.heiqi.config.ConfigNode;
import club.heiqi.config.runtime.ConfigManager;
import club.heiqi.config.runtime.DraftBuffer;

/**
 * 客户端偏好权威：与服务端限额文件分离、手工改坏的键逐键回落、配置页保存即时生效、一次性标记真落盘。
 *
 * <p>这四条是「不跑实机就能定的行为」：文件分离是本次新增的核心取舍，逐键回落是手改 YAML 的失败语义，
 * 保存在效是配置页与本仓读取之间的唯一契约，一次性标记落盘是「只提示一次」的全部证据。界面观感（配置页渲染、
 * HUD 显隐、toast 回落、面板默认档位）留实机确认。</p>
 *
 * <p>{@code QzArchitectClientConfig} 是进程级单例（同一 JVM 只允许一次 bootstrap），因此共享一个 config
 * 目录，并把「手改现场」放在 {@link #bootstrapFromAHandEditedFile()} 里一次写定；用例顺序用
 * {@link FixMethodOrder} 固定，因为后续用例会改这份共享权威。</p>
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class QzArchitectClientConfigTest {

    @ClassRule
    public static final TemporaryFolder temporaryFolder = new TemporaryFolder();

    /**
     * 手改现场：越界步长（99 > 16，回落内置默认 1）、非整数步长（4.5，INTEGER 严格读拒绝该键，逐键修复成 5）、
     * 历史 NUMBER 落盘留下的指数形态（{@code 8.388608E6} = 8388608），其余三键是合法布尔值。
     * 这种文件配置页写不出来（草稿校验会挡住），但手工编辑 YAML 可以。
     */
    private static final String HAND_EDITED_YAML = String.join("\n",
        "client:",
        "  defaultMoveStep: 99",
        "  defaultAngleStep: 4.5",
        "  showCaptureHud: true",
        "  followPlacementCamera: true",
        "  blueprintOutlineWidth: 3",
        "  blueprintHologramOpacity: 70",
        "  showToasts: false",
        "  welcomeShown: false",
        "  maxBlueprintBytes: 8.388608E6",
        "  shardMaxAttempts: 5",
        "  shardBackoffMillis: 100",
        "  shardTimeoutMillis: 20000",
        "") + "\n";

    private static File configDir;
    private static ConfigManager manager;

    @BeforeClass
    public static void bootstrapFromAHandEditedFile() throws Exception {
        configDir = temporaryFolder.newFolder("config");
        Files.write(clientYaml().toPath(), HAND_EDITED_YAML.getBytes(StandardCharsets.UTF_8));

        manager = QzArchitectClientConfig.bootstrap(configDir);
        assertNotNull("干净的 config 目录上必须能建起客户端偏好权威", manager);
    }

    /**
     * 读值路径必须逐键回落内置默认，而不是整份拒绝、也不是读出 0 / 档位表外的值。
     *
     * <p>越界步长（99）是合法整数值，只在读值时被取值域挡下；非整数步长（4.5）在加载期就被 INTEGER 严格读
     * 挡下，由 {@code ConfigDiskRepair} 只把该键换成默认值——两种失败都不能牵连 {@code showToasts: false}
     * 这类同文件的合法键。{@code maxBlueprintBytes} 用指数形态落盘，读回必须是 8388608（跨版本迁移的成败点）。</p>
     */
    @Test
    public void aHandEditedFileFallsBackPerKeyAndStaysSeparateFromServerLimits() throws Exception {
        assertTrue("客户端偏好写在独立文件里", clientYaml().isFile());
        assertFalse("客户端偏好不得写进服务端限额文件", new File(configDir, "qz_architect.yaml").exists());

        ConfigNode root = Config.load(clientYaml());
        for (String path : QzArchitectClientConfigSchema.paths()) {
            assertFalse("偏好文件里必须有 " + path, root.get(path).isNull());
        }

        assertEquals("越界步长回落内置默认", 1, QzArchitectClientConfig.moveStepDefault());
        assertEquals("非整数步长回落内置默认", 5, QzArchitectClientConfig.angleStepDefault());
        assertFalse("同文件里的合法键照常生效，不被非法键牵连", QzArchitectClientConfig.showToasts());
        assertTrue(QzArchitectClientConfig.showCaptureHud());
        assertFalse(QzArchitectClientConfig.welcomeShown());
        assertEquals("历史指数形态必须读成整数 8388608", 8388608, QzArchitectClientConfig.maxBlueprintBytes());
        assertEquals("片级重传键必须按配置读回", 5, QzArchitectClientConfig.shardRetryPolicy().maxAttempts());
        assertEquals(100L, QzArchitectClientConfig.shardRetryPolicy().backoffBaseMillis());
        assertEquals(20000L, QzArchitectClientConfig.shardRetryPolicy().timeoutMillis());

        String repaired = readRawYaml();
        assertTrue("非整数键修复后必须落成十进制整数形态：" + repaired, repaired.contains("defaultAngleStep: 5"));
        assertFalse("修复后不得再留下小数形态", repaired.contains("4.5"));
        assertTrue("修复前必须留下原文件备份", hasBrokenBackup());
    }

    @Test
    public void bConfigPageSaveAppliesValuesAndKeepsOffLadderStepSelectable() throws Exception {
        write(QzArchitectClientConfigSchema.DEFAULT_MOVE_STEP, Long.valueOf(4));
        write(QzArchitectClientConfigSchema.SHOW_TOASTS, Boolean.TRUE);

        assertEquals("配置页保存后运行态立即跟随", 4, QzArchitectClientConfig.moveStepDefault());
        assertTrue(QzArchitectClientConfig.showToasts());
        assertEquals("档位表外的合法步长必须并入档位表，否则面板没有可选中段",
            Arrays.asList("1", "4", "8", "16"),
            QzArchitectClientConfigSchema.ladderWith(
                QzArchitectClientConfigSchema.MOVE_STEP_LADDER, QzArchitectClientConfig.moveStepDefault()));
        assertEquals(Arrays.asList("1", "8", "16"),
            QzArchitectClientConfigSchema.ladderWith(QzArchitectClientConfigSchema.MOVE_STEP_LADDER, 8));

        String saved = readRawYaml();
        assertTrue("保存必须落成十进制整数形态：" + saved, saved.contains("defaultMoveStep: 4"));
        assertTrue("指数形态在首次保存后必须变成整数：" + saved, saved.contains("maxBlueprintBytes: 8388608"));
        assertFalse(saved.contains("8.388608E6"));
    }

    @Test
    public void cWelcomeFlagIsPersistedToDisk() throws Exception {
        write(QzArchitectClientConfigSchema.WELCOME_SHOWN, Boolean.FALSE);
        QzArchitectClientConfig.markWelcomeShown();

        assertTrue(QzArchitectClientConfig.welcomeShown());
        assertTrue("标记必须落盘，否则下次启动会再提示一次",
            Config.load(clientYaml())
                .get(path(QzArchitectClientConfigSchema.WELCOME_SHOWN))
                .asBoolean());
    }

    @Test
    public void dRangeValidationRejectsOutOfRangeWritesFromTheConfigPage() {
        DraftBuffer draft = manager.openDraft();
        draft.setDraft(path(QzArchitectClientConfigSchema.DEFAULT_MOVE_STEP), Long.valueOf(99));

        assertFalse("配置页的 range 校验必须挡住越界步长", manager.save(draft).isSuccess());
        assertEquals("被拒绝的写入不得改动生效值", 4, QzArchitectClientConfig.moveStepDefault());
    }

    /**
     * 片级重传三键：越界写入被配置页 range 挡住，合法写入即时生效。
     *
     * <p>三个键是 S7-4「片级重传运行态可调」的全部入口；默认值由 {@code ShardRetryPolicy} 的回落常量持有，
     * 本类不复制一份，避免两处真源。</p>
     */
    @Test
    public void eShardRetryPolicyFollowsTheConfigurationAndRejectsOutOfRangeWrites() {
        DraftBuffer draft = manager.openDraft();
        draft.setDraft(path(QzArchitectClientConfigSchema.SHARD_MAX_ATTEMPTS), Long.valueOf(999));
        assertFalse("配置页 range 必须挡住越界重试次数", manager.save(draft).isSuccess());
        assertEquals("被拒绝的写入不得改动生效值", 5, QzArchitectClientConfig.shardRetryPolicy().maxAttempts());

        // range 边界必须用字面量钉住（拿常量写断言会跟着常量一起变，是恒真断言——第 66 路 R66-O3 的
        // 同一陷阱；本条实测过 M33/M34：把上界改成 500 或下界改成 100 时，常量版断言仍绿）。
        assertTrue("重试次数上界 16 必须合法",
            save(QzArchitectClientConfigSchema.SHARD_MAX_ATTEMPTS, 16L));
        assertFalse("重试次数 17 必须被拒",
            save(QzArchitectClientConfigSchema.SHARD_MAX_ATTEMPTS, 17L));
        assertTrue("超时下界 1000 必须合法",
            save(QzArchitectClientConfigSchema.SHARD_TIMEOUT_MILLIS, 1_000L));
        assertFalse("超时 999 必须被拒",
            save(QzArchitectClientConfigSchema.SHARD_TIMEOUT_MILLIS, 999L));
        assertTrue("退避上界 60000 必须合法",
            save(QzArchitectClientConfigSchema.SHARD_BACKOFF_MILLIS, 60_000L));
        assertFalse("退避 60001 必须被拒",
            save(QzArchitectClientConfigSchema.SHARD_BACKOFF_MILLIS, 60_001L));

        write(QzArchitectClientConfigSchema.SHARD_MAX_ATTEMPTS, Long.valueOf(2));
        write(QzArchitectClientConfigSchema.SHARD_BACKOFF_MILLIS, Long.valueOf(0));
        assertEquals(2, QzArchitectClientConfig.shardRetryPolicy().maxAttempts());
        assertEquals(0L, QzArchitectClientConfig.shardRetryPolicy().backoffBaseMillis());
        assertEquals("退避基数 0 表示立即重试", 0L, QzArchitectClientConfig.shardRetryPolicy().delayMillis(3));
    }

    @Test
    public void fPlacementPreferencesPersistAndRejectInvalidWidths() throws Exception {
        assertTrue(QzArchitectClientConfig.followPlacementCamera());
        assertEquals(3, QzArchitectClientConfig.blueprintOutlineWidth());
        assertTrue(QzArchitectClientConfig.setFollowPlacementCamera(false));
        assertFalse(QzArchitectClientConfig.followPlacementCamera());
        assertFalse(Config.load(clientYaml()).get(path(QzArchitectClientConfigSchema.FOLLOW_PLACEMENT_CAMERA)).asBoolean());
        assertTrue(save(QzArchitectClientConfigSchema.BLUEPRINT_OUTLINE_WIDTH, 1));
        assertEquals(1, QzArchitectClientConfig.blueprintOutlineWidth());
        assertTrue(save(QzArchitectClientConfigSchema.BLUEPRINT_OUTLINE_WIDTH, 8));
        assertEquals(8, QzArchitectClientConfig.blueprintOutlineWidth());
        assertFalse(save(QzArchitectClientConfigSchema.BLUEPRINT_OUTLINE_WIDTH, 0));
        assertFalse(save(QzArchitectClientConfigSchema.BLUEPRINT_OUTLINE_WIDTH, 9));
        assertEquals(8, QzArchitectClientConfig.blueprintOutlineWidth());
    }

    @Test
    public void gHologramOpacityDefaultsPersistsAndReloadsWithinPercentBounds() throws Exception {
        assertEquals(0.70F, QzArchitectClientConfig.blueprintHologramOpacity(), 0.000001F);
        assertTrue(save(QzArchitectClientConfigSchema.BLUEPRINT_HOLOGRAM_OPACITY, 0));
        assertEquals(0.0F, QzArchitectClientConfig.blueprintHologramOpacity(), 0.0F);
        assertTrue(save(QzArchitectClientConfigSchema.BLUEPRINT_HOLOGRAM_OPACITY, 100));
        assertEquals(1.0F, QzArchitectClientConfig.blueprintHologramOpacity(), 0.0F);
        assertFalse(save(QzArchitectClientConfigSchema.BLUEPRINT_HOLOGRAM_OPACITY, -1));
        assertFalse(save(QzArchitectClientConfigSchema.BLUEPRINT_HOLOGRAM_OPACITY, 101));
        assertEquals(1.0F, QzArchitectClientConfig.blueprintHologramOpacity(), 0.0F);
        // 模拟外部编辑后从配置页重载，必须同步更新渲染侧快照。
        String saved = new String(Files.readAllBytes(clientYaml().toPath()), StandardCharsets.UTF_8);
        String changed = saved.replace("blueprintHologramOpacity: 100", "blueprintHologramOpacity: 37");
        assertFalse(saved.equals(changed));
        Files.write(clientYaml().toPath(), changed.getBytes(StandardCharsets.UTF_8));
        manager.reloadDraftFromDisk();
        assertEquals(0.37F, QzArchitectClientConfig.blueprintHologramOpacity(), 0.000001F);
    }

    /** 走配置页同款草稿保存；返回是否成功（不抛异常）。 */
    private static boolean save(String key, long value) {
        DraftBuffer draft = manager.openDraft();
        draft.setDraft(path(key), Long.valueOf(value));
        return manager.save(draft).isSuccess();
    }

    private static void write(String key, Object value) {
        DraftBuffer draft = manager.openDraft();
        draft.setDraft(path(key), value);
        assertTrue("写入 " + key + " 必须成功", manager.save(draft).isSuccess());
    }

    private static String path(String key) {
        return QzArchitectClientConfigSchema.path(key);
    }

    private static File clientYaml() {
        return new File(configDir, QzArchitectClientConfig.YAML_FILE_NAME);
    }

    private static String readRawYaml() throws Exception {
        return new String(Files.readAllBytes(clientYaml().toPath()), StandardCharsets.UTF_8);
    }

    private static boolean hasBrokenBackup() {
        File[] files = configDir.listFiles();
        if (files == null) {
            return false;
        }
        for (File file : files) {
            if (file.getName().startsWith(QzArchitectClientConfig.YAML_FILE_NAME + ".broken-")) {
                return true;
            }
        }
        return false;
    }
}
