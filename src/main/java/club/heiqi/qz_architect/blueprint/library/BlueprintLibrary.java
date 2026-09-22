package club.heiqi.qz_architect.blueprint.library;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import club.heiqi.qz_architect.blueprint.transfer.ShardStore;

/**
 * 服务端蓝图库：把捕获产出的蓝图持久化在存档目录下，供任意时刻重新下载（用户 2026-09-19 裁定 ①②）。
 *
 * <p><b>为什么要有库</b>：捕获与传输解耦之后，「一次捕获」不再是一次事务的响应，而是产生一份<b>持久
 * 实体</b>——创建者离线、服务端重启、下一次捕获都不该让它消失。片存储（{@link ShardStore}）只覆盖
 * 「生成期」，它收尾后仍是临时件；本类负责把生成结果搬进库并长期保管。</p>
 *
 * <p><b>真源是目录内容</b>：每份蓝图一个目录 {@code <id>/}，内含 {@code meta}（键值文本）与
 * {@code shard-<n>.bin}（与传输完全相同的片帧）。索引只是内存缓存，{@link #refresh} 随时可从目录重建——
 * 不维护独立索引文件，避免「索引说有、盘上没有」这类双真源问题。</p>
 *
 * <p><b>入库是原子的</b>：先写临时目录、再整目录改名（同卷原子），因此读者永远看不到半份蓝图。</p>
 *
 * <p><b>面向请求方的读取一律走权限</b>：按 id 取件、逐片下载、切换可见性都要求调用方给出
 * {@link BlueprintAccess.Viewer}——权限判定是库公开面的一部分，不是调用方可以忘掉的一步。请求方看不见
 * 的蓝图与不存在的蓝图返回同一个结果：把二者区分开等于给出一个探测他人蓝图存在性的接口（权限硬语义是
 * 「不可见」而不是「可见但拒绝」）。</p>
 *
 * <p><b>例外：{@link #list()} 不收 Viewer</b>（第 82 路 F82-9 指出原注释「列表…都要求给出 Viewer」
 * 与实现不符）。它是服务端内部 / 诊断用的全量快照，当前在 {@code src/main} 里<b>没有任何调用点</b>
 * （只有用例在用）；面向请求方的列表走 {@code BlueprintLibraryNetwork} 的权限化通道。若将来有人把它
 * 接给请求方，必须同时补 Viewer 参数——这条例外是「当前没有这样的调用方」，不是「列表不需要权限」。</p>
 *
 * <p><b>存储形态</b>：{@code <id>/meta}（行式键值文本，含 header 的十六进制）+ {@code <id>/shard-<n>.bin}。
 * header 必须与片一起落盘——片文件只承载 cell 载荷，缺了它下载侧拼不出能被整体摘要校验的档案。</p>
 *
 * <p>本类零平台依赖：路径由调用方给出（服务端传世界存档目录），「谁是服主 / OP」由调用方注入
 * {@link BlueprintAccess.Viewer}。</p>
 */
public final class BlueprintLibrary {

    /** 元数据文件名（键值文本，UTF-8）。 */
    public static final String META_FILE = "meta";
    private static final String SHARD_PREFIX = "shard-";
    private static final String SHARD_SUFFIX = ".bin";
    private static final String STAGING_PREFIX = ".staging-";

    private final Path root;
    private final Thread owner = Thread.currentThread();
    private final Object publicationScope = new Object();
    private final Map<String, BlueprintEntry> entries = new LinkedHashMap<String, BlueprintEntry>();

    private BlueprintLibrary(Path root) {
        this.root = root;
    }

    /**
     * 打开（或创建）一个库并扫描现有内容。
     *
     * @param root 库根目录（服务端为 {@code <存档>/qz_architect/blueprints}）；不存在时视为空库
     * @return 蓝图库
     * @throws IOException 扫描失败
     */
    public static BlueprintLibrary open(Path root) throws IOException {
        Objects.requireNonNull(root, "root");
        BlueprintLibrary library = new BlueprintLibrary(root);
        library.refresh();
        return library;
    }

