package club.heiqi.qz_architect.client.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.Arrays;

import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runners.MethodSorters;

import club.heiqi.config.Config;
import club.heiqi.config.ConfigFormat;
import club.heiqi.config.ConfigNode;
import club.heiqi.config.MutableConfig;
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

    private static File configDir;
    private static ConfigManager manager;

    /**
     * 建一份「玩家手改过」的偏好文件再启动权威。
     *
     * <p>两个步长键一个越界（99 > 16）、一个带小数（4.5），蓝图上限键取一个合法值，其余三键合法。这种文件
     * 配置页写不出来（草稿校验会挡住），但手工编辑 YAML 可以；读值路径必须逐键回落内置默认，而不是整份
     * 拒绝、也不是读出 0 / 45 之外的值。蓝图上限是本轮新增的第 6 键，用一个可区分的合法值落进手改现场，
     * 用来证明它真的被读取路径接上（写错键名或漏接都会读到默认值）。</p>
     */
    @BeforeClass
    public static void bootstrapFromAHandEditedFile() throws Exception {
        configDir = temporaryFolder.newFolder("config");
        MutableConfig handEdited = Config.createMutable(clientYaml(), ConfigFormat.YAML);
        handEdited.set(path(QzArchitectClientConfigSchema.DEFAULT_MOVE_STEP), Double.valueOf(99));
        handEdited.set(path(QzArchitectClientConfigSchema.DEFAULT_ANGLE_STEP), Double.valueOf(4.5));
        handEdited.set(path(QzArchitectClientConfigSchema.SHOW_CAPTURE_HUD), Boolean.TRUE);
        handEdited.set(path(QzArchitectClientConfigSchema.SHOW_TOASTS), Boolean.FALSE);
        handEdited.set(path(QzArchitectClientConfigSchema.WELCOME_SHOWN), Boolean.FALSE);
        handEdited.set(path(QzArchitectClientConfigSchema.MAX_BLUEPRINT_BYTES), Double.valueOf(8388608));
        handEdited.save();

        manager = QzArchitectClientConfig.bootstrap(configDir);
        assertNotNull("干净的 config 目录上必须能建起客户端偏好权威", manager);
    }

    @Test
    public void aHandEditedFileFallsBackPerKeyAndStaysSeparateFromServerLimits() throws Exception {
        assertTrue("客户端偏好写在独立文件里", clientYaml().isFile());
        assertFalse("客户端偏好不得写进服务端限额文件", new File(configDir, "qz_architect.yaml").exists());

        ConfigNode root = Config.load(clientYaml());
        for (String path : QzArchitectClientConfigSchema.paths()) {
            assertFalse("偏好文件里必须有 " + path, root.get(path).isNull());
        }

        assertEquals("越界步长回落内置默认", 8, QzArchitectClientConfig.moveStepDefault());
        assertEquals("带小数的步长回落内置默认", 45, QzArchitectClientConfig.angleStepDefault());
        assertFalse("同文件里的合法键照常生效，不被非法键牵连", QzArchitectClientConfig.showToasts());
        assertTrue(QzArchitectClientConfig.showCaptureHud());
        assertFalse(QzArchitectClientConfig.welcomeShown());
        assertEquals("蓝图上限键必须真的被读取路径接上", 8388608, QzArchitectClientConfig.maxBlueprintBytes());
    }

    @Test
    public void bConfigPageSaveAppliesValuesAndKeepsOffLadderStepSelectable() {
        write(QzArchitectClientConfigSchema.DEFAULT_MOVE_STEP, Double.valueOf(4));
        write(QzArchitectClientConfigSchema.SHOW_TOASTS, Boolean.TRUE);

        assertEquals("配置页保存后运行态立即跟随", 4, QzArchitectClientConfig.moveStepDefault());
        assertTrue(QzArchitectClientConfig.showToasts());
        assertEquals("档位表外的合法步长必须并入档位表，否则面板没有可选中段",
            Arrays.asList("1", "4", "8", "16"),
            QzArchitectClientConfigSchema.ladderWith(
                QzArchitectClientConfigSchema.MOVE_STEP_LADDER, QzArchitectClientConfig.moveStepDefault()));
        assertEquals(Arrays.asList("1", "8", "16"),
            QzArchitectClientConfigSchema.ladderWith(QzArchitectClientConfigSchema.MOVE_STEP_LADDER, 8));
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
        draft.setDraft(path(QzArchitectClientConfigSchema.DEFAULT_MOVE_STEP), Double.valueOf(99));

        assertFalse("配置页的 range 校验必须挡住越界步长", manager.save(draft).isSuccess());
        assertEquals("被拒绝的写入不得改动生效值", 4, QzArchitectClientConfig.moveStepDefault());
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
}
