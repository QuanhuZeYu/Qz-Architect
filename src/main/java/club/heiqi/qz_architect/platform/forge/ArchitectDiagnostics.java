package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** 文件工作者负责保存诊断配置；客户端与宿主共享即时发布的不可变快照。 */
public final class ArchitectDiagnostics {

    private static final class Settings {

        final boolean debug, efficiency;
        final long revision, efficiencyRevision;

        Settings(boolean debug, boolean efficiency, long revision, long efficiencyRevision) {
            this.debug = debug;
            this.efficiency = efficiency;
            this.revision = revision;
            this.efficiencyRevision = efficiencyRevision;
        }
    }

    private static volatile Settings settings = new Settings(false, false, 0, 0);
    private static Path file;

    private ArchitectDiagnostics() {}

    public static boolean debugEnabled() {
        return settings.debug;
    }

    public static boolean efficiencyEnabled() {
        return settings.efficiency;
    }

    public static long revision() {
        return settings.revision;
    }

    public static long efficiencyRevision() {
        return settings.efficiencyRevision;
    }

    public static synchronized void initialize(Path path) throws IOException {
        file = path.toAbsolutePath()
            .normalize();
        Properties values = new Properties();
        if (Files.exists(file)) try (InputStream in = Files.newInputStream(file)) {
            values.load(in);
        }
        boolean efficiency = flag(values, "buildEfficiencyProbe");
        settings = new Settings(
            flag(values, "debugProbes"),
            efficiency,
            settings.revision + 1,
            settings.efficiencyRevision + (settings.efficiency == efficiency ? 0 : 1));
    }

    private static boolean flag(Properties values, String key) throws IOException {
        String value = values.getProperty(key, "false")
            .trim();
        if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false"))
            throw new IOException("诊断配置必须为 true/false：" + key);
        return Boolean.parseBoolean(value);
    }

    public static synchronized void save(boolean debug, boolean efficiency, java.util.function.BooleanSupplier active)
        throws IOException {
        if (!active.getAsBoolean()) throw new IOException("诊断配置会话已关闭");
        if (file == null) throw new IOException("诊断配置尚未初始化");
        Files.createDirectories(file.getParent());
        Properties values = new Properties();
        values.setProperty("debugProbes", Boolean.toString(debug));
        values.setProperty("buildEfficiencyProbe", Boolean.toString(efficiency));
        Path staged = Files.createTempFile(file.getParent(), ".qz-architect-settings-", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(staged)) {
                values.store(out, "Qz Architect diagnostics");
            }
            if (!active.getAsBoolean()) throw new IOException("诊断配置会话已关闭");
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Settings previous = settings;
            settings = new Settings(
                debug,
                efficiency,
                previous.revision + 1,
                previous.efficiencyRevision + (previous.efficiency == efficiency ? 0 : 1));
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
