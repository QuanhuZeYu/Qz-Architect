package club.heiqi.qz_architect.integration;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.uilib.ui.config.ConfigCodec;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigException;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.config.ConfigSchema;

/**
 * 本仓配置文件边界：精确 long、逐键整数修复、原文件备份与原子替换；不持有状态域或客户端资源。
 * YAML 语法、结构和注释始终交给 UILib，禁止另建一套解析器或旧 manager 兼容层。
 */
public final class ConfigDiskRepair {

    /** UILib 内置 INTEGER 是 int；本仓限额允许 long，并接受数值等于整数的 YAML 指数/小数形式。 */
    public static final ConfigCodec<Long> INTEGER = new ConfigCodec<Long>() {
        @Override
        public Long read(Object value, String path) {
            if (!(value instanceof Number)) {
                throw new ConfigException(path, "需要 64 位整数值");
            }
            try {
                return Long.valueOf(new BigDecimal(value.toString()).longValueExact());
            } catch (ArithmeticException | NumberFormatException failure) {
                ConfigException invalid = new ConfigException(path, "需要精确的 64 位整数值");
                invalid.initCause(failure);
                throw invalid;
            }
        }

        @Override
        public Object write(Long value) {
            return snapshot(value);
        }

        @Override
        public Long snapshot(Long value) {
            return Objects.requireNonNull(value, "value");
        }
    };

    private ConfigDiskRepair() {}

    /** 首启写默认；加载失败先逐键修整数，再备份原文件并整份重建。任何恢复 I/O 失败都上抛。 */
    public static ConfigDocument loadOrRecover(File yaml, ConfigSchema schema) throws IOException {
        if (!yaml.exists() || yaml.isFile() && yaml.length() == 0L) {
            ConfigDocument defaults = ConfigDocument.defaults(schema);
            writeAtomically(yaml.toPath(), defaults);
            return defaults;
        }
        try {
            return ConfigDocument.read(schema, yaml.toPath());
        } catch (ConfigException failure) {
            ConfigDocument repaired;
            try {
                repaired = repairInvalidIntegers(yaml, schema);
            } catch (IOException repairFailure) {
                throw recoveryFailure(yaml, failure, repairFailure);
            }
            if (repaired != null) {
                return repaired;
            }
            File backup;
            try {
                backup = backup(yaml);
            } catch (IOException backupFailure) {
                throw recoveryFailure(yaml, failure, backupFailure);
            }
            QzArchitect.LOG.error("配置 {} 加载失败（{}）；原文件已备份到 {}，重建默认值",
                yaml.getAbsolutePath(), failure.getMessage(), backup.getAbsolutePath());
            ConfigDocument defaults = ConfigDocument.defaults(schema);
            try {
                writeAtomically(yaml.toPath(), defaults);
                return defaults;
            } catch (IOException | RuntimeException rebuildFailure) {
                IOException combined = new IOException("配置恢复失败：原加载错误为 " + failure.getMessage()
                    + "；原文件保留于 " + backup.getAbsolutePath() + "；默认值重建失败", rebuildFailure);
                combined.addSuppressed(failure);
                throw combined;
            }
        }
    }

    private static IOException recoveryFailure(File yaml, ConfigException loadFailure, IOException recoveryFailure) {
        IOException combined = new IOException("配置 " + yaml.getAbsolutePath() + " 加载失败（"
            + loadFailure.getMessage() + "），恢复也失败（" + recoveryFailure.getMessage() + "）", recoveryFailure);
        combined.addSuppressed(loadFailure);
        return combined;
    }

