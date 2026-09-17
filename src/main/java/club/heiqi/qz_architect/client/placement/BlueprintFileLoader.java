package club.heiqi.qz_architect.client.placement;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.client.capture.BlueprintPaths;

/**
 * Lists and strictly reads the QZBP files of the Architect blueprint directory.
 *
 * <p>列举范围 = 根目录直属文件 + <b>一层</b>分组子目录内的文件（路径规则见 {@link BlueprintPaths}）：
 * 玩家手工把蓝图归进子目录之后，档案界面照样列得出来、管得了。</p>
 */
public final class BlueprintFileLoader {

    private final Path directory;

    public BlueprintFileLoader(Path gameDirectory) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        directory = gameDirectory.resolve("qz_architect").resolve("blueprints").toAbsolutePath().normalize();
    }

    public List<Entry> list() throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return Collections.emptyList();
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) {
            throw new IOException("Blueprint path is not a regular directory: " + directory);
        }

        List<Entry> entries = new ArrayList<Entry>();
        collectInto(entries, directory);
        // 一层分组：只下探真实目录（符号链接不算），不再更深——分组刻意不做嵌套。
        try (DirectoryStream<Path> groups = Files.newDirectoryStream(directory)) {
            for (Path group : groups) {
                if (Files.isSymbolicLink(group) || !Files.isDirectory(group, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                collectGroup(entries, group);
            }
        }
        Collections.sort(entries, new Comparator<Entry>() {

            @Override
            public int compare(Entry first, Entry second) {
                int insensitive = first.getFileName().toLowerCase(Locale.ROOT)
                    .compareTo(second.getFileName().toLowerCase(Locale.ROOT));
                return insensitive != 0 ? insensitive : first.getFileName().compareTo(second.getFileName());
            }
        });
        return Collections.unmodifiableList(entries);
    }

    /**
     * 收集一个分组内的蓝图。
     *
     * <p>分组不可读（权限、I/O 错误、列举途中被删）只跳过该分组。加分组之前根目录下的子目录根本
     * 不会被打开，所以「某个子目录读不了」从来不挡档案界面；下探之后若让异常一路上抛，一个坏分组
     * 就会让整份档案打不开——那是本批新引入的可用性回归。根目录自身列举失败仍照旧上抛。</p>
     */
    private void collectGroup(List<Entry> entries, Path group) {
        try {
            collectInto(entries, group);
        } catch (IOException failure) {
            QzArchitect.LOG.warn("Skipping unreadable blueprint group: {}", group, failure);
        }
    }

    /**
     * 收集某个目录<b>直属</b>的蓝图文件（不递归）。
     *
     * <p>候选必须落在允许范围内（见 {@link BlueprintPaths}）：一层分组由 {@link #list()} 单独下探，
     * 这里只管「某目录直属的普通文件」，符号链接与非普通文件跳过。</p>
     */
    private void collectInto(List<Entry> entries, Path parent) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(parent, "*.qzbp")) {
            for (Path candidate : stream) {
                Path normalized = candidate.toAbsolutePath().normalize();
                if (!BlueprintPaths.isInside(directory, normalized)
                    || Files.isSymbolicLink(normalized)
                    || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                BasicFileAttributes attributes = Files.readAttributes(
                    normalized, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                entries.add(new Entry(
                    normalized,
                    attributes.size(),
                    attributes.lastModifiedTime().toMillis(),
                    BlueprintPaths.groupOf(directory, normalized),
                    readHeaderOrNull(normalized)));
            }
        }
    }

    public LoadedBlueprint load(Entry entry) throws IOException {
        Objects.requireNonNull(entry, "entry");
        Path path;
        try {
            path = BlueprintPaths.requireInside(directory, entry.getPath(), "Blueprint file to load");
        } catch (IllegalArgumentException | NoSuchFileException failure) {
            throw new IOException("Blueprint file is no longer a regular file inside the blueprint directory", failure);
        }
        long size = Files.size(path);
        if (size <= 0) {
            throw new IOException("Blueprint file is empty");
        }
        if (size > Integer.MAX_VALUE) {
            throw new IOException("Blueprint file cannot fit in a Java byte array");
        }
        byte[] qzbp = Files.readAllBytes(path);
        if (qzbp.length != size) {
            throw new IOException("Blueprint file changed while it was being read");
        }
        Blueprint blueprint = PlacementBlueprints.decode(qzbp);
        return new LoadedBlueprint(path, qzbp, blueprint);
    }

    /**
     * 轻量读取 QZBP 头部（只解析 MAGIC/version/id/name/尺寸，不消费 cell 区）。
     *
     * <p>档案列表需要尺寸列，故返回整个 header 而不是单个显示名；调用方拿到的 header 是
     * 解码期快照，文件随后被改名/覆盖时它不会自动失效——列表刷新时重新 {@link #list()} 即可。</p>
     *
     * <p>头部损坏、name 非法或文件不再落在蓝图目录范围内（直属或一层分组）时抛 {@link IOException}。</p>
     */
    public BlueprintHeader readHeader(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        Path normalized;
        try {
            normalized = BlueprintPaths.requireInside(directory, path, "Blueprint header source");
        } catch (IllegalArgumentException | NoSuchFileException failure) {
            throw new IOException("Blueprint file is not a regular file inside the blueprint directory", failure);
        }
        try (InputStream input = new BufferedInputStream(Files.newInputStream(normalized))) {
            return QzbpCodec.readHeader(input, PlacementBlueprints.decodePolicy());
        }
    }

    public Path getDirectory() {
        return directory;
    }

    private BlueprintHeader readHeaderOrNull(Path path) {
        try {
            return readHeader(path);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    public static final class Entry {

        private final Path path;
        private final long byteLength;
        private final long lastModifiedMillis;
        private final String group;
        private final BlueprintHeader header;

        private Entry(
            Path path, long byteLength, long lastModifiedMillis, String group, BlueprintHeader header) {
            this.path = path;
            this.byteLength = byteLength;
            this.lastModifiedMillis = lastModifiedMillis;
            this.group = group;
            this.header = header;
        }

        /** @return 分组（一层子目录）名；未分组为 {@code null} */
        public String getGroup() {
            return group;
        }

        /**
         * 稳定标识 = 绝对规范化路径。
         *
         * <p>列表行按本值做 keyed 复用：刷新后未变化的文件复用原行，只有增删改名才动节点，
         * 因此「重命名后列表不跳」不依赖额外的位置记忆。</p>
         */
        public Path getPath() {
            return path;
        }

        public String getFileName() {
            return path.getFileName().toString();
        }

        public long getByteLength() {
            return byteLength;
        }

        /** 文件最后修改时间（epoch 毫秒，取自 {@code BasicFileAttributes}）。 */
        public long getLastModifiedMillis() {
            return lastModifiedMillis;
        }

        /**
         * 头部快照（含显示名与 {@code sizeX/Y/Z}）；头部读取失败时为 {@code null}。
         *
         * <p>为 null 时 UI 必须回退「文件名 + 未知尺寸」，不得把 null 当成空蓝图。</p>
         */
        public BlueprintHeader getHeader() {
            return header;
        }

        /** 头部显示名；头部读取失败时为 {@code null}，UI 应回退文件名。 */
        public String getDisplayName() {
            return header == null ? null : header.getName();
        }
    }

    public static final class LoadedBlueprint {

        private final Path path;
        private final byte[] qzbp;
        private final Blueprint blueprint;

        private LoadedBlueprint(Path path, byte[] qzbp, Blueprint blueprint) {
            this.path = path;
            this.qzbp = qzbp.clone();
            this.blueprint = blueprint;
        }

        public Path getPath() {
            return path;
        }

        public String getFileName() {
            return path.getFileName().toString();
        }

        public byte[] getQzbp() {
            return qzbp.clone();
        }

        public Blueprint getBlueprint() {
            return blueprint;
        }
    }
}
