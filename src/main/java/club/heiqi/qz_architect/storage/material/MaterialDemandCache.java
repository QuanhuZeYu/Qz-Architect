package club.heiqi.qz_architect.storage.material;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;

/** 材料工作者独占调用。首次解算边读边校验，结果保存为有序小行文件供后续分页。
 * 内容身份、注册版本和文件属性共同约束缓存；LRU 淘汰后的游标明确失败，调用方重新读取首页。 */
public final class MaterialDemandCache implements AutoCloseable {
    private static final int MAX_CONTENTS = 4;
    private final Path directory;
    private final BooleanSupplier active;
    private final LongSupplier revision;
    private final Map<BlueprintIdentity, Entry> entries = new LinkedHashMap<>(8, 0.75f, true);
    public MaterialDemandCache(Path directory, BooleanSupplier active, LongSupplier revision) {
        this.directory = directory; this.active = active; this.revision = revision;
    }
    public MaterialDemand.Page page(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver,
        String query, String cursor) throws IOException {
        check(resolver.revision);
        if (query == null) query = "";
        if (query.length() > 4096) throw new IllegalArgumentException("材料查询过长");
        query = query.trim().toLowerCase(Locale.ROOT);
        Cursor next = Cursor.parse(cursor, query);
        Stamp stamp = Stamp.read(card);
        Entry entry = entries.get(identity);
        if (entry != null && (!entry.stamp.equals(stamp) || entry.revision != resolver.revision)) {
            entries.remove(identity); Files.deleteIfExists(entry.rows); entry = null;
        }
        if (next != null && (entry == null || !entry.id.equals(next.id)
            || !next.proof.equals(digest(entry.secret + ":" + digest(query) + ":" + next.offset)))) throw stale();
        if (entry == null) {
            Files.createDirectories(directory);
            while (entries.size() >= MAX_CONTENTS) {
                Iterator<Entry> oldest = entries.values().iterator(); Entry removed = oldest.next(); oldest.remove(); Files.deleteIfExists(removed.rows);
            }
            MaterialDemandComputation.Result result = MaterialDemandComputation.compute(card, identity, directory, resolver,
                () -> active.getAsBoolean() && revision.getAsLong() == resolver.revision);
            boolean retained = false;
            try {
                check(resolver.revision);
                if (!stamp.equals(Stamp.read(card))) throw new IOException("蓝图文件在材料解算期间发生变化，请刷新");
                entry = new Entry(result.rows, result.unresolved, resolver.revision, stamp);
                entries.put(identity, entry); retained = true;
            } finally { if (!retained) Files.deleteIfExists(result.rows); }
        }
        MaterialDemand.Page result = read(entry, query, next == null ? 0 : next.offset);
        check(resolver.revision);
        if (!stamp.equals(Stamp.read(card))) { entries.remove(identity); Files.deleteIfExists(entry.rows); throw stale(); }
        return result;
    }
    /** 只保留背包候选的精确需求；扫描复用分页缓存，内存随候选数量有界。 */
    public MaterialDemand.Page matching(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver,
        List<MaterialDemand.Row> candidates) throws IOException {
        if (candidates.size() > club.heiqi.qz_architect.core.instance.Materials.MAX_SOURCES)
            throw new IllegalArgumentException("补充材料候选超限");
        java.util.TreeSet<MaterialDemand.Row> wanted = new java.util.TreeSet<>(MaterialDemand.Row::compareItem);
        wanted.addAll(candidates);
        List<MaterialDemand.Row> matched = new ArrayList<>();
        String cursor = null;
        MaterialDemand.Page page;
        do {
            page = page(card, identity, resolver, "", cursor);
            for (MaterialDemand.Row row : page.rows) if (wanted.contains(row)) matched.add(row);
            cursor = page.nextCursor;
        } while (page.more);
        return new MaterialDemand.Page(matched, false, null, page.unresolved);
    }
    private MaterialDemand.Page read(Entry entry, String query, long offset) throws IOException {
        List<MaterialDemand.Row> rows = new ArrayList<>(MaterialDemand.MAX_ROWS);
        long bytes = 0;
        try (RandomAccessFile file = new RandomAccessFile(entry.rows.toFile(), "r")) {
            if (offset < 0 || offset > file.length()) throw stale();
            file.seek(offset);
            while (true) {
                check(entry.revision); long position = file.getFilePointer();
                MaterialDemand.Row row = MaterialDemandRows.read(file);
                if (row == null) return new MaterialDemand.Page(rows, false, null, entry.unresolved);
                if (!row.identity.toLowerCase(Locale.ROOT).contains(query)) continue;
                if (rows.size() == MaterialDemand.MAX_ROWS || !rows.isEmpty() && bytes + row.memoryBytes() > MaterialDemand.MAX_PAGE_BYTES)
                    return new MaterialDemand.Page(rows, true, entry.id + ":" + digest(query) + ":" + position
                        + ":" + digest(entry.secret + ":" + digest(query) + ":" + position), entry.unresolved);
                rows.add(row); bytes += row.memoryBytes();
            }
        }
    }
    public void invalidate(UUID content) throws IOException {
        Iterator<Map.Entry<BlueprintIdentity, Entry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BlueprintIdentity, Entry> entry = iterator.next();
            if (entry.getKey().id.equals(content)) { iterator.remove(); Files.deleteIfExists(entry.getValue().rows); }
        }
    }
    private void check(long fixedRevision) throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("材料查询会话已关闭");
        if (revision.getAsLong() != fixedRevision) throw new IOException("材料注册能力已变化，请刷新");
    }
    private static IllegalArgumentException stale() { return new IllegalArgumentException("材料分页已失效，请重新读取首页"); }
    private static String digest(String query) {
        try { return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(query.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("JVM缺少SHA-256", impossible); }
    }
    private static final class Cursor {
        final UUID id; final long offset; final String proof;
        Cursor(UUID id, long offset, String proof) { this.id = id; this.offset = offset; this.proof = proof; }
        static Cursor parse(String value, String query) {
            if (value == null || value.isEmpty()) return null;
            if (value.length() > 256) throw stale();
            String[] parts = value.split(":", -1);
            if (parts.length != 4 || !parts[1].equals(digest(query))) throw stale();
            try { return new Cursor(UUID.fromString(parts[0]), Long.parseLong(parts[2]), parts[3]); }
            catch (IllegalArgumentException invalid) { throw stale(); }
        }
    }
    private static final class Entry {
        final UUID id = UUID.randomUUID(), secret = UUID.randomUUID();
        final Path rows;
        final long unresolved, revision;
        final Stamp stamp;
        Entry(Path rows, long unresolved, long revision, Stamp stamp) {
            this.rows = rows; this.unresolved = unresolved; this.revision = revision; this.stamp = stamp;
        }
    }
    private static final class Stamp {
        final Object key; final long size; final FileTime modified, created;
        Stamp(BasicFileAttributes attributes) {
            key = attributes.fileKey(); size = attributes.size(); modified = attributes.lastModifiedTime(); created = attributes.creationTime();
        }
        static Stamp read(Path file) throws IOException {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            if (!attributes.isRegularFile()) throw new IOException("蓝图内容文件不可用");
            return new Stamp(attributes);
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Stamp)) return false;
            Stamp value = (Stamp) other;
            return size == value.size && Objects.equals(key, value.key) && modified.equals(value.modified) && created.equals(value.created);
        }
        @Override public int hashCode() { return Objects.hash(key, size, modified, created); }
    }
    @Override public void close() throws IOException {
        IOException failure = null;
        for (Entry entry : entries.values()) try { Files.deleteIfExists(entry.rows); }
        catch (IOException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        entries.clear(); if (failure != null) throw failure;
    }
}
