package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 后台独占文件；宿主只访问已锁定的有界页，停止后后台刷出确定完成事实。 */
public final class CompletionPages implements AutoCloseable {

    private static final int MAGIC = 0x515a4350, HEADER = 16, PAGE_BYTES = 512, PAGE_BITS = PAGE_BYTES * 8;
    private static final int MAX_PAGES = 256;
    /** 页缓存属于共享有界工作区；单项仅持有页引用与位编号，不重复占用页数组。 */
    public static final long CACHE_BYTES = MAX_PAGES * (PAGE_BYTES + 128L);

    public static long workBytes(ConstructionData.Target target) {
        // 同时覆盖 pin 中两个临时去重集合、持久句柄、引用列表与装箱位编号。
        return Math.addExact(256L, Math.multiplyExact(1L + target.members.size(), 256L));
    }
    private static final java.util.concurrent.ConcurrentHashMap<Path, Owner> WRITERS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<Path, Version> VERSIONS = new LinkedHashMap<>();
    private static final class Version {
        int users;
        final java.util.concurrent.atomic.AtomicLong value = new java.util.concurrent.atomic.AtomicLong();
    }
    private static final class Owner {
        final Revision revision;
        final java.util.concurrent.atomic.AtomicLong confirmed = new java.util.concurrent.atomic.AtomicLong();
        volatile long persisted;
        volatile boolean failed;
        IOException failure;
        Owner(Revision revision) { this.revision = revision; }
    }

    /** 仅活跃writer和查询保留目标版本；最后一个用途归还后没有静态历史表。 */
    public static final class Revision implements AutoCloseable {
        private final Path path;
        private final Version version;
        private boolean released;
        private Revision(Path path, Version version) { this.path = path; this.version = version; }
        public long value() { return version.value.get(); }
        public boolean pending() {
            Owner writer = WRITERS.get(path);
            return writer != null && (writer.failed || writer.confirmed.get() != writer.persisted);
        }
        @Override public void close() {
            synchronized (VERSIONS) {
                if (released) return;
                released = true;
                if (--version.users == 0) VERSIONS.remove(path, version);
            }
        }
    }

    private static Revision observe(Path path) {
        path = path.toAbsolutePath().normalize();
        synchronized (VERSIONS) {
            Version version = VERSIONS.get(path);
            if (version == null) { version = new Version(); VERSIONS.put(path, version); }
            version.users++;
            return new Revision(path, version);
        }
    }

    public static Revision observe(Path root, InstanceFacts facts) { return observe(file(root, facts)); }
    public static Revision observeContents(Path root, InstanceFacts facts) { return observe(contentsFile(file(root, facts))); }

    /** 内容完成与主体完成沿相同位图合同独立保存，既有主体文件保持原样。 */
    public static Path contentsFile(Path placement) {
        return placement.resolveSibling(placement.getFileName().toString() + ".contents");
    }

    private final Path path;
    private Owner owner;
    private final Runnable released;
    private volatile boolean closed;
    private IOException closeFailure;
    private final long cells, sy, sz;
    private final boolean contentStates;
    private final boolean writable;
    private final FileChannel file;
    private final Map<Long, Page> pages = new LinkedHashMap<>(32, .75f, true);

