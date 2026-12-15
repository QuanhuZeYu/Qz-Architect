package club.heiqi.qz_architect.core.model;

import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import club.heiqi.qz_architect.core.library.BlueprintFileName;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 一次后台任务独占。归档解出的文件由归档持有，读取蓝图的会话须先关闭。 */
public final class ModelFiles implements Closeable, Function<BlueprintIdentity, Path> {
    private static final String EXTENSION = ".qzmodel";

    private final Function<BlueprintIdentity, Path> library;
    private final Map<Path, ModelArchive> archives = new LinkedHashMap<>();
    private final Map<BlueprintIdentity, Path> resolved = new HashMap<>();
    private final BooleanSupplier active;
    private boolean closed;

    public ModelFiles(Function<BlueprintIdentity, Path> library, List<Path> archives, BooleanSupplier active) {
        this.library = Objects.requireNonNull(library);
        this.active = Objects.requireNonNull(active);
        for (Path file : archives) {
            this.archives.put(file, null);
        }
    }

    private void check() throws InterruptedIOException {
        if (closed || !active.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("模型文件任务已结束");
        }
    }

    @Override
    public Path apply(BlueprintIdentity identity) {
        try {
            check();
            if (!resolved.containsKey(identity)) {
                Path file = find(identity);
                check();
                resolved.put(identity, file);
            }
            return resolved.get(identity);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Path find(BlueprintIdentity identity) throws IOException {
        Path local = library.apply(identity);
        if (local != null && Files.isRegularFile(local)) return local;
        Iterator<Map.Entry<Path, ModelArchive>> remaining = archives.entrySet().iterator();
        while (remaining.hasNext()) {
            check();
            Map.Entry<Path, ModelArchive> entry = remaining.next();
            ModelArchive archive = entry.getValue();
            if (archive == null) {
                try {
                    archive = ModelArchive.open(entry.getKey(), active);
                } catch (NoSuchFileException missing) {
                    // 外部模型可能已移走；保留后续归档提供同一蓝图的机会。
                    remaining.remove();
                    continue;
                }
                entry.setValue(archive);
            }
            Path file = archive.apply(identity);
            if (file != null) return file;
        }
        return null;
    }

    @Override
    public void close() throws IOException {
        closed = true;
        resolved.clear();
        IOException failure = null;
        for (ModelArchive archive : archives.values()) {
            if (archive == null) continue;
            try {
                archive.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        archives.clear();
        if (failure != null) throw failure;
    }

    /** 已打包模型可能是素材唯一的来源。只在图库缺卡时查本机归档目录，不依赖原文件名。 */
    public static List<Path> related(ModelGraph graph, Path directory, Function<BlueprintIdentity, Path> library,
        BooleanSupplier active) throws IOException {
        Set<BlueprintIdentity> missing = new HashSet<>();
        references(graph, missing);
        missing.removeIf(id -> {
            Path file = library.apply(id);
            return file != null && Files.isRegularFile(file);
        });
        if (missing.isEmpty()) return Collections.emptyList();
        List<Path> matches = new ArrayList<>();
        for (Path file : list(directory)) {
            if (!active.getAsBoolean()) throw new InterruptedIOException("模型文件任务已结束");
            try (ModelArchive archive = ModelArchive.open(file, active)) {
                if (missing.removeIf(archive::contains)) matches.add(file);
            } catch (IOException invalid) {
                // 无关归档损坏不应阻止打开源图，缺少素材由实际消费的节点报告。
                if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw invalid;
            }
            if (missing.isEmpty()) break;
        }
        return matches;
    }

    private static void references(ModelGraph graph, Set<BlueprintIdentity> result) {
        for (ModelGraph.Node node : graph.nodes) {
            if (node.card != null) result.add(node.card.identity);
            if (node.group != null) references(node.group, result);
        }
    }

    /** 只取目录项的时间戳，排序期间不再访问磁盘。 */
    public static List<Path> list(Path directory) throws IOException {
        Map<Path, FileTime> modified = new HashMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
            for (Path file : files) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("模型扫描已停止");
                if (!hasExtension(file.getFileName().toString())) continue;
                try {
                    BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                    if (attributes.isRegularFile()) modified.put(file, attributes.lastModifiedTime());
                } catch (NoSuchFileException removed) {
                    // 枚举后已被移走。
                }
            }
        } catch (NoSuchFileException missing) {
            return Collections.emptyList();
        } catch (DirectoryIteratorException failure) {
            throw failure.getCause();
        }
        List<Path> files = new ArrayList<>(modified.keySet());
        files.sort(Comparator.<Path, FileTime>comparing(modified::get).reversed()
            .thenComparing(Comparator.naturalOrder()));
        return files;
    }

    private static boolean hasExtension(String name) {
        return name.regionMatches(true, name.length() - EXTENSION.length(), EXTENSION, 0, EXTENSION.length());
    }

    public static String name(Path file) {
        return stem(file.getFileName().toString());
    }

    private static String stem(String name) {
        return hasExtension(name) ? name.substring(0, name.length() - EXTENSION.length()) : name;
    }

    public Path save(Path directory, String name, ModelGraph graph, boolean bundle) throws IOException {
        check();
        String title = stem(name.trim()).trim();
        // 借用图库的跨平台名称规则，只取安全文件名主干。
        String preferred = BlueprintFileName.preferred(title.isEmpty() ? "模型" : title);
        String base = preferred.substring(0, preferred.lastIndexOf('.'));
        Files.createDirectories(directory);
        Path staged = Files.createTempFile(directory, ".model-", ".tmp");
        try {
            ModelArchive.save(staged, graph, bundle ? this : null, active);
            return publish(directory, base, staged);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                Files.deleteIfExists(staged);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    // 归档写入允许替换，只有临时文件交给它；最终发布按图库约定不覆盖、不重复打包。
    private Path publish(Path directory, String base, Path staged) throws IOException {
        for (int version = 1; ; version++) {
            String suffix = version == 1 ? "" : " (" + version + ")";
            Path target = directory.resolve(base + suffix + EXTENSION);
            try {
                synchronized (ModelFiles.class) {
                    check();
                    return Files.move(staged, target);
                }
            } catch (FileAlreadyExistsException conflict) {
                // 重名或另一任务刚刚发布了同名模型，改用下一版本。
            }
        }
    }
}
