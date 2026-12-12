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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;

/** 材料工作者独占缓存和 reader。同内容的查询共享一次扫描与归并，各自只保留有界材料窗口或结果页。 */
public final class MaterialDemandCache implements AutoCloseable {

    private static final int MAX_CONTENTS = 4;
    private final Path directory;
    private final BooleanSupplier active;
    private final LongSupplier revision;
    private final Map<String, Entry> entries = new LinkedHashMap<>(8, 0.75f, true);
    private long publication;
    private boolean closed;

    public MaterialDemandCache(Path directory, BooleanSupplier active, LongSupplier revision) {
        this.directory = directory;
        this.active = active;
        this.revision = revision;
    }

    /** partial 不发游标，窗口内 count 为下界；最终页读取也服从同一工作片预算。 */
    public Query page(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver, String query,
        String cursor, boolean exactOnly) throws IOException {
        return page(card, identity, resolver, query, cursor, exactOnly, null);
    }

    public Query page(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver, String query,
        String cursor, boolean exactOnly, MaterialDemandResolver.Selection selection) throws IOException {
        query = normalize(query);
        Cursor next = Cursor.parse(cursor, query);
        Entry entry = null;
        if (next != null) for (Entry candidate : entries.values())
            if (candidate.id.equals(next.id) && candidate.identity.equals(identity)
                && candidate.resolverBasis.equals(resolver.cacheBasis())
                && (selection == null ? candidate.selection == null
                    : candidate.selection != null && selection.basis().equals(candidate.selection.basis()))) {
                entry = candidate;
                break;
            }
        if (entry == null) entry = entry(card, identity, resolver, next != null, selection);
        if (next != null && (!entry.done || entry.invalid || !entry.id.equals(next.id)
            || entry.resolverRevision != resolver.revision || !entry.resolverBasis.equals(resolver.cacheBasis())
            || !entry.stamp.equals(Stamp.read(card))
            || entry.selection != null && entry.selection.invalid()
            || !next.proof.equals(digest(entry.secret + ":" + digest(query) + ":" + next.offset)))) throw stale();
        // 游标接管只归还尚未入缓存的新用途；另一份完成缓存可能仍被其他请求引用。
        if (selection != null && selection != entry.selection && !owns(selection)) selection.close();
        Query result = new Query(entry, query, next == null ? 0 : next.offset, exactOnly, null);
        entry.users.add(result);
        return result;
    }

    private boolean owns(MaterialDemandResolver.Selection selection) {
        for (Entry entry : entries.values()) if (entry.selection == selection) return true;
        return false;
    }

    /** 自动补料只在整个缓存和候选扫描都精确完成后回执。 */
    public Query matching(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver,
        List<MaterialDemand.Row> candidates) throws IOException {
        return matching(card, identity, resolver, candidates, null);
    }

    public Query matching(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver,
        List<MaterialDemand.Row> candidates, MaterialDemandResolver.Selection selection) throws IOException {
        if (candidates.size() > club.heiqi.qz_architect.core.instance.Materials.MAX_SOURCES)
            throw new IllegalArgumentException("补充材料候选超限");
        TreeSet<MaterialDemand.Row> wanted = new TreeSet<>(MaterialDemand.Row::compareItem);
        long bytes = 0;
        for (MaterialDemand.Row candidate : candidates)
            if (wanted.add(candidate)) bytes = Math.addExact(bytes, candidate.memoryBytes());
        if (bytes > MaterialDemand.MAX_PAGE_BYTES) throw new IllegalArgumentException("补充材料候选资料超出额度");
        Entry entry = entry(card, identity, resolver, false, selection);
        Query result = new Query(entry, "", 0, true, wanted);
        entry.users.add(result);
        return result;
    }

    /** 活动库存复核复用同一流水线，完整结果只供比较，关闭即释放并保留展示缓存。 */
    public Query recheck(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver,
        MaterialDemandResolver.Selection selection) throws IOException {
        Entry entry = entry(card, identity, resolver, false, selection, false);
        Query result = new Query(entry, "", 0, true, java.util.Collections.emptySet());
        entry.users.add(result);
        return result;
    }

