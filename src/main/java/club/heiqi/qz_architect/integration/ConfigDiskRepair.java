package club.heiqi.qz_architect.integration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import club.heiqi.config.Config;
import club.heiqi.config.ConfigException;
import club.heiqi.config.ConfigNode;
import club.heiqi.config.MutableConfig;
import club.heiqi.config.runtime.ConfigManager;
import club.heiqi.config.schema.ConfigSchema;
import club.heiqi.config.schema.FieldSpec;
import club.heiqi.config.schema.FieldType;
import club.heiqi.config.schema.IntegerCodec;
import club.heiqi.qz_architect.QzArchitect;

/**
 * 配置文件的磁盘级修复：坏文件备份 + INTEGER 键的逐键回落（server-safe，零 MC / LWJGL / UILib UI 依赖）。
 *
 * <h3>为什么需要逐键修复</h3>
 * <p>INTEGER 字段的 disk 读是严格 fail-closed：磁盘上「不是整数值」的值（小数、超出 64 位域、错型）会让
 * UILib 的 {@code Authority.load} 整份抛 {@link ConfigException}。若把这种失败直接交给「备份 + 用默认值重建」
 * 的整份恢复链，同一文件里其它键的合法手改值会被一起换成默认值——而本仓读值路径承诺的是
 * 「非法值逐键回落、不牵连其它键」。{@link #repairInvalidIntegers} 因此只把这些键换成各自的 schema 默认值、
 * 其它键一字不动，再重新加载；改前必定先把原文件备份成 {@code <文件名>.broken-<yyyyMMdd-HHmmss>}，
 * 运维能追回自己写的原文，日志逐键给出「原值 → 默认值」。</p>
 *
 * <h3>边界</h3>
 * <p>只有「YAML 语法可解析、且至少有一个 INTEGER 键判读失败」时才动文件。语法错误、section 形态错、
 * 非 INTEGER 键错型，以及修复后仍加载失败的情形，都返回 {@code null} 交给调用方的整份恢复链。
 * 缺失的键不算非法值（缺失本来就取 schema 默认）。</p>
 */
public final class ConfigDiskRepair {

    /** 备份名的中缀；完整形态见 {@link #backup(File)}。 */
    private static final String BROKEN_BACKUP_INFIX = ".broken-";

    private ConfigDiskRepair() {}

    /**
     * 把「不是整数值」的 INTEGER 键逐键换成默认值后重新加载。
     *
     * @param yaml   加载失败的 YAML 文件
     * @param schema 该文件的 schema；只有 INTEGER 字段参与修复
     * @return 修复并加载成功的 manager；没有可修键、备份或重写失败、修复后仍加载失败时为 null
     */
    public static ConfigManager repairInvalidIntegers(File yaml, ConfigSchema schema) {
        if (yaml == null || schema == null || !yaml.isFile()) {
            return null;
        }
        MutableConfig disk;
        ConfigNode root;
        try {
            disk = Config.loadMutable(yaml);
            root = disk.asImmutable();
        } catch (ConfigException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        }
        List<String> broken = invalidIntegerPaths(root, schema);
        if (broken.isEmpty()) {
            return null;
        }
        File backup;
        try {
            backup = backup(yaml);
        } catch (IOException e) {
            QzArchitect.LOG.error("Cannot back up {} before repairing non-integer config fields",
                    yaml.getAbsolutePath(), e);
            return null;
        }
        for (String path : broken) {
            FieldSpec field = schema.field(path);
            disk.set(path, field.defaultValue());
            QzArchitect.LOG.error("Config field {} on disk is not an integer value for its INTEGER type (disk: {}); "
                    + "replaced it with the schema default {} and left the other keys untouched (backup: {})",
                    path, diskText(root, path), field.defaultValue(), backup.getAbsolutePath());
        }
        try {
            disk.save();
        } catch (ConfigException e) {
            QzArchitect.LOG.error("Cannot rewrite {} while repairing non-integer config fields",
                    yaml.getAbsolutePath(), e);
            return null;
        }
        try {
            return ConfigManager.bootstrap(yaml, schema);
        } catch (ConfigException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 把坏文件改名为唯一备份：{@code <文件名>.broken-<yyyyMMdd-HHmmss>}，同一秒内重名时追加 {@code -2}、{@code -3}。
     *
     * <p>备份走同目录改名（{@code Files.move}），备份文件就是原文件本体，不存在半截拷贝。</p>
     *
     * @param yaml 要备份的文件
     * @return 备份文件
     * @throws IOException 改名失败（源文件不是普通文件、磁盘或权限问题）
     */
    public static File backup(File yaml) throws IOException {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        File parent = yaml.getAbsoluteFile().getParentFile();
        String base = yaml.getName() + BROKEN_BACKUP_INFIX + stamp;
        File target = new File(parent, base);
        for (int index = 2; target.exists(); index++) {
            target = new File(parent, base + "-" + index);
        }
        Files.move(yaml.toPath(), target.toPath());
        return target;
    }

    /** 收集磁盘上「存在且不是整数值」的 INTEGER 字段全路径（保序）。 */
    private static List<String> invalidIntegerPaths(ConfigNode root, ConfigSchema schema) {
        List<String> broken = new ArrayList<String>();
        for (FieldSpec field : schema.allFields()) {
            if (field.type() != FieldType.INTEGER) {
                continue;
            }
            ConfigNode node = root == null ? null : root.get(field.path());
            if (node == null || node.isNull()) {
                continue;
            }
            if (IntegerCodec.readNumberNode(node) == null) {
                broken.add(field.path());
            }
        }
        return broken;
    }

    /** 磁盘原值的诊断文本；只在「判读失败」分支使用，读不到时给占位符。 */
    private static String diskText(ConfigNode root, String path) {
        ConfigNode node = root == null ? null : root.get(path);
        if (node == null) {
            return "<absent>";
        }
        String text = node.asString();
        return text == null ? "<unreadable>" : text;
    }
}