    /**
     * 仅放宽本仓 INTEGER codec 读取，收集非法键并替换各自默认值；其余结构/字段继续由正式 schema 校验。
     * 全文重新验证成功才备份和落盘；备份失败不得覆盖原文件，备份成功后也永不删除备份。
     * 不可修的语法、未知键、区块或布尔错型返回 null，交整份恢复；恢复 I/O 失败必须上抛。
     */
    public static ConfigDocument repairInvalidIntegers(File yaml, ConfigSchema schema) throws IOException {
        if (yaml == null || schema == null || !yaml.isFile()) {
            return null;
        }
        Map<String, String> broken = new LinkedHashMap<String, String>();
        List<ConfigKey<?>> repairKeys = new ArrayList<ConfigKey<?>>();
        for (ConfigKey<?> key : schema.keys()) {
            repairKeys.add(repairKey(key, broken));
        }
        ConfigDocument candidate;
        try {
            ConfigSchema repairSchema = ConfigSchema.of(repairKeys.toArray(new ConfigKey<?>[repairKeys.size()]));
            ConfigDocument repaired = ConfigDocument.read(repairSchema, yaml.toPath());
            if (broken.isEmpty()) {
                return null;
            }
            StringWriter encoded = new StringWriter();
            repaired.write(encoded);
            // 临时声明仅用于采集损坏值；发布的文档必须使用原 schema 的 key 实例身份。
            candidate = ConfigDocument.read(schema, new StringReader(encoded.toString()), yaml.getAbsolutePath());
        } catch (ConfigException failure) {
            return null;
        }
        File backup = backup(yaml);
        try {
            writeAtomically(yaml.toPath(), candidate);
        } catch (IOException | RuntimeException failure) {
            throw new IOException("逐键修复落盘失败；原文件仍保留于 " + backup.getAbsolutePath(), failure);
        }
        for (Map.Entry<String, String> entry : broken.entrySet()) {
            QzArchitect.LOG.error("配置键 {} 不是精确 long，已逐键修复 {}；其它合法键保留，原文件备份：{}",
                entry.getKey(), entry.getValue(), backup.getAbsolutePath());
        }
        return candidate;
    }

    private static <T> ConfigKey<T> repairKey(ConfigKey<T> key, Map<String, String> broken) {
        if (key.codec() != INTEGER) {
            return key;
        }
        ConfigCodec<T> tolerant = new ConfigCodec<T>() {
            @Override
            public T read(Object value, String path) {
                try {
                    return key.codec().read(value, path);
                } catch (ConfigException failure) {
                    broken.put(path, String.valueOf(value) + " → " + key.defaultValue());
                    return key.defaultValue();
                }
            }

            @Override
            public Object write(T value) {
                return key.codec().write(value);
            }

            @Override
            public T snapshot(T value) {
                return key.codec().snapshot(value);
            }
        };
        ConfigKey<T> repaired = new ConfigKey<T>(key.name(), tolerant, key.defaultValue());
        return key.comment() == null ? repaired : repaired.withComment(key.comment());
    }

    /** 原文移入同目录唯一备份；调用者不得把该备份当临时文件清理。 */
    public static File backup(File yaml) throws IOException {
        if (!yaml.isFile()) {
            throw new IOException("不是可备份的普通配置文件：" + yaml.getAbsolutePath());
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        File parent = yaml.getAbsoluteFile().getParentFile();
        String base = yaml.getName() + ".broken-" + stamp;
        File target = new File(parent, base);
        for (int index = 2; target.exists(); index++) {
            target = new File(parent, base + "-" + index);
        }
        Files.move(yaml.toPath(), target.toPath());
        return target;
    }

    /** 完整内存编码 → 同目录临时文件 → 原子替换；失败不发布文档，不降级为截断式写入。 */
    public static void writeAtomically(Path target, ConfigDocument candidate) throws IOException {
        StringWriter encoded = new StringWriter();
        candidate.write(encoded);
        Path absolute = target.toAbsolutePath();
        Path temporary = Files.createTempFile(absolute.getParent(), absolute.getFileName() + ".", ".tmp");
        try {
            Files.write(temporary, encoded.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                QzArchitect.LOG.warn("配置临时文件清理失败：{}", temporary, cleanupFailure);
            }
        }
    }
}
