package club.heiqi.qz_architect.integration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigKey;

/**
 * 服务端 config/qz_architect.yaml 的文档权威；零客户端状态域与 UI 依赖。
 * 文件事务成功才发布新文档。运行态限额仍由 ServerPlacementConfig.reload 显式刷新。
 * 未初始化、未知键或越界一律向业务读取返回 null，绝不把未知/失败解释成 0。
 */
public final class QzArchitectConfigBootstrap {
    public static final String YAML_FILE_NAME = "qz_architect.yaml";
    private static volatile State state;

    private QzArchitectConfigBootstrap() {}

    /** 同路径重复初始化幂等；损坏文件先修整数、再备份重建，恢复自身失败必须中断服务端启动。 */
    public static synchronized ConfigDocument bootstrap(File configDir) {
        Objects.requireNonNull(configDir, "configDir");
        File yaml = new File(configDir, YAML_FILE_NAME);
        if (state != null) {
            if (samePath(state.yaml, yaml)) {
                return state.document;
            }
            throw new IllegalStateException("服务端配置已经初始化于 " + state.yaml + "，不能改为 " + yaml);
        }
        try {
            Files.createDirectories(configDir.toPath());
            ConfigDocument loaded = ConfigDiskRepair.loadOrRecover(yaml, QzArchitectConfigSchema.SCHEMA);
            state = new State(yaml, loaded);
            QzArchitect.LOG.info("已加载服务端限额配置：{}", yaml.getAbsolutePath());
            return loaded;
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("服务端配置加载/恢复失败：" + yaml.getAbsolutePath(), failure);
        }
    }

    /** 当前不可变文档；未初始化为 null。 */
    public static ConfigDocument document() {
        State current = state;
        return current == null ? null : current.document;
    }

    public static File yamlFile() {
        State current = state;
        return current == null ? null : current.yaml;
    }

    /** 只允许本 schema 的键；仅校验本次修改的范围，不因其它手改越界键而拒绝正常修改。 */
    public static synchronized ConfigDocument commit(ConfigDocument expectedBaseline, Map<ConfigKey<?>, ?> updates)
            throws IOException {
        State previous = requireState();
        if (expectedBaseline != null && previous.document != expectedBaseline) {
            throw new IllegalStateException("服务端配置已变化，请重新读取后再提交");
        }
        ConfigDocument candidate = previous.document.withAll(updates);
        for (ConfigKey<?> key : updates.keySet()) {
            QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.rangeOfPath(key.name());
            ConfigKey<Long> declaration = QzArchitectConfigSchema.keyOfPath(key.name());
            Long value = declaration == null ? null : candidate.get(declaration);
            if (range == null || value == null || !range.contains(value.longValue())) {
                throw new IllegalArgumentException("服务端限额超出允许范围：" + key.name() + " = " + value);
            }
        }
        ConfigDiskRepair.writeAtomically(previous.yaml.toPath(), candidate);
        state = new State(previous.yaml, candidate);
        return candidate;
    }

    /** 运行中严格重载；解析失败保留当前权威和运行态，不在管理员重载时静默重建文件。 */
    public static synchronized ConfigDocument reload() throws IOException {
        State previous = requireState();
        ConfigDocument loaded = ConfigDocument.read(QzArchitectConfigSchema.SCHEMA, previous.yaml.toPath());
        state = new State(previous.yaml, loaded);
        return loaded;
    }

    public static Long longValue(String key) {
        State current = state;
        ConfigKey<Long> declaration = QzArchitectConfigSchema.key(key);
        QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.range(key);
        if (current == null || declaration == null || range == null) {
            return null;
        }
        Long value = current.document.get(declaration);
        if (!range.contains(value.longValue())) {
            QzArchitect.LOG.warn("配置键 {} 的值 {} 超出 [{}, {}]，运行态回落内置默认",
                declaration.name(), value, Long.valueOf(range.min()), Long.valueOf(range.max()));
            return null;
        }
        return value;
    }

    private static State requireState() {
        State current = state;
        if (current == null) {
            throw new IllegalStateException("服务端配置尚未初始化");
        }
        return current;
    }

    private static boolean samePath(File first, File second) {
        try {
            return first.getCanonicalFile().equals(second.getCanonicalFile());
        } catch (IOException failure) {
            return first.getAbsolutePath().equals(second.getAbsolutePath());
        }
    }

    private static final class State {
        final File yaml;
        final ConfigDocument document;

        State(File yaml, ConfigDocument document) {
            this.yaml = yaml;
            this.document = document;
        }
    }
}