    /** 同内容至多推进一次计算；多个读页共享本片的时间与工作量额度。调用顺序由调度方轮换。 */
    public void advance(List<Query> queries, long deadline, int maximumWork) throws IOException {
        if (queries.isEmpty()) return;
        Entry entry = queries.get(0).entry;
        for (Query query : queries)
            if (query.closed || query.entry != entry) throw new IllegalArgumentException("材料工作片内容不一致或已结束");
        check(entry.resolverRevision);
        if (entry.invalid) throw stale();
        if (!entry.stamp.equals(Stamp.read(entry.card))) {
            invalidate(entry.identity.id);
            throw stale();
        }
        MaterialDemandWork work = new MaterialDemandWork(deadline, maximumWork);
        if (!entry.done) {
            entry.computation.advance(work);
            if (entry.computation.complete()) {
                MaterialDemandRows.Run run = entry.computation.takeResult();
                entry.rows = run.path;
                entry.done = true;
                if (entry.selection != null) entry.selection.finished();
                entry.computation.close();
            }
        }
        for (Query query : queries) if (entry.done && work.available()) query.read(work);
        check(entry.resolverRevision);
        if (!entry.stamp.equals(Stamp.read(entry.card))) {
            invalidate(entry.identity.id);
            throw stale();
        }
    }

    private Entry entry(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver,
        boolean requireExisting, MaterialDemandResolver.Selection selection) throws IOException {
        return entry(card, identity, resolver, requireExisting, selection, true);
    }

    private Entry entry(Path card, BlueprintIdentity identity, MaterialDemandResolver.Snapshot resolver,
        boolean requireExisting, MaterialDemandResolver.Selection selection, boolean retained) throws IOException {
        check(resolver.revision);
        Stamp stamp = Stamp.read(card);
        String basis = resolver.cacheBasis();
        String key = identity + ":" + basis + ":" + (selection == null ? "total" : selection.key());
        Entry entry = retained ? entries.get(key) : null;
        if (entry != null && (!entry.card.equals(card) || !entry.stamp.equals(stamp)
            || entry.resolverRevision != resolver.revision
            || !entry.resolverBasis.equals(basis))) {
            entries.remove(key);
            entry.dispose();
            entry = null;
        }
        if (entry == null) {
            if (requireExisting) throw stale();
            while (retained && entries.size() >= MAX_CONTENTS) {
                Entry removed = null;
                for (Entry candidate : entries.values()) if (candidate.users.isEmpty()) {
                    removed = candidate;
                    break;
                }
                if (removed == null) throw new IOException("材料并发内容已达上限，请稍后重试");
                entries.remove(removed.key);
                removed.dispose();
            }
            Files.createDirectories(directory);
            MaterialDemandComputation computation = MaterialDemandComputation.open(
                card,
                identity,
                directory,
                resolver,
                () -> active.getAsBoolean() && revision.getAsLong() == resolver.revision, selection);
            entry = new Entry(card, identity, computation, resolver.revision, basis, stamp, key, selection);
            entry.retained = retained;
            if (retained) entries.put(key, entry);
        }
        return entry;
    }

    public final class Query implements AutoCloseable {

        private final Entry entry;
        private final String query;
        private final long offset;
        private final boolean exactOnly;
        private final Set<MaterialDemand.Row> wanted;
        private final List<MaterialDemand.Row> rows = new ArrayList<>(MaterialDemand.MAX_ROWS);
        private MaterialDemandRows.Preview preview;
        private RandomAccessFile reader;
        private long bytes, scannedRows, seenGeneration = -1, seenRows = -1;
        private String next;
        private boolean finished, publishedFinal, closed;

        private Query(Entry entry, String query, long offset, boolean exactOnly, Set<MaterialDemand.Row> wanted) {
            this.entry = entry;
            this.query = query;
            this.offset = offset;
            this.exactOnly = exactOnly;
            this.wanted = wanted;
            if (!entry.done && !exactOnly) preview = entry.computation.observe(query);
        }