    /**
     * 初装选项改变实际目标内容，进入键；排序、显示和 tracking 不改变同一目标身份。
     * 旧位图曾合并现场已满足与自身执行，保留历史位；新版只由执行回执追加，避免隐式重做。
     */
    public static Path file(Path root, InstanceFacts facts) {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            hash.update(facts.content.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            ByteBuffer target = ByteBuffer.allocate(64);
            target.putLong(facts.sizeX).putLong(facts.sizeY).putLong(facts.sizeZ);
            for (SpatialTransform.Axis axis : SpatialTransform.Axis.values()) target.putLong(facts.transform.anchor(axis));
            for (int axis : facts.transform.basis()) target.putInt(axis);
            target.putInt(facts.dimension);
            hash.update(target.array());
            hash.update((byte) (facts.construction.initialContents.inventory ? 1 : 0));
            hash.update((byte) (facts.construction.initialContents.fluids ? 1 : 0));
            hash.update((byte) (facts.construction.initialContents.energy ? 1 : 0));
            // 默认关闭沿用旧进度；切换成带频道的目标时不能跳过先前未配置的端点。
            if (facts.construction.retainConnections) hash.update((byte) 1);
            StringBuilder name = new StringBuilder();
            for (byte value : hash.digest()) name.append(String.format("%02x", value & 255));
            return root.resolve(facts.id.toString()).resolve(name + ".dat");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    public CompletionPages(Path path, InstanceFacts facts, boolean writable) throws IOException {
        this(path, facts, writable, () -> {});
    }

    public CompletionPages(Path path, InstanceFacts facts, boolean writable, Runnable released) throws IOException {
        this(path, facts, writable, released, false);
    }

    /** 新内容页每格用两个既有完成位表达完成与待核对；主体页布局保持原样。 */
    public static CompletionPages contents(Path path, InstanceFacts facts, boolean writable, Runnable released) throws IOException {
        return new CompletionPages(path, facts, writable, released, true);
    }

    public static Revision observeEntities(Path root, InstanceFacts facts) { return observe(entitiesFile(file(root, facts))); }

    public static Path entitiesFile(Path body) { return body.resolveSibling(body.getFileName() + ".entities"); }

    public static CompletionPages entities(Path path, InstanceFacts facts, long records, boolean writable, Runnable released) throws IOException {
        return new CompletionPages(path, facts, writable, released, true, records);
    }

    private long entityRecords = -1;

    private CompletionPages(Path path, InstanceFacts facts, boolean writable, Runnable released, boolean contentStates) throws IOException {
        this(path, facts, writable, released, contentStates, -1);
    }

    private CompletionPages(Path path, InstanceFacts facts, boolean writable, Runnable released, boolean contentStates, long records) throws IOException {
        this.entityRecords = records;
        this.contentStates = contentStates;
        this.released = released;
        this.writable = writable;
        this.path = path.toAbsolutePath().normalize();
        cells = records >= 0 ? Math.multiplyExact(records, 4L)
            : Math.multiplyExact(Math.multiplyExact(Math.multiplyExact(facts.sizeX, facts.sizeY), facts.sizeZ), contentStates ? 2L : 1L);
        sy = facts.sizeY;
        sz = facts.sizeZ;
        if (!writable && !Files.exists(path)) {
            file = null;
            return;
        }
        if (writable) Files.createDirectories(path.getParent());
        if (writable) synchronized (WRITERS) {
            if (WRITERS.containsKey(this.path))
                throw new IOException("该目标的完成页仍在写入或关闭中，请等待原作业收尾");
            if (WRITERS.size() >= 8) throw new IOException("完成存储的未确认写入资格已达上限");
            owner = new Owner(observe(this.path));
            WRITERS.put(this.path, owner);
        }
        boolean exists = Files.exists(path);
        FileChannel opened;
        try {
            opened = writable ? FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ,
                StandardOpenOption.WRITE, StandardOpenOption.SPARSE) : FileChannel.open(path, StandardOpenOption.READ);
        } catch (IOException | RuntimeException | Error error) {
            if (writable) { WRITERS.remove(this.path, owner); owner.revision.close(); }
            throw error;
        }
        file = opened;
        try {
            ByteBuffer header = ByteBuffer.allocate(HEADER);
            if (!exists) {
                header.putInt(MAGIC).putInt(1).putLong(cells).flip();
                write(header, 0);
                file.force(true);
            } else {
                read(header, 0);
                header.flip();
                if (header.remaining() != HEADER || header.getInt() != MAGIC || header.getInt() != 1
                    || header.getLong() != cells) throw new IOException("静态完成页身份无效，保留原文件：" + path);
            }
        } catch (IOException | RuntimeException | Error error) {
            try { file.close(); } catch (IOException closing) { error.addSuppressed(closing); }
            if (writable) { WRITERS.remove(this.path, owner); owner.revision.close(); }
            throw error;
        }
    }

    private long ordinal(long x, long y, long z) {
        long value = Math.addExact(Math.multiplyExact(Math.addExact(Math.multiplyExact(x, sy), y), sz), z);
        value = Math.multiplyExact(value, contentStates ? 2L : 1L);
        if (x < 0 || y < 0 || z < 0 || y >= sy || z >= sz || value >= cells)
            throw new IllegalArgumentException("完成格位越界");
        return value;
    }

    public enum EntityPhase {
        INSTALLATION(0),
        CONTENTS(2);

        private final int offset;

        EntityPhase(int offset) { this.offset = offset; }
    }

    /** 实体每记录四位：安装完成/待核对、内容完成/待核对；阶段由消费方明确选择。 */
    public BuildJob.Completion pinEntity(RecordRef entity, EntityPhase phase) throws IOException {
        if (!ContentRecord.ENTITY.equals(entity.partition) || entity.id < 0 || entity.id >= entityRecords)
            throw new IOException("实体完成身份超出来源记录范围");
        Set<Long> positions = new LinkedHashSet<>();
        positions.add(Math.addExact(Math.multiplyExact(entity.id, 4L), phase.offset));
        return pinPositions(positions);
    }

    /** 后台调用；不足以容纳整个语义单元时让出，待原批归还锁定页再续进。 */
    public BuildJob.Completion pin(ConstructionData.Target target) throws IOException {
        if (entityRecords >= 0) throw new IllegalStateException("实体完成页须明确选择安装或内容阶段");
        Set<Long> positions = new LinkedHashSet<>();
        positions.add(ordinal(target.x, target.y, target.z));
        for (ConstructionData.Target member : target.members) positions.add(ordinal(member.x, member.y, member.z));
        return pinPositions(positions);
    }

    private BuildJob.Completion pinPositions(Set<Long> positions) throws IOException {
        Set<Long> wanted = new LinkedHashSet<>();
        for (long at : positions) wanted.add(at / PAGE_BITS);
        if (wanted.size() > MAX_PAGES) throw new IOException("单个安装单元超过静态完成页额度");
        int missing = 0;
        for (long key : wanted) if (!pages.containsKey(key)) missing++;
        java.util.Iterator<Map.Entry<Long, Page>> iterator = pages.entrySet().iterator();
        while (pages.size() + missing > MAX_PAGES && iterator.hasNext()) {
            Map.Entry<Long, Page> entry = iterator.next();
            if (entry.getValue().pins != 0 || wanted.contains(entry.getKey())) continue;
            flush(entry.getKey(), entry.getValue());
            iterator.remove();
        }
        if (pages.size() + missing > MAX_PAGES) return null;
        List<Page> held = new ArrayList<>();
        List<Integer> bits = new ArrayList<>();
        for (long at : positions) {
            long key = at / PAGE_BITS;
            Page page = pages.get(key);
            if (page == null) {
                page = new Page();
                if (file != null) read(ByteBuffer.wrap(page.bytes), Math.addExact(HEADER, Math.multiplyExact(key, PAGE_BYTES)));
                pages.put(key, page);
            }
            synchronized (page) { page.pins++; }
            held.add(page);
            bits.add((int) (at % PAGE_BITS));
        }
        return new BuildJob.Completion() {
            private boolean released;
            @Override
            public boolean done() {
                synchronized (held) {
                    for (int n = 0; n < held.size(); n++) {
                        int bit = bits.get(n);
                        Page page = held.get(n);
                        synchronized (page) {
                            if ((page.bytes[bit / 8] & (1 << (bit % 8))) == 0) return false;
                        }
                    }
                    return true;
                }
            }
            @Override public boolean uncertainState() {
                if (!contentStates) return false;
                synchronized (held) {
                    for (int n = 0; n < held.size(); n++) {
                        int bit = bits.get(n) + 1;
                        Page page = held.get(n);
                        synchronized (page) {
                            if ((page.bytes[bit / 8] & (1 << (bit % 8))) != 0) return true;
                        }
                    }
                    return false;
                }
            }
            @Override public void uncertain() { if (contentStates) mark(1); }
            @Override public void complete() { mark(0); }
            private void mark(int offset) {
                synchronized (held) {
                    if (!writable || released) throw new IllegalStateException("完成页未持有写入资格");
                    if (owner.failed || closed) throw new IllegalStateException("完成页保存状态已失效");
                    boolean changed = false;
                    for (int n = 0; n < held.size(); n++) {
                        int bit = bits.get(n) + offset;
                        Page page = held.get(n);
                        synchronized (page) {
                            if ((page.bytes[bit / 8] & (1 << (bit % 8))) != 0) continue;
                            page.bytes[bit / 8] |= 1 << (bit % 8);
                            page.dirty = true;
                            page.version++;
                            changed = true;
                        }
                    }
                    if (changed) { owner.confirmed.incrementAndGet(); owner.revision.version.value.incrementAndGet(); }
                }
            }
            @Override
            public void close() {
                synchronized (held) {
                    if (released) return;
                    released = true;
                    for (Page page : held) synchronized (page) { page.pins--; }
                    CompletionPages.this.released.run();
                }
            }
        };
    }

    public boolean done(long x, long y, long z) throws IOException {
        BuildJob.Completion value = pin(new ConstructionData.Target(x, y, z,
            new club.heiqi.qz_architect.core.content.RecordRef(club.heiqi.qz_architect.core.content.ContentRecord.ENTRY, 0)));
        if (value == null) throw new IllegalStateException("只读完成页未释放");
        try { return value.done(); } finally { value.close(); }
    }

    private static final class Page {
        final byte[] bytes = new byte[PAGE_BYTES];
        volatile int pins;
        boolean dirty;
        long version;
    }

    private void read(ByteBuffer buffer, long offset) throws IOException {
        while (buffer.hasRemaining()) {
            int read = file.read(buffer, offset + buffer.position());
            if (read < 0) break;
            if (read == 0) throw new IOException("静态完成页读取未推进");
        }
    }

    private void write(ByteBuffer buffer, long offset) throws IOException {
        while (buffer.hasRemaining())
            if (file.write(buffer, offset + buffer.position()) == 0) throw new IOException("静态完成页写入未推进");
    }

    private void flush(long key, Page page) throws IOException {
        byte[] snapshot;
        long version;
        synchronized (page) {
            if (!page.dirty) return;
            snapshot = page.bytes.clone();
            version = page.version;
        }
        write(ByteBuffer.wrap(snapshot), Math.addExact(HEADER, Math.multiplyExact(key, PAGE_BYTES)));
        synchronized (page) { if (page.version == version) page.dirty = false; }
    }

    /** 仅由原后台所有者调用；刷完其余页再汇总失败，不清掉失败页的 dirty。 */
    public void checkpoint() throws IOException {
        if (file == null || !writable) return;
        long confirmed = owner.confirmed.get();
        IOException failure = owner.failure;
        for (Map.Entry<Long, Page> entry : pages.entrySet()) try { flush(entry.getKey(), entry.getValue()); }
        catch (IOException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        try { file.force(true); } catch (IOException error) {
            if (failure == null) failure = error; else failure.addSuppressed(error);
        }
        if (failure != null) { owner.failed = true; owner.failure = failure; throw failure; }
        // checkpoint 只发布新完成事实的持久化边沿；空批次保持材料快照有效。
        if (owner.persisted != confirmed) {
            owner.persisted = confirmed;
            owner.revision.version.value.incrementAndGet();
        }
    }

    @Override
    public void close() throws IOException {
        if (closed) { if (closeFailure != null) throw closeFailure; return; }
        IOException failure = null;
        try { checkpoint(); } catch (IOException error) { failure = error; }
        try { if (file != null) file.close(); } catch (IOException error) {
            if (failure == null) failure = error; else failure.addSuppressed(error);
        }
        closed = true;
        closeFailure = failure;
        if (writable) {
            if (failure == null && !owner.failed) { WRITERS.remove(path, owner); owner.revision.close(); }
            else owner.failed = true;
        }
        if (failure != null) throw failure;
    }
}
