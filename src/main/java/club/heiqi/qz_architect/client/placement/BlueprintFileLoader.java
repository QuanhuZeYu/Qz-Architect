package club.heiqi.qz_architect.client.placement;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryIteratorException;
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
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintGroupNames;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.client.capture.BlueprintPaths;

/**
 * Lists and strictly reads the QZBP files of the Architect blueprint directory.
 *
 * <p>列举范围 = 根目录直属文件 + <b>一层</b>分组子目录内的文件（路径规则见 {@link BlueprintPaths}）：
 * 玩家手工把蓝图归进子目录之后，档案界面照样列得出来、管得了。</p>
 *
 * <p>{@link #list()} 返回 {@link Listing} 而不是裸列表：分组可能读不出来、也可能根本不是根下的真实
 * 目录（符号链接 / junction），界面必须能区分「文件本来就不在」与这两种情况，不能把跳过静默说成正常。</p>
 */
public final class BlueprintFileLoader {

    private final Path directory;
    private final boolean singleplayer;

    /**
     * @param gameDirectory 游戏目录（档案根为 {@code <gameDirectory>/qz_architect/blueprints}）
     */
    public BlueprintFileLoader(Path gameDirectory) {
        this(gameDirectory, true);
    }

    /**
     * @param gameDirectory 游戏目录
     * @param singleplayer  是否单人集成服务器；决定本地读取用的解码策略（见 {@link ClientDecodePolicies}）
     */
    public BlueprintFileLoader(Path gameDirectory, boolean singleplayer) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        directory = gameDirectory.resolve("qz_architect").resolve("blueprints").toAbsolutePath().normalize();
        this.singleplayer = singleplayer;
    }

    public Listing list() throws IOException {
        return list(true, Long.MAX_VALUE);
    }

    /** 来源检索只列文件元数据；超限文件不入候选集，所有候选均不打开 QZBP 头部。 */
    public Listing listForSourceRead(long maximumBytes) throws IOException {
        if (maximumBytes < 0L) throw new IllegalArgumentException("Source byte limit must not be negative");
        return list(false, maximumBytes);
    }

    private Listing list(boolean readHeaders, long maximumBytes) throws IOException {
        checkSourceReadCancellation(readHeaders);
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return new Listing(
                Collections.<Entry>emptyList(),
                Collections.<String>emptyList(),
                Collections.<String>emptyList());
        }
        // 根目录**不做**重解析点判定：根就是「档案在哪」的定义，它指向哪里档案就在哪里（把档案搬去
        // 另一块盘正是不需要权限的 junction 的常规用法）。受管的只有根之下的一层分组——那里的重解析点
        // 才会把一次操作悄悄重定向到根之外。符号链接根仍按既有行为直接拒绝（本行第二个条件）：它的
        // 身份不影响「根之外」的定义，只是符号链接根更常意味着误配置；两种形态对玩家的可见差别记在
        // docs/使用文档/功能现状.md 的能力边界里。
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) {
            throw new IOException("Blueprint path is not a regular directory: " + directory);
        }

        List<Entry> entries = new ArrayList<Entry>();
        collectInto(entries, directory, readHeaders, maximumBytes);
        // 一层分组：只下探「真实的一层子目录」——符号链接与 Windows junction 都不算（见
        // BlueprintPaths#isRealGroup），也不再更深：分组刻意不做嵌套。
        List<String> unreadableGroups = new ArrayList<String>();
        List<String> skippedGroups = new ArrayList<String>();
        try (DirectoryStream<Path> groups = Files.newDirectoryStream(directory)) {
            for (Path group : groups) {
                checkSourceReadCancellation(readHeaders);
                // 「看起来是不是一个分组」三种判据任一成立即算：真实目录（NOFOLLOW 为真）、跟随
                // 链接后是目录、以及本身就是链接。这样符号链接、junction 与<b>悬空</b>的重解析点都会
                // 进 skippedGroups，而不是像普通文件那样被默默忽略——把分组用 junction 放到别的盘、
                // 而盘没挂载的玩家，必须看到「这些文件为什么不在列表里」，而不是发现蓝图凭空少了。
                if (!Files.isDirectory(group, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isDirectory(group)
                    && !Files.isSymbolicLink(group)) {
                    continue;
                }
                if (!BlueprintPaths.isRealGroup(directory, group)) {
                    skippedGroups.add(nameOf(group));
                    continue;
                }
                collectGroup(entries, group, unreadableGroups, readHeaders, maximumBytes);
            }
        }
        checkSourceReadCancellation(readHeaders);
        Collections.sort(entries, ENTRY_ORDER);
        // 两类名单排序后再交出：枚举顺序 JDK 未定义，而界面只列前几个名字——不排序的话，同一状态
        // 两次刷新可能报出不同的名字。
        Collections.sort(unreadableGroups);
        Collections.sort(skippedGroups);
        return new Listing(entries, unreadableGroups, skippedGroups);
    }

    /**
     * 列出当前存在的分组名（含<b>空分组</b>），按名字升序。
     *
     * <p>与 {@link #list()} 的分组判定同源（{@link BlueprintPaths#isRealGroup}）：符号链接、junction
     * 等重解析点不算分组，二级目录也不在列。之所以不能只从条目里聚合分组名——「移到分组」界面要能让
     * 用户选中一个<b>刚建好、还没放东西</b>的分组，而那样的分组在列举结果里一个条目都没有，只聚合条目
     * 就会让界面说「还没有分组」而资源管理器里明明有。</p>
     *
     * <p>这里比 {@link #list()} 多一层过滤：名字还要能被 {@link BlueprintGroupNames#isValid} 接受。
     * 手工在资源管理器里建出「30 个汉字」这类超出可用口径的目录时，列举照旧会列出其中的蓝图，但界面
     * 既写不回这个名字、也移不进去——把它列进「可以选的分组」只会让人白试一次。界面的这份提示回答的是
     * 「你能用哪些分组名」，不是「磁盘上有哪些目录」。</p>
     *
     * @return 分组名（不可变、已排序）；蓝图目录不存在时为空列表
     * @throws IOException 蓝图目录存在但不是可读目录（与 {@link #list()} 同一条判定）
     */
    public List<String> listGroupNames() throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return Collections.emptyList();
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) {
            throw new IOException("Blueprint path is not a regular directory: " + directory);
        }
        List<String> groups = new ArrayList<String>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path candidate : stream) {
                if (!Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)
                    || !BlueprintPaths.isRealGroup(directory, candidate)) {
                    continue;
                }
                String name = nameOf(candidate);
                if (!BlueprintGroupNames.isValid(name)) {
                    continue;
                }
                groups.add(name);
            }
        }
        Collections.sort(groups);
        return Collections.unmodifiableList(groups);
    }

    /**
     * 列表顺序：文件名（不区分大小写）升序，同名再按文件名大小写序，最后按绝对路径升序。
     *
     * <p>兜底键必须落到<b>路径</b>：一层分组之后 {@code 城堡/tower.qzbp} 与 {@code 村庄/tower.qzbp}
     * 的文件名完全相同，只比文件名会返回 0，相对顺序就交给目录枚举顺序（JDK 未定义）——而界面行按
     * 内容指纹 keyed 复用，「同一份内容两次刷新顺序不同」会表现成行在跳。</p>
     */
    private static final Comparator<Entry> ENTRY_ORDER = new Comparator<Entry>() {

        @Override
        public int compare(Entry first, Entry second) {
            int insensitive = first.getFileName().toLowerCase(Locale.ROOT)
                .compareTo(second.getFileName().toLowerCase(Locale.ROOT));
            if (insensitive != 0) {
                return insensitive;
            }
            int sensitive = first.getFileName().compareTo(second.getFileName());
            return sensitive != 0
                ? sensitive
                : first.getPath().toString().compareTo(second.getPath().toString());
        }
    };

    /**
     * 收集一个分组内的蓝图。
     *
     * <p>分组不可读（权限、I/O 错误、列举途中被删）只跳过该分组，并把分组名记进
     * {@code unreadableGroups} 让界面如实告知。加分组之前根目录下的子目录根本不会被打开，所以
     * 「某个子目录读不了」从来不挡档案界面；下探之后若让异常一路上抛，一个坏分组就会让整份档案打不开
     * ——这是下探带来的新失败面。根目录自身列举失败仍照旧上抛。</p>
     *
     * <p>捕获面必须包含 {@link DirectoryIteratorException}：{@code DirectoryStream} <b>迭代途中</b>
     * 的 I/O 错误抛的是它，而它继承 {@code ConcurrentModificationException}、是 RuntimeException，
     * 只 catch {@code IOException} 接不住——那正好是本方法要挡的那一类。</p>
     */
    private void collectGroup(List<Entry> entries, Path group, List<String> unreadableGroups,
        boolean readHeaders, long maximumBytes) {
        try {
            collectInto(entries, group, readHeaders, maximumBytes);
        } catch (IOException | DirectoryIteratorException failure) {
            unreadableGroups.add(nameOf(group));
            QzArchitect.LOG.warn("Skipping unreadable blueprint group: {}", group, failure);
        }
    }

    private static String nameOf(Path directory) {
        Path name = directory.getFileName();
        return name == null ? directory.toString() : name.toString();
    }

    /**
     * 收集某个目录<b>直属</b>的蓝图文件（不递归）。
     *
     * <p>候选必须落在允许范围内（见 {@link BlueprintPaths}）：一层分组由 {@link #list()} 单独下探，
     * 这里只管「某目录直属的普通文件」，符号链接与非普通文件跳过。</p>
     */
    private void collectInto(List<Entry> entries, Path parent, boolean readHeaders, long maximumBytes) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(parent, "*.qzbp")) {
            for (Path candidate : stream) {
                checkSourceReadCancellation(readHeaders);
                Path normalized = candidate.toAbsolutePath().normalize();
                if (!BlueprintPaths.isInside(directory, normalized)
                    || Files.isSymbolicLink(normalized)
                    || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                BasicFileAttributes attributes = Files.readAttributes(
                    normalized, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!readHeaders && (attributes.size() <= 0L || attributes.size() > maximumBytes)) continue;
                entries.add(new Entry(
                    normalized,
                    attributes.size(),
                    attributes.lastModifiedTime().toMillis(),
                    BlueprintPaths.groupOf(directory, normalized),
                    readHeaders ? readHeaderOrNull(normalized) : null));
            }
        }
    }

    private static void checkSourceReadCancellation(boolean readHeaders) {
        if (!readHeaders && Thread.currentThread().isInterrupted()) {
            throw new java.util.concurrent.CancellationException("Projection source listing cancelled");
        }
    }

    public LoadedBlueprint load(Entry entry) throws IOException {
        return load(entry, ClientDecodePolicies.localRead(singleplayer));
    }

    /** 策略由客户端线程捕获；后台读取不访问运行态配置或 Minecraft 对象。 */
    public LoadedBlueprint load(Entry entry, BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(policy, "policy");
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
        Blueprint blueprint = PlacementBlueprints.decode(qzbp, policy);
        return new LoadedBlueprint(path, qzbp, blueprint);
    }

    /**
     * 轻量读取 QZBP 头部（只解析 MAGIC/version/id/name/尺寸，不消费 cell 区）。
     *
     * <p>档案列表需要尺寸列，故返回整个 header 而不是单个显示名；调用方拿到的 header 是
     * 解码期快照，文件随后被改名/覆盖时它不会自动失效——列表刷新时重新 {@link #list()} 即可。</p>
     *
     * <p><b>不受放置预算约束</b>（{@link ClientDecodePolicies#listingRead(long)}）：列举要如实回答
     * 「档案里有什么」。套上放置策略会让超出 {@code maxDimension} 的蓝图连头部都读不出来，条目只剩
     * 「尺寸未知」，玩家就再也看不出「它还在、只是放不下」——而那份蓝图其实已经下载在本地。能否放下由
     * {@link #load} 与放置阶段回答。</p>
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
        // 列举的上界 = 文件自身字节数（见 ClientDecodePolicies#listingRead）：既读得出超尺寸巨构的
        // 头部，又不会为一份伪造了超长字符串声明的文件在列举阶段做大额堆分配。
        long fileBytes = Files.size(normalized);
        try (InputStream input = new BufferedInputStream(Files.newInputStream(normalized))) {
            return QzbpCodec.readHeader(input, ClientDecodePolicies.listingRead(fileBytes));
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

    /**
     * 一次列举的结果：条目 + <b>没能读出来的分组名</b>。
     *
     * <p>「有分组没读出来」放在返回值里而不是只写日志：玩家看到文件变少时，必须能区分「文件本来就
     * 不在」与「那个分组读不了」，否则界面会把读取失败静默说成正常。</p>
     */
    public static final class Listing {

        private final List<Entry> entries;
        private final List<String> unreadableGroups;
        private final List<String> skippedGroups;

        private Listing(List<Entry> entries, List<String> unreadableGroups, List<String> skippedGroups) {
            this.entries = Collections.unmodifiableList(new ArrayList<Entry>(entries));
            this.unreadableGroups = Collections.unmodifiableList(new ArrayList<String>(unreadableGroups));
            this.skippedGroups = Collections.unmodifiableList(new ArrayList<String>(skippedGroups));
        }

        /** @return 不可变条目列表（根目录直属 + 一层分组内） */
        public List<Entry> getEntries() {
            return entries;
        }

        /**
         * @return 读失败而被跳过的分组名（按名字排序）；失败可发生在打开目录流时，也可发生在迭代途中，
         *         后者意味着该分组<b>可能</b>已有部分条目进了列表——文案必须留这个余地，不能断言
         *         「其中的蓝图未列出」。
         */
        public List<String> getUnreadableGroups() {
            return unreadableGroups;
        }

        /**
         * @return 看起来是分组、但不是根目录下真实一层子目录而跳过的名字（符号链接 / junction，含目标
         *         已被删或盘未挂载的悬空链接；按名字排序）。它们不是「读失败」，而是「内容在别处」——
         *         同样必须让玩家看见，否则就是文件凭空消失。
         */
        public List<String> getSkippedGroups() {
            return skippedGroups;
        }

        /** @return 是否所有分组都被读取并列出了 */
        public boolean isComplete() {
            return unreadableGroups.isEmpty() && skippedGroups.isEmpty();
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
         * <p>列表行按**内容指纹**（本值 + 显示名 + 字节数 + 修改时间）做 keyed 复用：刷新后内容未变
         * 的文件复用原行，增删改名或内容变化才动节点，因此「重命名后列表不跳」不依赖额外的位置记忆。</p>
         */
        public Path getPath() {
            return path;
        }

        public String getFileName() {
            return path.getFileName().toString();
        }

        /**
         * 档案内的位置标签：分组内为 {@code 分组/文件名}，直属为文件名。
         *
         * <p>名字列次级行、行 tooltip 与所有「对某一份蓝图做了什么」的反馈（重命名 / 删除 / 复制的
         * toast、单份删除的确认正文）共用这一个口径：分组之后光报文件名会有歧义——{@code a.qzbp}
         * 可能同时在根目录与某个分组里存在，破坏性确认尤其不能有歧义。</p>
         */
        public String getLocationLabel() {
            return locationLabel(group, getFileName());
        }

        /**
         * @param group    分组名；直属为 {@code null}
         * @param fileName 文件名
         * @return 位置标签（{@code 分组/文件名} 或文件名）
         */
        public static String locationLabel(String group, String fileName) {
            return group == null ? fileName : group + "/" + fileName;
        }

        public long getByteLength() {
            return byteLength;
        }

        /** 文件最后修改时间（epoch 毫秒，取自 {@code BasicFileAttributes}）。 */
        public long getLastModifiedMillis() {
            return lastModifiedMillis;
        }

        /**
         * 头部快照（含显示名与 {@code sizeX/Y/Z}）；头部读取失败或仅列来源元数据时为 {@code null}。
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