        private void read(MaterialDemandWork work) throws IOException {
            if (finished) return;
            if (reader == null) {
                reader = new RandomAccessFile(entry.rows.toFile(), "r");
                if (offset < 0 || offset > reader.length()) throw stale();
                reader.seek(offset);
            }
            while (work.take()) {
                check(entry.resolverRevision);
                long position = reader.getFilePointer();
                MaterialDemand.Row row = MaterialDemandRows.read(reader);
                scannedRows++;
                if (row == null) {
                    finished = true;
                    break;
                }
                if (wanted != null ? !wanted.contains(row)
                    : !row.identity.toLowerCase(Locale.ROOT)
                        .contains(query))
                    continue;
                if (wanted == null && (rows.size() == MaterialDemand.MAX_ROWS
                    || !rows.isEmpty() && bytes + row.memoryBytes() > MaterialDemand.MAX_PAGE_BYTES)) {
                    next = entry.id + ":"
                        + digest(query)
                        + ":"
                        + position
                        + ":"
                        + digest(entry.secret + ":" + digest(query) + ":" + position);
                    finished = true;
                    break;
                }
                rows.add(row);
                bytes = Math.addExact(bytes, row.memoryBytes());
            }
            if (finished) {
                reader.close();
                reader = null;
            }
        }

        public MaterialDemandResolver.Selection selection() { return entry.selection; }

        /** 只读真实推进量，供所属平台按工作片差分诊断；不代表物理读取次数。 */
        public long processedCells() { return entry.computation.processedCells; }
        public long processedExtras() { return entry.computation.processedExtras; }
        public long processedMergeRows() { return entry.computation.processedMergeRows(); }

        public boolean waiting() {
            return !entry.done && entry.selection != null && entry.selection.waiting();
        }

        /** 没有变化或仅等待精确结果时返回 null；final 只发布一次。 */
        public MaterialDemand.Page poll() {
            if (closed || entry.invalid) throw stale();
            if (publishedFinal || exactOnly && !finished) return null;
            MaterialDemandComputation computation = entry.computation;
            if (!finished && seenGeneration == computation.generation && seenRows == scannedRows) return null;
            seenGeneration = computation.generation;
            seenRows = scannedRows;
            List<MaterialDemand.Row> snapshot = finished || preview == null ? rows : preview.snapshot();
            if (finished) publishedFinal = true;
            publication = Math.incrementExact(publication);
            return new MaterialDemand.Page(
                snapshot,
                finished && next != null,
                finished ? next : null,
                computation.unresolved,
                finished,
                publication,
                computation.processedCells,
                computation.totalCells,
                computation.processedExtras,
                computation.totalExtras,
                computation.processedMergeRows(),
                entry.selection == null ? club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.STATIC
                    : entry.selection.tracking(),
                entry.selection != null,
                entry.selection == null ? 0 : Math.max(entry.selection.unverified(),
                    Math.max(entry.selection.invalid() ? 1 : 0, computation.totalCells - computation.processedCells)),
                entry.selection == null ? 0 : entry.selection.unloaded(),
                entry.selection == null ? 0 : entry.selection.conflicts(),
                entry.selection == null ? 0 : entry.selection.unsupported());
        }

        private void closeResources() throws IOException {
            if (closed) return;
            closed = true;
            IOException failure = null;
            if (reader != null) try {
                reader.close();
            } catch (IOException error) {
                failure = error;
            }
            reader = null;
            entry.computation.release(preview);
            preview = null;
            rows.clear();
            if (failure != null) throw failure;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            IOException failure = null;
            try {
                closeResources();
            } catch (IOException error) {
                failure = error;
            }
            entry.users.remove(this);
            // 最后一位订阅者取消未完成的内容时，reader、run 和部分材料窗口一起释放。
            if (entry.users.isEmpty() && (!entry.done || !entry.retained)) {
                entries.remove(entry.key);
                try {
                    entry.dispose();
                } catch (IOException error) {
                    if (failure == null) failure = error;
                    else failure.addSuppressed(error);
                }
            }
            if (failure != null) throw failure;
        }
    }

    private final class Entry {

        final UUID id = UUID.randomUUID(), secret = UUID.randomUUID();
        final String key;
        final MaterialDemandResolver.Selection selection;
        final Path card;
        final BlueprintIdentity identity;
        final MaterialDemandComputation computation;
        final long resolverRevision;
        final String resolverBasis;
        final Stamp stamp;
        final Set<Query> users = new LinkedHashSet<>();
        Path rows;
        boolean done, invalid, retained = true;

