package club.heiqi.qz_architect.client.placement;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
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
                entries.add(new Entry(normalized, Files.size(normalized), readHeaderNameOrNull(normalized)));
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
     * 轻量读取 QZBP 头部的显示名（只解析 MAGIC/version/id/name/尺寸，不消费 cell 区）。
     * 头部损坏、name 非法或文件不再是直属普通文件时抛 {@link IOException}。
     */
    public String readHeaderName(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        Path normalized = path.toAbsolutePath().normalize();
        if (!directory.equals(normalized.getParent())
            || Files.isSymbolicLink(normalized)
            || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Blueprint file is not a direct regular child of the blueprint directory");
        }
        try (InputStream input = new BufferedInputStream(Files.newInputStream(normalized))) {
            BlueprintHeader header = QzbpCodec.readHeader(input, PlacementBlueprints.decodePolicy());
            return header.getName();
        }
    }

    public Path getDirectory() {
        return directory;
    }

    private String readHeaderNameOrNull(Path path) {
        try {
            return readHeaderName(path);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    public static final class Entry {

        private final Path path;
        private final long byteLength;
        private final String displayName;

        private Entry(Path path, long byteLength, String displayName) {
            this.path = path;
            this.byteLength = byteLength;
            this.displayName = displayName;
        }

        public Path getPath() {
            return path;
        }

        public String getFileName() {
            return path.getFileName().toString();
        }

        public long getByteLength() {
            return byteLength;
        }

        /**
         * 头部显示名（{@code BlueprintHeader.name}）；头部读取失败时为 {@code null}，UI 应回退文件名。
         */
        public String getDisplayName() {
            return displayName;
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
