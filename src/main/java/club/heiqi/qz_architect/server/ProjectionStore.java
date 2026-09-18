package club.heiqi.qz_architect.server;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionCodec;

/**
 * 投影的世界存档级存储：{@code <worldDirectory>/qz_architect/projections/<id>.qzproj}。
 *
 * <p><b>一个投影一份文件</b>（蓝图 §4.3）：投影是玩家资产，单文件损坏只损失那一份；若是"全部投影一个文件"，
 * 一次写坏就丢掉整个投影表。文件名即投影 id，加载时不需要读内容就能定位。</p>
 *
 * <p><b>为什么不用 {@code WorldSavedData}</b>：与 {@link club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore}
 * 同一条理由——独立文件在写入当刻即落盘，不依赖随后是否真的走到世界保存，也不依赖 MapStorage 的装载、
 * 脏标记与存档格式（投影必须能在重启后独立重建）。</p>
 *
 * <p><b>写入是原子换名</b>：先写同名 {@code .tmp}，再原子改名覆盖目标。中途掉电最坏留下一个残留 tmp，
 * 不会出现"半份投影文件"被下次启动读成真投影。</p>
 *
 * <p><b>损坏即隔离</b>：读不动的投影文件改名为 {@code <id>.qzproj.broken-<时间戳>} 并记 WARN，
 * 然后跳过——不隔离的话每次启动都会重读同一个坏文件、刷同一条 WARN，而它永远不会被修复。</p>
 */
public final class ProjectionStore {

    private static final String DIRECTORY_NAME = "qz_architect";
    private static final String PROJECTIONS_DIRECTORY = "projections";
    private static final String SUFFIX = ".qzproj";
    private static final String TEMP_SUFFIX = ".qzproj.tmp";

    private ProjectionStore() {}

    /**
     * 读取全部投影。
     *
     * @param worldDirectory 世界存档目录；null 表示取不到（返回空表并记 WARN）
     * @return 按投影 id 升序排列的投影
     */
    public static List<Projection> loadAll(File worldDirectory) {
        Path directory = directoryOf(worldDirectory);
        if (directory == null) {
            QzArchitect.LOG.warn("Blueprint projections have no world directory to load from");
            return Collections.emptyList();
        }
        if (!Files.isDirectory(directory)) {
            return Collections.emptyList();
        }
        List<Path> files = new ArrayList<Path>();
        // 投影文件都在同一层目录里（一份投影一个文件），不需要递归遍历：只扫一层，
        // 既省掉文件树遍历的复杂度，也不会把用户误放进子目录的东西当成投影读进来。
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path file : stream) {
                if (Files.isRegularFile(file) && file.getFileName().toString().endsWith(SUFFIX)) {
                    files.add(file);
                }
            }
        } catch (IOException failure) {
            QzArchitect.LOG.warn("Could not list the blueprint projection directory " + directory, failure);
            return Collections.emptyList();
        }
        Collections.sort(files);
        List<Projection> projections = new ArrayList<Projection>(files.size());
        for (Path file : files) {
            Projection projection = readOne(file);
            if (projection != null) {
                projections.add(projection);
            }
        }
        projections.sort((left, right) -> Long.compare(left.getId(), right.getId()));
        return projections;
    }

    /**
     * 落盘一份投影（原子换名）。
     *
     * @return 是否写盘成功
     */
    public static boolean save(File worldDirectory, Projection projection) {
        Path directory = directoryOf(worldDirectory);
        if (directory == null || projection == null) {
            return false;
        }
        Path target = directory.resolve(projection.getId() + SUFFIX);
        Path temporary = directory.resolve(projection.getId() + TEMP_SUFFIX);
        try {
            Files.createDirectories(directory);
            byte[] data = ProjectionCodec.encode(projection);
            Files.write(temporary, data);
            try {
                Files.move(
                    temporary,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                // 文件系统不支持原子改名时退化为普通覆盖：此时"原子"退化成"尽量短的重命名窗口"，
                // 比"直接覆写目标文件"仍然安全（覆写期间掉电会留下半份真投影文件）
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not persist blueprint projection " + projection.getId(), failure);
            removeQuietly(temporary);
            return false;
        }
    }

    /**
     * 删除一份投影的存档。
     *
     * @return 是否删成功（文件本来就不存在也算成功）
     */
    public static boolean delete(File worldDirectory, long projectionId) {
        Path directory = directoryOf(worldDirectory);
        if (directory == null) {
            return false;
        }
        Path target = directory.resolve(projectionId + SUFFIX);
        try {
            Files.deleteIfExists(target);
            return true;
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not delete blueprint projection file " + target, failure);
            return false;
        }
    }

    /**
     * @param worldDirectory 世界存档目录
     * @return 投影目录；世界目录为 null 时返回 null
     */
    public static Path directoryOf(File worldDirectory) {
        if (worldDirectory == null) {
            return null;
        }
        return worldDirectory.toPath().resolve(DIRECTORY_NAME).resolve(PROJECTIONS_DIRECTORY);
    }

    private static Projection readOne(Path file) {
        try {
            byte[] data = Files.readAllBytes(file);
            return ProjectionCodec.decode(data);
        } catch (IOException | RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Could not read blueprint projection file " + file, failure);
            quarantine(file);
            return null;
        }
    }

    private static void quarantine(Path file) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        String name = file.getFileName().toString();
        try {
            Files.move(
                file,
                file.resolveSibling(name + ".broken-" + stamp),
                StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Could not quarantine the unreadable projection file " + file, failure);
        }
    }

    private static void removeQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Could not remove the temporary projection file " + file, failure);
        }
    }
}
