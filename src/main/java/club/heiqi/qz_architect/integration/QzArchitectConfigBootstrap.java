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
 * <p><b>坏 YAML 恢复链</b>：加载失败（语法错误、严格类型不符等）不再中断启动——
 * 先把坏文件就地改名为 {@code qz_architect.yaml.broken-<yyyyMMdd-HHmmss>}（重名自动追加序号），
 * 再用默认值重建一份可读 YAML，服务端照常启动；恢复链首行日志同时给出失败原因与备份文件绝对路径，
 * 不静默覆盖运维写坏的配置。只有恢复链自身失败（备份改不动名、默认值落盘失败）才中断启动，
 * 异常文案同时说明两次失败。文件正常可读时不做任何多余读写。</p>
 *
 * <p><b>整数值不合法时先逐键修复</b>：INTEGER 键在磁盘上被写成小数 / 超出 64 位域 / 错型时，
 * UILib 的严格读会让整份文件加载失败。这种失败先交 {@link ConfigDiskRepair#repairInvalidIntegers}：
 * 只把这些键换成默认值（改前同样备份原文件），同文件其它键的手改值原样保留；只有它修不了
 * （语法错误、section 形态错、非 INTEGER 键错型等）才走上面的整份恢复链。</p>
 *
 * <p>{@link ServerPlacementConfig} 的 {@code static { reload(); }} 早于本类 bootstrap 执行，
 * 此时 {@link #longValue(String)} 返回 null，由调用方回落内置默认——「读不到」不得当成 0。</p>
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
     * @throws IllegalStateException 目录不可建，或恢复链自身失败（备份坏文件、默认值重建落盘）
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
            // 加载失败走恢复链：备份坏文件 + 默认值重建，服务端照常启动（首行日志给出原因与备份路径）
            created = recoverFromBrokenYaml(targetYaml, e);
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
     * 读取一个 schema 键的当前整数值。
     *
     * <p>配置层未 bootstrap、字段缺失、取值不是 INTEGER 的 {@link Long}、或落在
     * {@link QzArchitectConfigSchema#range(String)} 之外，一律返回 {@code null}，由调用方回落内置默认。
     * 磁盘上的非整数值（小数 / 超出 64 位域）在加载期就被 UILib 的 INTEGER 严格读挡下，不会以非法形态出现在
     * Authority 里（去向见 {@link QzArchitectConfigSchema#create()}）；这里仍按「读到的值不是 Long 就回落」
     * 兜底，不把「读不到」当成 0。本方法不抛异常：{@link ServerPlacementConfig} 的类初始化路径依赖它静默回落。</p>
     *
     * @param key schema 键名（不含 {@code server.} 前缀）
     * @return 生效整数；不可用时返回 null
     */
    public static Long longValue(String key) {
        ConfigManager current = manager;
        QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.range(key);
        if (current == null || range == null) {
            return null;
        }
        String path = QzArchitectConfigSchema.path(key);
        try {
            Object value = current.authority().get(path);
            Long parsed = value instanceof Long ? (Long) value : null;
            if (parsed == null || !range.contains(parsed.longValue())) {
                QzArchitect.LOG.warn("Config field {} value {} is not an exact integer within [{}, {}]; "
                        + "falling back to built-in default", path, value,
                        Long.valueOf(range.min()), Long.valueOf(range.max()));
                return null;
            }
            return parsed;
        } catch (RuntimeException e) {
            QzArchitect.LOG.warn("Failed to read config field {}, falling back to built-in default", path, e);
            return null;
        }
    }

    /**
     * 坏 YAML 恢复链：备份坏文件 → 用默认值重建可读 YAML。
     *
     * <p>备份走同目录改名（{@code Files.move}），备份文件就是坏文件本体，不存在半截拷贝；
     * 时间戳同秒重名时按 {@code -2}、{@code -3} 递增保证唯一。</p>
     *
     * @param yaml 加载失败的 YAML 路径
     * @param cause 加载失败原因
     * @return 已按默认值重建并落盘的 manager
     * @throws IllegalStateException 备份或重建失败；文案同时说明两次失败
     */
    private static ConfigManager recoverFromBrokenYaml(File yaml, ConfigException cause) {
        // 先试逐键修复：只有 INTEGER 键的整数值形态问题可修，其它失败原因一律返回 null 走整份恢复链
        ConfigManager repaired = ConfigDiskRepair.repairInvalidIntegers(yaml, QzArchitectConfigSchema.create());
        if (repaired != null) {
            return repaired;
        }
        String reason = message(cause);
        File backup;
        try {
            backup = ConfigDiskRepair.backup(yaml);
        } catch (IOException e) {
            QzArchitect.LOG.error("Server limit config {} failed to load ({}), and backing it up also failed",
                    yaml.getAbsolutePath(), reason, e);
            throw new IllegalStateException("恢复链失败：YAML 加载失败（原因：" + reason + "，文件："
                    + yaml.getAbsolutePath() + "），且备份该文件也失败（" + message(e) + "）", e);
        }
        // 恢复链首行日志：失败原因 + 备份文件绝对路径，两者都给全，坏配置的去向必须可追
        QzArchitect.LOG.error("Server limit config {} failed to load ({}); backed it up to {} and rebuilding defaults",
                yaml.getAbsolutePath(), reason, backup.getAbsolutePath());
        try {
            ConfigManager rebuilt = ConfigManager.bootstrap(yaml, QzArchitectConfigSchema.create());
            persistDefaults(rebuilt, yaml);
            return rebuilt;
        } catch (ConfigException e) {
            throw rebuildFailure(reason, backup, e);
        } catch (RuntimeException e) {
            throw rebuildFailure(reason, backup, e);
        }
    }

    /** 默认值重建失败：异常必须同时交代「原加载失败」与「重建失败」，并给出备份路径。 */
    private static IllegalStateException rebuildFailure(String loadReason, File backup, Exception rebuildError) {
        QzArchitect.LOG.error("Rebuilding default server limit config after load failure ({}) also failed; "
                + "broken file kept at {}", loadReason, backup.getAbsolutePath(), rebuildError);
        return new IllegalStateException("恢复链失败：YAML 加载失败（原因：" + loadReason + "，原文件已备份到 "
                + backup.getAbsolutePath() + "），且用默认值重建也失败（" + message(rebuildError) + "）", rebuildError);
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