        Entry(Path card, BlueprintIdentity identity, MaterialDemandComputation computation, long resolverRevision,
            String resolverBasis, Stamp stamp, String key, MaterialDemandResolver.Selection selection) {
            this.key = key;
            this.selection = selection;
            this.card = card;
            this.identity = identity;
            this.computation = computation;
            this.resolverRevision = resolverRevision;
            this.resolverBasis = resolverBasis;
            this.stamp = stamp;
        }

        void dispose() throws IOException {
            if (invalid) return;
            invalid = true;
            IOException failure = null;
            for (Query query : users) try {
                query.closeResources();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            users.clear();
            try {
                computation.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            if (selection != null) try { selection.close(); } catch (IOException error) {
                if (failure == null) failure = error; else failure.addSuppressed(error);
            }
            if (rows != null) try {
                Files.deleteIfExists(rows);
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            rows = null;
            if (failure != null) throw failure;
        }
    }

    public void invalidate(UUID content) throws IOException {
        Iterator<Map.Entry<String, Entry>> iterator = entries.entrySet()
            .iterator();
        IOException failure = null;
        while (iterator.hasNext()) {
            Map.Entry<String, Entry> entry = iterator.next();
            if (entry.getValue().identity.id.equals(content)) {
                iterator.remove();
                try {
                    entry.getValue()
                        .dispose();
                } catch (IOException error) {
                    if (failure == null) failure = error;
                    else failure.addSuppressed(error);
                }
            }
        }
        if (failure != null) throw failure;
    }

    private void check(long fixedRevision) throws IOException {
        if (closed || !active.getAsBoolean()
            || Thread.currentThread()
                .isInterrupted())
            throw new IOException("材料查询会话已关闭或内容已变化");
        if (revision.getAsLong() != fixedRevision) throw new IOException("材料注册能力已变化，请刷新");
    }

    private static String normalize(String query) {
        if (query == null) return "";
        if (query.length() > 4096) throw new IllegalArgumentException("材料查询过长");
        return query.trim()
            .toLowerCase(Locale.ROOT);
    }

    /** 只表示分页所属快照失效；调用方可撤销旧窗口，不能将一般读取失败当作失效重试。 */
    public static final class StalePage extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        private StalePage() {
            super("材料分页已失效，请重新读取首页");
        }
    }

    private static StalePage stale() {
        return new StalePage();
    }

    private static String digest(String query) {
        try {
            return java.util.Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(
                    MessageDigest.getInstance("SHA-256")
                        .digest(query.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JVM缺少SHA-256", impossible);
        }
    }

    private static final class Cursor {

        final UUID id;
        final long offset;
        final String proof;

        Cursor(UUID id, long offset, String proof) {
            this.id = id;
            this.offset = offset;
            this.proof = proof;
        }

        static Cursor parse(String value, String query) {
            if (value == null || value.isEmpty()) return null;
            if (value.length() > 256) throw stale();
            String[] parts = value.split(":", -1);
            if (parts.length != 4 || !parts[1].equals(digest(query))) throw stale();
            try {
                return new Cursor(UUID.fromString(parts[0]), Long.parseLong(parts[2]), parts[3]);
            } catch (IllegalArgumentException invalid) {
                throw stale();
            }
        }
    }

    private static final class Stamp {

        final Object key;
        final long size;
        final FileTime modified, created;

        Stamp(BasicFileAttributes attributes) {
            key = attributes.fileKey();
            size = attributes.size();
            modified = attributes.lastModifiedTime();
            created = attributes.creationTime();
        }

        static Stamp read(Path file) throws IOException {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            if (!attributes.isRegularFile()) throw new IOException("蓝图内容文件不可用");
            return new Stamp(attributes);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Stamp)) return false;
            Stamp value = (Stamp) other;
            return size == value.size && Objects.equals(key, value.key)
                && modified.equals(value.modified)
                && created.equals(value.created);
        }

        @Override
        public int hashCode() {
            return Objects.hash(key, size, modified, created);
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        IOException failure = null;
        for (Entry entry : entries.values()) try {
            entry.dispose();
        } catch (IOException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        entries.clear();
        if (failure != null) throw failure;
    }
}
