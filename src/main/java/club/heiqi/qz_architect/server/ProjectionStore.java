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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionCodec;
import club.heiqi.qz_architect.blueprint.projection.UnsupportedProjectionVersionException;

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
 *
 * <p><b>版本不符不隔离</b>：存档格式版本不受支持时（{@link UnsupportedProjectionVersionException}）文件
 * 本身没有损坏，只是不属于当前这一套权威定义：<b>保留原路径、拒绝加载、不补算、不迁移、不删除</b>，
 * 每次启动重报一条带处置指引的 WARN（代价明知，见 {@code readOne}）。代价的另一面是它仍占着自己的 id，
 * 因此分配新 id 必须把 {@link #occupiedIds} 算进去，否则 {@code REPLACE_EXISTING} 会覆盖这份存档。</p>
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
        // 被拒版本的文件不进投影表，但装载结束必须能把"拒绝了几份、各自文件名与版本"对应到文件报出来。
        List<String> refusedVersions = new ArrayList<String>();
        for (Path file : files) {
            Projection projection = readOne(file, refusedVersions);
            if (projection != null) {
                projections.add(projection);
            }
        }
        if (!refusedVersions.isEmpty()) {
            QzArchitect.LOG.warn("Refused " + refusedVersions.size()
                + " blueprint projection file(s) whose save format version is not supported;"
                + " the files were left in place and are not loaded: " + refusedVersions);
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

    /**
     * 扫描投影目录里被占用的投影 id（<b>只读文件名，不解内容</b>）。
     *
     * <p><b>为什么必须有</b>：H5 拒档留在原路径却不参与"成功加载"集合。若新 id 只由成功加载的投影推算，
     * 新建的同 id 投影会以 {@code REPLACE_EXISTING} 覆盖掉那份承诺不动的存档——这是数据破坏，
     * 属阻断级防线（Q11）。文件名即投影 id，因此占用判据必须来自文件名本身，与内容能否解码无关。</p>
     *
     * <p><b>判据与 {@link #loadAll} 同源</b>：{@code endsWith(SUFFIX)}。隔离件
     * {@code <id>.qzproj.broken-<时间戳>} 与残留临时件 {@code <id>.qzproj.tmp} 都不以它结尾，故不计入
     * （隔离后原路径已空出，id 可安全复用）。后缀之前必须全是数字：非数字前缀（用户误放的
     * {@code foo.qzproj}）按损坏类处理、不计入；解析出的 id 非正或溢出 {@code long} 同样不计入并记 WARN，
     * 不允许靠回绕去覆盖文件。</p>
     *
     * @param worldDirectory 世界存档目录；null 或目录不存在时返回空集
     * @return 被占用的投影 id
     */
    public static Set<Long> occupiedIds(File worldDirectory) {
        Set<Long> occupied = new HashSet<Long>();
        Path directory = directoryOf(worldDirectory);
        if (directory == null || !Files.isDirectory(directory)) {
            return occupied;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path file : stream) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                Long id = occupiedIdOf(file.getFileName().toString());
                if (id != null) {
                    occupied.add(id);
                }
            }
        } catch (IOException failure) {
            // 扫描失败时返回已收集到的部分：宁可少算（分配 id 时还有 exists 路径兜底再拦一次），
            // 也不能因为一次 IO 失败就放行新 id。
            QzArchitect.LOG.warn("Could not list the blueprint projection directory " + directory
                + " to collect occupied projection ids", failure);
        }
        return occupied;
    }

    /**
     * @param worldDirectory 世界存档目录；null 或目录不存在时返回 0
     * @return 目录里被占用的最大投影 id（没有占用时为 0，新 id 从 1 起分配）
     */
    public static long highestOccupiedId(File worldDirectory) {
        long highest = 0L;
        for (Long id : occupiedIds(worldDirectory)) {
            highest = Math.max(highest, id.longValue());
        }
        return highest;
    }

    /**
     * 目标投影文件在当前世界目录里是否已存在（分配 id 时的<b>路径兜底</b>）。
     *
     * <p>占用扫描可能漏（扫描后目录被外部改动、或扫描本身失败），因此分配 id 时必须能在写盘前再问一次
     * 路径本身。{@code REPLACE_EXISTING} 仍然保留——它服务的是"同一 id 的正常重写"，
     * 不该被用来覆盖一份从未被本服务器加载的存档。</p>
     *
     * @param worldDirectory 世界存档目录
     * @param projectionId   候选投影 id
     * @return 文件已存在则为 true；世界目录为 null 或 id 非正时为 false
     */
    public static boolean exists(File worldDirectory, long projectionId) {
        Path directory = directoryOf(worldDirectory);
        if (directory == null || projectionId <= 0L) {
            return false;
        }
        return Files.exists(directory.resolve(projectionId + SUFFIX));
    }

    /**
     * 把投影文件名解析成占用 id。
     *
     * @return 占用 id；名字不以 {@link #SUFFIX} 结尾、后缀前不是纯数字、或 id 非正/溢出 {@code long} 时返回 null
     */
    private static Long occupiedIdOf(String name) {
        if (name == null || !name.endsWith(SUFFIX)) {
            return null;
        }
        String digits = name.substring(0, name.length() - SUFFIX.length());
        if (digits.isEmpty()) {
            return null;
        }
        for (int index = 0; index < digits.length(); index++) {
            char character = digits.charAt(index);
            if (character < '0' || character > '9') {
                // 非数字前缀（如 foo.qzproj）归"损坏"类，不计入占用，也不因内容版本旧而获得 H5 豁免。
                return null;
            }
        }
        long id;
        try {
            id = Long.parseLong(digits);
        } catch (NumberFormatException overflow) {
            QzArchitect.LOG.warn("Projection file name holds an id beyond the long range and was ignored"
                + " for occupancy: " + name);
            return null;
        }
        if (id <= 0L) {
            QzArchitect.LOG.warn("Projection file name holds a non-positive id and was ignored for occupancy: "
                + name);
            return null;
        }
        return Long.valueOf(id);
    }

    /**
     * 读一份投影文件。
     *
     * <p><b>两类失败走两条路</b>：版本不符不是损坏——文件一个字节都没坏，只是不属于当前这一套权威定义；
     * 因此<b>不改名、不隔离、保留原路径</b>，只在日志里给出可操作指引（每次启动重报是 Q13 明确接受的
     * 代价：玩家须自行处置，本服务器不写"已报告"磁盘标记）。其余解码失败与读取失败照旧隔离改名。</p>
     *
     * @param refusedVersions 收集"被拒版本"的可读描述（文件名 + 实际版本 + 当前支持版本），供装载汇总日志
     */
    private static Projection readOne(Path file, List<String> refusedVersions) {
        try {
            Long fileId = occupiedIdOf(file.getFileName().toString());
            if (fileId == null) {
                throw new IOException("Projection file name does not contain a positive id");
            }
            byte[] data = Files.readAllBytes(file);
            Projection projection = ProjectionCodec.decode(data);
            if (projection.getBounds() != null) {
                club.heiqi.qz_architect.integration.minecraft.MinecraftWorldDomain.current()
                    .requireContains(projection.getBounds());
            }
            // 文件名是分配器的占用真源，正文 id 不一致会让后续保存写入另一份资产。
            if (projection.getId() != fileId.longValue()) {
                throw new IOException("Projection id does not match its file name");
            }
            return projection;
        } catch (UnsupportedProjectionVersionException unsupported) {
            // WARN 四要素缺一不可：投影 id（即文件名）、实际 version、当前支持 version、可操作处置指引。
            QzArchitect.LOG.warn("Blueprint projection " + file.getFileName()
                + " was NOT loaded: unsupported save format version " + unsupported.getActualVersion()
                + " (this server only supports version " + unsupported.getSupportedVersion()
                + "). The file is intact and was NOT deleted or renamed (only corrupted files are quarantined);"
                + " move it out of the projections directory if you want to keep it, otherwise this server will"
                + " keep refusing it at every startup. Path: " + file);
            refusedVersions.add(file.getFileName() + " [version " + unsupported.getActualVersion()
                + ", supported " + unsupported.getSupportedVersion() + "]");
            return null;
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
