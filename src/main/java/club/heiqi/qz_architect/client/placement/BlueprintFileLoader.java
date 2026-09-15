package club.heiqi.qz_architect.client.placement;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

/** Lists and strictly reads direct QZBP children of the Architect blueprint directory. */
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
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.qzbp")) {
            for (Path candidate : stream) {
                Path normalized = candidate.toAbsolutePath().normalize();
                if (!directory.equals(normalized.getParent())
                    || Files.isSymbolicLink(normalized)
                    || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                BasicFileAttributes attributes = Files.readAttributes(
                    normalized, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                entries.add(new Entry(
                    normalized, attributes.size(), attributes.lastModifiedTime().toMillis(),
                    readHeaderOrNull(normalized)));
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

    public LoadedBlueprint load(Entry entry) throws IOException {
        Objects.requireNonNull(entry, "entry");
        Path path = entry.getPath().toAbsolutePath().normalize();
        if (!directory.equals(path.getParent())
            || Files.isSymbolicLink(path)
            || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Blueprint file is no longer a direct regular child of the blueprint directory");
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
     * <p>头部损坏、name 非法或文件不再是直属普通文件时抛 {@link IOException}。</p>
     */
    public BlueprintHeader readHeader(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        Path normalized = path.toAbsolutePath().normalize();
        if (!directory.equals(normalized.getParent())
            || Files.isSymbolicLink(normalized)
            || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Blueprint file is not a direct regular child of the blueprint directory");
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
        private final BlueprintHeader header;

        private Entry(Path path, long byteLength, long lastModifiedMillis, BlueprintHeader header) {
            this.path = path;
            this.byteLength = byteLength;
            this.lastModifiedMillis = lastModifiedMillis;
            this.header = header;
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
