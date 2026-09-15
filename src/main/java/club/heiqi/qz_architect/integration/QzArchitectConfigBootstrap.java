package club.heiqi.qz_architect.integration;

import java.io.File;
import java.io.IOException;

import club.heiqi.config.ConfigException;
import club.heiqi.config.runtime.ConfigManager;
import club.heiqi.config.runtime.SaveOutcome;
import club.heiqi.qz_architect.QzArchitect;

/**
 * 服务端解码限额 YAML 权威的持有者（server-safe，零 MC / LWJGL / UILib UI 依赖）。
 *
 * <p>文件路径固定为服务端 config 目录下的 {@value #YAML_FILE_NAME}，由 {@code CommonProxy.preInit}
 * 经 Forge 的 {@code event.getModConfigurationDirectory()} 传入。UILib 的
 * {@link ConfigManager#bootstrap(File, club.heiqi.config.schema.ConfigSchema)} 只读不写，
 * 因此首启（文件缺失或为空）时由本类显式 {@code save(openDraft())} 落一份默认值。</p>
 *
 * <p>{@link ServerPlacementConfig} 的 {@code static { reload(); }} 早于本类 bootstrap 执行，
 * 此时 {@link #numberValue(String)} 返回 null，由调用方回落内置默认——「读不到」不得当成 0。</p>
 */
public final class QzArchitectConfigBootstrap {

    /** 服务端 config 目录下的唯一 YAML 权威文件名。 */
    public static final String YAML_FILE_NAME = "qz_architect.yaml";

    private static volatile ConfigManager manager;
    private static volatile File yamlFile;

    private QzArchitectConfigBootstrap() {}

    /**
     * 启动 YAML 权威（preInit 调用，幂等：同一路径重复调用直接返回既有 manager）。
     *
     * @param configDir Forge config 目录
     * @return 已就绪的 ConfigManager
     * @throws IllegalStateException 目录不可建、YAML 无法解析或默认值落盘失败
     */
    public static synchronized ConfigManager bootstrap(File configDir) {
        if (configDir == null) {
            throw new IllegalArgumentException("configDir must not be null");
        }
        File targetYaml = new File(configDir, YAML_FILE_NAME);
        if (manager != null) {
            if (yamlFile != null && samePath(yamlFile, targetYaml)) {
                return manager;
            }
            throw new IllegalStateException("QzArchitectConfigBootstrap already initialized for "
                    + yamlFile + "; cannot re-bootstrap for " + targetYaml);
        }
        if (!configDir.exists() && !configDir.mkdirs()) {
            throw new IllegalStateException("Failed to create config directory: " + configDir.getAbsolutePath());
        }

        ConfigManager created;
        try {
            created = ConfigManager.bootstrap(targetYaml, QzArchitectConfigSchema.create());
        } catch (ConfigException e) {
            // 解析失败/严格类型不符一律中断启动：不静默用默认覆盖运维写坏的 YAML。
            throw new IllegalStateException("Unable to bootstrap YAML config ("
                    + targetYaml.getAbsolutePath() + "): " + message(e), e);
        }
        if (!isNonEmptyFile(targetYaml)) {
            persistDefaults(created, targetYaml);
        }
        yamlFile = targetYaml;
        manager = created;
        QzArchitect.LOG.info("Loaded server limit config authority: {}", targetYaml.getAbsolutePath());
        return manager;
    }

    /** @return 当前 ConfigManager；未初始化返回 null */
    public static ConfigManager manager() {
        return manager;
    }

    /** @return 当前 YAML 文件；未初始化返回 null */
    public static File yamlFile() {
        return yamlFile;
    }

    /**
     * 读取一个 schema 字段的当前数值。
     *
     * <p>配置层未 bootstrap、字段缺失、类型不符或非有限值一律返回 {@code null}，由调用方回落内置默认。
     * 本方法不抛异常：{@link ServerPlacementConfig} 的类初始化路径依赖它静默回落。</p>
     *
     * @param path 字段全路径，例如 {@code server.maxQzbpBytes}
     * @return 当前值；不可用时返回 null
     */
    public static Double numberValue(String path) {
        ConfigManager current = manager;
        if (current == null || path == null) {
            return null;
        }
        try {
            Object value = current.authority().get(path);
            if (!(value instanceof Number)) {
                return null;
            }
            double number = ((Number) value).doubleValue();
            return Double.isFinite(number) ? Double.valueOf(number) : null;
        } catch (RuntimeException e) {
            QzArchitect.LOG.warn("Failed to read config field {}, falling back to built-in default", path, e);
            return null;
        }
    }

    /** 首启落默认：显式整表 save，并复验文件确实非空。 */
    private static void persistDefaults(ConfigManager created, File yaml) {
        SaveOutcome outcome = created.save(created.openDraft());
        if (!outcome.isSuccess()) {
            throw new IllegalStateException("Failed to persist default YAML config (" + yaml.getAbsolutePath()
                    + "): " + outcome.status() + " " + outcome.errorMessage());
        }
        if (!isNonEmptyFile(yaml)) {
            throw new IllegalStateException("Default YAML config missing or empty after save: " + yaml.getAbsolutePath());
        }
        QzArchitect.LOG.info("Persisted default server limit config: {}", yaml.getAbsolutePath());
    }

    private static String message(Throwable error) {
        String value = error.getMessage();
        return value == null || value.isEmpty() ? error.getClass().getSimpleName() : value;
    }

    private static boolean isNonEmptyFile(File file) {
        return file != null && file.isFile() && file.length() > 0;
    }

    private static boolean samePath(File first, File second) {
        try {
            return first.getCanonicalFile().equals(second.getCanonicalFile());
        } catch (IOException e) {
            return first.getAbsolutePath().equals(second.getAbsolutePath());
        }
    }
}