    /** 重新扫描根目录重建索引（畸形条目跳过：坏一份不该让整库不可用）。 */
    public void refresh() throws IOException {
        entries.clear();
        if (!Files.isDirectory(root)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path child : stream) {
                if (!Files.isDirectory(child)) {
                    continue;
                }
                BlueprintEntry entry = readEntry(child);
                if (entry == null) {
                    continue;
                }
                // 目录名必须等于 meta 里的 id（第 69 路 R69-I1）：入库是「先写 .staging-* 再整目录改名」，
                // 崩溃残留的 staging 目录里同样有完整的 meta 与片，只按内容读就会把它当成健康条目——
                // 索引说有、按 id 去找却找不到（readShardFrame 抛 NoSuchFileException）。这条判据同时把
                // id 钉成「单个目录名」，meta 里写相对路径 / 分隔符也无法越出库根寻址。
                if (!child.getFileName().toString().equals(entry.id())) {
                    continue;
                }
                entries.put(entry.id(), entry);
            }
        }
    }

    /** @return 全部条目，按创建时间升序（同刻按 id 稳定排序） */
    public List<BlueprintEntry> list() {
        List<BlueprintEntry> ordered = new ArrayList<BlueprintEntry>(entries.values());
        ordered.sort(new Comparator<BlueprintEntry>() {

            @Override
            public int compare(BlueprintEntry left, BlueprintEntry right) {
                int byTime = Long.compare(left.metadata().createdAt(), right.metadata().createdAt());
                return byTime != 0 ? byTime : left.id().compareTo(right.id());
            }
        });
        return ordered;
    }

    /** 索引直查（不做权限判定）：仅供库内部与同包用例使用，公开面见 {@link #findVisible}。 */
    BlueprintEntry find(String id) {
        return id == null ? null : entries.get(id);
    }

    /** @return 该请求方可见的条目，按创建时间升序（权限判定见 {@link BlueprintAccess}） */
    public List<BlueprintEntry> visible(BlueprintAccess.Viewer viewer) {
        Objects.requireNonNull(viewer, "viewer");
        return BlueprintAccess.visibleTo(list(), viewer);
    }

    /**
     * 权限化按 id 取件：不存在与不可见返回同一个结果。
     *
     * <p>这是有意的：把「存在但不可见」与「不存在」区分开，等于给出一个探测他人蓝图存在性的接口；
     * 权限模型的硬语义是「不可见」，不是「可见但拒绝」（服主 / OP 只可能因确实不存在拿到 null）。</p>
     *
     * @return 条目；不存在或不可见时返回 null
     */
    public BlueprintEntry findVisible(String id, BlueprintAccess.Viewer viewer) {
        Objects.requireNonNull(viewer, "viewer");
        BlueprintEntry entry = find(id);
        return entry != null && BlueprintAccess.canSee(entry, viewer) ? entry : null;
    }

    /** @return 库内条目数 */
    public int size() {
        return entries.size();
    }

    /** @return 库根目录 */
    public Path root() {
        return root;
    }

    /** @return 一个新的蓝图 id（服务端生成；32 位十六进制） */
    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 入库：把片存储的内容搬进库并写元数据。
     *
     * <p>片数 / 摘要 / 字节数一律取自 {@code shards}（内容真源），调用方给的元数据里不含这些派生量。</p>
     *
     * @param metadata 元数据
     * @param shards   已收尾的片存储
     * @return 入库后的条目
     * @throws IOException 落盘失败，或 id 已存在（覆盖既有蓝图不在本轮语义内）
     */
    public BlueprintEntry store(BlueprintMetadata metadata, ShardStore shards) throws IOException {
        return acceptStore(prepareStore(metadata).publish(shards));
    }

    /**
     * owner 只冻结发布元数据并检查当前索引，不执行文件 IO，也不接管片存储。
     * 返回值不持有库或索引；可信执行域可把它与已完成存储的独占借用一起交给串行 IO。
     * 接纳发布任务后应锁定取消，目录发布成功后的档案不属于取消清理对象。
     */
    public PreparedStore prepareStore(BlueprintMetadata metadata) throws IOException {
        requirePublicationOwner();
        Objects.requireNonNull(metadata, "metadata");
        if (entries.containsKey(metadata.id())) {
            throw new IOException("Blueprint id is already stored: " + metadata.id());
        }
        return new PreparedStore(root, publicationScope, metadata);
    }

    /**
     * owner 接纳已落盘事实，无文件 IO。旧库实例的回执不能写入当前索引；
     * 重复回执不覆盖其后刷新或可见性变更产生的新条目。丢失回执可由目录扫描恢复。
     */
    public BlueprintEntry acceptStore(StoreReceipt receipt) {
        requirePublicationOwner();
        Objects.requireNonNull(receipt, "receipt");
        if (receipt.scope != publicationScope) throw new IllegalArgumentException("Foreign library publication receipt");
        BlueprintEntry current = entries.get(receipt.entry.id());
        if (current != null) return current;
        entries.put(receipt.entry.id(), receipt.entry);
        return receipt.entry;
    }

    private void requirePublicationOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Library publication has another owner");
    }

    /** 唯一文件发布回执：只带不可变条目和归属身份，不携带库或可关闭的已发布档案。 */
    public static final class StoreReceipt {
        private final Object scope;
        private final BlueprintEntry entry;
        private StoreReceipt(Object scope, BlueprintEntry entry) { this.scope = scope; this.entry = entry; }
        public BlueprintEntry entry() { return entry; }
    }

    /**
     * 内置文件发布操作。输入元数据不可变，原子派发位只阻止重复文件效果，不控制业务生命周期。
     * publish 同步借用存储到返回；调用者负责串行独占，不能同时关闭或追加该存储。
     */
    public static final class PreparedStore {
        private final Path root;
        private final Object scope;
        private final BlueprintMetadata metadata;
        private final java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();
        private PreparedStore(Path root, Object scope, BlueprintMetadata metadata) {
            this.root = root; this.scope = scope; this.metadata = metadata;
        }
        public StoreReceipt publish(ShardStore shards) throws IOException {
            Objects.requireNonNull(shards, "shards");
            if (!started.compareAndSet(false, true)) throw new IllegalStateException("Publication already dispatched");
            String id = metadata.id();
            if (Files.exists(root.resolve(id))) throw new IOException("Blueprint id is already stored: " + id);
            BlueprintEntry entry = BlueprintEntry.of(
                metadata, shards.shardCount(), shards.overallDigest(), shards.totalBytes(), shards.headerBytes());
            Files.createDirectories(root);
            Path staging = Files.createTempDirectory(root, STAGING_PREFIX);
            boolean moved = false;
            try {
                for (int shard = 0; shard < entry.shardCount(); shard++) {
                    Files.write(staging.resolve(shardFileName(shard)), shards.readShardFrame(shard));
                }
                Files.write(staging.resolve(META_FILE), renderMeta(entry).getBytes(StandardCharsets.UTF_8));
                move(staging, root.resolve(id));
                moved = true;
            } finally {
                if (!moved) deleteQuietly(staging);
            }
            return new StoreReceipt(scope, entry);
        }
    }

    /**
     * 读一片（下载侧按 id + 片号取；权限化）。
     *
     * @param viewer 请求方（不可见按不存在处理）
     * @return 片帧；蓝图不存在或对请求方不可见时返回 null（调用方按无效请求回执）
     * @throws IndexOutOfBoundsException 片号越界
     * @throws IOException               读失败（内容缺失属于库损坏，不做静默降级）
     */
    public byte[] readShardFrame(String id, int shardIndex, BlueprintAccess.Viewer viewer) throws IOException {
        BlueprintEntry entry = findVisible(id, viewer);
        if (entry == null) {
            return null;
        }
        if (shardIndex < 0 || shardIndex >= entry.shardCount()) {
            throw new IndexOutOfBoundsException(
                "Shard index is outside the shard count: " + shardIndex + " / " + entry.shardCount());
        }
        return Files.readAllBytes(root.resolve(id).resolve(shardFileName(shardIndex)));
    }

    /**
     * 切换可见性并落盘（权限化：创建者或服主 / OP）。
     *
     * <p>meta 是唯一被替换的文件（原子改名），片文件不动——可见性变更不该触碰内容。</p>
     *
     * @return {@link VisibilityChange#CHANGED} / {@link VisibilityChange#NOT_FOUND}（不存在或不可见）/
     *         {@link VisibilityChange#FORBIDDEN}（可见但无权改）
     */
    public VisibilityChange setVisibility(String id, Visibility visibility, BlueprintAccess.Viewer viewer)
        throws IOException {
        Objects.requireNonNull(visibility, "visibility");
        Objects.requireNonNull(viewer, "viewer");
        BlueprintEntry current = findVisible(id, viewer);
        if (current == null) {
            return VisibilityChange.NOT_FOUND;
        }
        if (!BlueprintAccess.canChangeVisibility(current, viewer)) {
            return VisibilityChange.FORBIDDEN;
        }
        BlueprintEntry updated = current.withVisibility(visibility);
        Path directory = root.resolve(current.id());
        Path target = directory.resolve(META_FILE);
        Path temporary = Files.createTempFile(directory, META_FILE, ".tmp");
        boolean moved = false;
        try {
            Files.write(temporary, renderMeta(updated).getBytes(StandardCharsets.UTF_8));
            move(temporary, target);
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(temporary);
            }
        }
        entries.put(updated.id(), updated);
        return VisibilityChange.CHANGED;
    }

    private static String shardFileName(int shardIndex) {
        return SHARD_PREFIX + shardIndex + SHARD_SUFFIX;
    }

    private static String renderMeta(BlueprintEntry entry) {
        BlueprintMetadata metadata = entry.metadata();
        BlueprintMetadata.Bounds bounds = metadata.bounds();
        StringBuilder text = new StringBuilder();
        text.append("id=").append(metadata.id()).append('\n');
        text.append("name=").append(oneLine(metadata.name())).append('\n');
        text.append("ownerId=").append(metadata.ownerId()).append('\n');
        text.append("ownerName=").append(oneLine(metadata.ownerName())).append('\n');
        text.append("createdAt=").append(metadata.createdAt()).append('\n');
        text.append("visibility=").append(metadata.visibility().name()).append('\n');
        text.append("dimension=").append(bounds.dimension()).append('\n');
        text.append("minX=").append(bounds.minX()).append('\n');
        text.append("minY=").append(bounds.minY()).append('\n');
        text.append("minZ=").append(bounds.minZ()).append('\n');
        text.append("maxX=").append(bounds.maxX()).append('\n');
        text.append("maxY=").append(bounds.maxY()).append('\n');
        text.append("maxZ=").append(bounds.maxZ()).append('\n');
        text.append("originX=").append(bounds.originX()).append('\n');
        text.append("originY=").append(bounds.originY()).append('\n');
        text.append("originZ=").append(bounds.originZ()).append('\n');
        text.append("shards=").append(entry.shardCount()).append('\n');
        text.append("digest=").append(entry.digest()).append('\n');
        text.append("header=").append(hex(entry.headerBytes())).append('\n');
        text.append("bytes=").append(entry.contentBytes()).append('\n');
        return text.toString();
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value >> 4) & 0xF, 16));
            text.append(Character.forDigit(value & 0xF, 16));
        }
        return text.toString();
    }

    /** 键值文本是行式的：值里的换行会破坏格式（玩家名理论上有，防御性替换）。 */
    private static String oneLine(String value) {
        return value.replace('\r', ' ').replace('\n', ' ');
    }

    private static BlueprintEntry readEntry(Path directory) throws IOException {
        Path metaFile = directory.resolve(META_FILE);
        if (!Files.isRegularFile(metaFile)) {
            return null;
        }
        Map<String, String> values = new LinkedHashMap<String, String>();
        try {
            for (String line : Files.readAllLines(metaFile, StandardCharsets.UTF_8)) {
                int separator = line.indexOf('=');
                if (separator <= 0) {
                    continue;
                }
                values.put(line.substring(0, separator), line.substring(separator + 1));
            }
        } catch (CharacterCodingException unreadable) {
            // 内容不是 UTF-8 属于「这一条坏了」，按畸形条目跳过；真正的 I/O 失败（读不动设备）继续抛出
            // ——「坏一份不该让整库不可用」不能变成掩盖故障的借口（第 69 路 R69-I2）。
            return null;
        }
        try {
            BlueprintMetadata.Bounds bounds = new BlueprintMetadata.Bounds(
                integer(values, "dimension"),
                number(values, "minX"), number(values, "minY"), number(values, "minZ"),
                number(values, "maxX"), number(values, "maxY"), number(values, "maxZ"),
                number(values, "originX"), number(values, "originY"), number(values, "originZ"));
            BlueprintMetadata metadata = new BlueprintMetadata(
                required(values, "id"),
                required(values, "name"),
                required(values, "ownerId"),
                required(values, "ownerName"),
                number(values, "createdAt"),
                Visibility.valueOf(required(values, "visibility")),
                bounds);
            return BlueprintEntry.fromStored(
                metadata,
                integer(values, "shards"),
                required(values, "digest"),
                number(values, "bytes"),
                // 缺 header 的条目拼不回档案，按畸形条目跳过——「库里有」必须等于「下载得下来」。
                required(values, "header"));
        } catch (RuntimeException malformed) {
            // 单条元数据损坏（手工编辑、写盘中断）：跳过该条，其余条目照常可用。
            return null;
        }
    }

    private static String required(Map<String, String> values, String key) {
        String value = values.get(key);
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Missing metadata key: " + key);
        }
        return value;
    }

    private static long number(Map<String, String> values, String key) {
        return Long.parseLong(required(values, key));
    }

    private static int integer(Map<String, String> values, String key) {
        return Integer.parseInt(required(values, key));
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path directory) {
        if (!Files.isDirectory(directory)) {
            return;
        }
        List<Path> children = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path child : stream) {
                children.add(child);
            }
        } catch (IOException | RuntimeException unreadable) {
            return;
        }
        for (Path child : children) {
            try {
                Files.deleteIfExists(child);
            } catch (IOException | RuntimeException ignored) {
                // 尽力而为：入库失败时残留的临时目录以 .staging- 开头，可人工清理。
            }
        }
        try {
            Files.deleteIfExists(directory);
        } catch (IOException | RuntimeException ignored) {
            // 同上。
        }
    }
}
