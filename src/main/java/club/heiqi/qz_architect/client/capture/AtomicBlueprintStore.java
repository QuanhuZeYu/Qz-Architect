package club.heiqi.qz_architect.client.capture;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.io.QzbpBinaryCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintGroupNames;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

/** Persists one QZBP file without exposing a partial final file. */
public final class AtomicBlueprintStore {

    /** 文件名词干长度上限（保存 / 重命名 / 复制共用同一条口径）。 */
    static final int MAX_FILE_STEM_LENGTH = 128;
    /** 复制品词干后缀。 */
    private static final String COPY_SUFFIX = "-copy";

    private final Path directory;

    public AtomicBlueprintStore(File gameDirectory) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        directory = gameDirectory.toPath().resolve("qz_architect").resolve("blueprints").toAbsolutePath().normalize();
    }

    public Path save(BlueprintHeader header, QzbpBinaryCodec.CubicCellSource source, String fileStem) throws IOException {
        Objects.requireNonNull(header, "header");
        Objects.requireNonNull(source, "source");
        return saveFile(directory, fileStem, new ContentWriter() {

            @Override
            public void write(OutputStream output) throws IOException {
                QzbpCodec.write(header, source, output,
                    club.heiqi.qz_architect.integration.ServerPlacementConfig.decodePolicy());
            }
        });
    }

    public Path saveBytes(byte[] qzbp, String fileStem) throws IOException {
        return saveBytesInto(directory, qzbp, fileStem);
    }

    private Path saveBytesInto(Path targetDirectory, byte[] qzbp, String fileStem) throws IOException {
        Objects.requireNonNull(qzbp, "qzbp");
        if (qzbp.length == 0) {
            throw new IllegalArgumentException("QZBP bytes must not be empty");
        }
        final byte[] bytes = qzbp.clone();
        return saveFile(targetDirectory, fileStem, new ContentWriter() {

            @Override
            public void write(OutputStream output) throws IOException {
                output.write(bytes);
            }
        });
    }

    private Path saveFile(Path targetDirectory, String fileStem, ContentWriter writer) throws IOException {
        requireFileStem(fileStem);

        Files.createDirectories(targetDirectory);
        Path target = targetDirectory.resolve(fileStem + ".qzbp");
        revalidateParent(target);
        // 原子占位：createFile 在目标已存在时抛 FileAlreadyExistsException，把「不覆盖」从「预检」
        // 升级为文件系统层的保证——预检与 rename 之间在 Windows 上会被 MOVEFILE_REPLACE_EXISTING
        // 静默替换。占位文件随即被原子替换，读者最多在极窄窗口看到一个空文件。
        Files.createFile(target);
        Path temporary = Files.createTempFile(targetDirectory, ".qzbp-", ".tmp");
        boolean moved = false;
        try {
            try (FileOutputStream fileOutput = new FileOutputStream(temporary.toFile());
                OutputStream output = new BufferedOutputStream(fileOutput)) {
                writer.write(output);
                output.flush();
                fileOutput.getFD().sync();
            }
            // 紧贴原子替换再复核一次：这是守卫到落盘之间最后一段窗口。
            revalidateParent(target);
            moveReplacing(temporary, target);
            moved = true;
            return target;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException | RuntimeException ignored) {
                    // The original capture failure remains authoritative.
                }
                try {
                    Files.deleteIfExists(target);
                } catch (IOException | RuntimeException ignored) {
                    // 占位回收失败不再覆盖原始失败结论。
                }
            }
        }
    }

    /**
     * 原子重写既有 QZBP 文件的显示名（{@code BlueprintHeader.name}）：读全量 → 严格解码 →
     * 重建同 id/同尺寸 header → 临时文件 + flush + fd.sync + 原子替换写回<b>同一文件名</b>。
     * 文件名（fileStem/token）与 ContentId 保持不变；写回字节除 name 变长段外与来源等价（canonical 重编码）。
     *
     * @param target  待改名的 QZBP 文件，必须是蓝图目录直属或一层分组内的普通文件
     * @param newName 新显示名（按 {@link BlueprintNameRules#validate} 校验规范化）
     * @return 重写后的文件路径（与 {@code target} 相同）
     * @throws IllegalArgumentException name 非法或 target 不在允许范围内（直属或一层分组）
     * @throws NoSuchFileException     target 不存在或不是允许范围内的普通文件
     * @throws IOException             读取/解码/写入失败（原文件保持不变，原子性由替换保证）
     */
    public Path rename(Path target, String newName) throws IOException {
        Objects.requireNonNull(target, "target");
        String validatedName = BlueprintNameRules.validate(newName);

        Path normalized = BlueprintPaths.requireInside(directory, target, "Blueprint rename target");

        byte[] qzbp = Files.readAllBytes(normalized);
        if (qzbp.length == 0) {
            throw new IOException("Blueprint file is empty: " + normalized);
        }
        Blueprint blueprint;
        try {
            blueprint = PlacementBlueprints.decode(qzbp);
        } catch (IOException | RuntimeException failure) {
            throw new IOException("Could not decode blueprint for rename: " + normalized, failure);
        }
        BlueprintHeader header = blueprint.getHeader();
        BlueprintHeader renamedHeader = new BlueprintHeader(
            header.getId(),
            validatedName,
            header.getSizeX(),
            header.getSizeY(),
            header.getSizeZ(),
            header.getOriginX(),
            header.getOriginY(),
            header.getOriginZ()).withSource(header.getSource());
        return rewriteInPlace(normalized, renamedHeader, blueprint);
    }

    /**
     * 删除既有 QZBP 文件。
     *
     * <p>与 {@link #rename} 同一条路径守卫（蓝图目录直属或一层分组、非符号链接、普通文件），落地是单次
     * {@link Files#delete}：删除在文件系统层是全有或全无，不存在「半个文件」的中间态，故不需要
     * 临时文件 + 原子替换那一套。</p>
     *
     * @param target 待删除的 QZBP 文件，必须是蓝图目录直属或一层分组内的普通文件
     * @throws IllegalArgumentException target 不在允许范围内（直属或一层分组）
     * @throws NoSuchFileException      target 不存在或不是允许范围内的普通文件
     * @throws IOException              删除失败（文件被占用、权限不足等；原文件保持不变）
     */
    public void delete(Path target) throws IOException {
        Objects.requireNonNull(target, "target");
        Files.delete(BlueprintPaths.requireInside(directory, target, "Blueprint delete target"));
    }

    /**
     * 在蓝图目录内复制一份蓝图。
     *
     * <p>复制品与来源<b>字节等价</b>：不重编码、不改显示名——列表里显示名会与来源相同，靠文件名
     * （行次级行与 tooltip）区分。文件名自动唯一化：{@code <stem>-copy}、{@code <stem>-copy-2}…，
     * 顺延到第一个未占用的名字，**绝不覆盖**已有文件。</p>
     *
     * <p>守卫与 {@link #rename}/{@link #delete} 同款（直属或一层分组、非符号链接、普通文件）；落盘复用
     * {@link #saveBytes} 的路径（先原子占位再替换，故「绝不覆盖」由文件系统保证）。来源文件名若不在
     * {@code fileStem} 白名单内（用户在资源管理器里改过名），按既有规则拒绝，不做隐式改名。</p>
     *
     * <p><b>刻意不校验内容</b>：复制是纯字节搬运，不解释蓝图——与 {@link #rename}（必须严格解码才能
     * 重写 header）不同。头部已损坏但用户仍想留一份的文件因此照样能复制。</p>
     *
     * @param source 来源文件，必须是蓝图目录直属或一层分组内的普通文件
     * @return 新文件路径（与来源同目录：分组内的蓝图复制出的副本留在该分组）
     * @throws IllegalArgumentException source 不在允许范围内（直属或一层分组），或来源文件名不合法
     * @throws NoSuchFileException      source 不存在或不是允许范围内的普通文件
     * @throws IOException              读取 / 写入失败（来源保持不变）
     */
    public Path duplicate(Path source) throws IOException {
        Objects.requireNonNull(source, "source");
        Path normalized = BlueprintPaths.requireInside(directory, source, "Blueprint duplicate source");
        byte[] bytes = Files.readAllBytes(normalized);
        if (bytes.length == 0) {
            throw new IOException("Blueprint file is empty: " + normalized);
        }
        // 复制品留在来源所在的目录：分组内的蓝图复制后仍在同一分组。
        Path targetDirectory = normalized.getParent();
        return saveBytesInto(
            targetDirectory,
            bytes,
            uniqueCopyStem(targetDirectory, fileStemOf(normalized.getFileName().toString())));
    }

    /**
     * 去掉 {@code .qzbp} 后缀。
     *
     * <p>大小写不敏感地比对后缀：Windows 上目录列举的 {@code *.qzbp} 通配本身不区分大小写，
     * {@code HOUSE.QZBP} 会被列出来、也能读能改名，若这里按 {@code endsWith(".qzbp")} 严格匹配，
     * 复制就会把它当「没有后缀」再判词干非法——同一种文件读允许、写拒绝。</p>
     */
    private static String fileStemOf(String fileName) {
        String suffix = ".qzbp";
        return fileName.length() > suffix.length()
            && fileName.regionMatches(true, fileName.length() - suffix.length(), suffix, 0, suffix.length())
                ? fileName.substring(0, fileName.length() - suffix.length())
                : fileName;
    }

    /**
     * @return 第一个未被占用的 {@code <stem>-copy[-N]} 词干
     *
     * <p>来源词干可能已经贴着 {@link #MAX_FILE_STEM_LENGTH}，直接追加后缀会越过上限、让一份**合法
     * 保存过**的蓝图复制不出来；因此先给后缀（{@code -copy} + 序号）预留位置再截断。</p>
     */
    private String uniqueCopyStem(Path targetDirectory, String stem) {
        int reserved = COPY_SUFFIX.length() + 4;
        String base = stem.length() > MAX_FILE_STEM_LENGTH - reserved
            ? stem.substring(0, MAX_FILE_STEM_LENGTH - reserved)
            : stem;
        String candidate = base + COPY_SUFFIX;
        int suffix = 2;
        while (Files.exists(targetDirectory.resolve(candidate + ".qzbp"))) {
            candidate = base + COPY_SUFFIX + "-" + suffix;
            suffix++;
        }
        return candidate;
    }

    /**
     * 批量删除：逐份走 {@link #delete(Path)}，<b>不因单份失败中止</b>，结果如实回报。
     *
     * <p>批量删除的语义是「尽力删掉能删的」，不是事务：一份文件被占用不该让其余几十份留在盘上。
     * 但失败必须报出来——调用方据此如实反馈（「已删除 N 份，M 份失败」），不能只说「删除完成」。</p>
     *
     * @param targets 待删除目标（按给定顺序逐份尝试）
     * @return 结果报告
     */
    public DeletionReport deleteAll(List<Path> targets) {
        Objects.requireNonNull(targets, "targets");
        int deleted = 0;
        int failed = 0;
        String firstFailure = null;
        for (Path target : targets) {
            try {
                delete(target);
                deleted++;
            } catch (IOException | RuntimeException failure) {
                failed++;
                if (firstFailure == null) {
                    firstFailure = target + " -> " + failure;
                }
            }
        }
        return new DeletionReport(deleted, failed, firstFailure);
    }

    /** 批量删除的结果报告（不可变）。 */
    public static final class DeletionReport {

        private final int deleted;
        private final int failed;
        private final String firstFailure;

        private DeletionReport(int deleted, int failed, String firstFailure) {
            this.deleted = deleted;
            this.failed = failed;
            this.firstFailure = firstFailure;
        }

        public int getDeletedCount() {
            return deleted;
        }

        public int getFailedCount() {
            return failed;
        }

        /** @return 是否全部删除成功 */
        public boolean isComplete() {
            return failed == 0;
        }

        /** @return 首个失败目标的描述；全部成功时为 {@code null}（详情进日志，不直接给玩家看） */
        public String getFirstFailure() {
            return firstFailure;
        }
    }

    /**
     * 把一份蓝图移到指定分组（{@code null} = 移回根目录）。
     *
     * <p><b>语义</b>：只换目录，不改内容、不改文件名——与「重命名只改显示名」互补。分组还不存在时按
     * 给定名字建出来：「新建分组」就是「移进一个尚不存在的名字」，名字按 {@link BlueprintGroupNames}
     * 校验（用户可见的目录名口径，与显示名内容规则同源，另叠文件系统安全的一半）。</p>
     *
     * <p><b>绝不覆盖</b>：用不带 {@code REPLACE_EXISTING} 的 {@link Files#move}。JDK 契约明确「目标已
     * 存在则抛 {@code FileAlreadyExistsException}」，与 {@code ATOMIC_MOVE} 在目标已存在时「替换或
     * 失败」的实现留白不同，这里不需要「先占位再替换」那套技巧。</p>
     *
     * <p>守卫与其它路径操作同源：来源走 {@link BlueprintPaths#requireInside}；目标父目录在<b>建目录
     * 之后</b>走 {@link BlueprintPaths#requireAllowedParent} 复核，因此「同名处其实是个 junction /
     * 符号链接」这类形态不会把文件搬到档案目录之外。</p>
     *
     * @param source      来源文件，必须是蓝图目录直属或一层分组内的普通文件
     * @param targetGroup 目标分组名；{@code null} 表示根目录（未分组）
     * @return 移动后的文件路径
     * @throws IllegalArgumentException   来源越界、分组名非法，或目标分组不是真实的一层子目录
     * @throws NoSuchFileException        来源不存在或不是普通文件
     * @throws FileAlreadyExistsException 目标分组里已有同名文件（绝不覆盖）；分组名被普通文件或悬空
     *                                    重解析点占用时，建目录同样抛本异常
     * @throws IOException                建目录或移动失败（若分组是本次新建的，失败后回收该空目录）
     */
    public Path move(Path source, String targetGroup) throws IOException {
        Objects.requireNonNull(source, "source");
        Path normalized = BlueprintPaths.requireInside(directory, source, "Blueprint move source");
        Path targetDirectory = directory;
        boolean createdGroup = false;
        if (targetGroup != null) {
            targetDirectory = directory.resolve(BlueprintGroupNames.validate(targetGroup));
            createdGroup = Files.notExists(targetDirectory);
            Files.createDirectories(targetDirectory);
        }
        Path target = targetDirectory.resolve(normalized.getFileName());
        BlueprintPaths.requireAllowedParent(directory, target, "Blueprint move target");
        if (target.equals(normalized)) {
            // 已经在目标分组里：移动是幂等的空操作，不该报成「同名冲突」。
            return normalized;
        }
        try {
            Files.move(normalized, target);
            return target;
        } catch (IOException | RuntimeException failure) {
            discardCreatedGroup(targetDirectory, createdGroup);
            throw failure;
        }
    }

    /**
     * 移动失败时回收「本次才建出来的」空分组目录。
     *
     * <p>不回收的话，档案根里会留下一个空目录：分组在界面上只由<b>条目</b>呈现（列举与「现有分组」提示
     * 都只看条目），这个空目录在游戏里既看不见也删不掉，只能去资源管理器清——与本类「失败不留痕」的
     * 既有约定（见 {@code saveFile} 的 finally 清理）不一致。</p>
     *
     * <p>只删「本次新建 + 现在仍为空」的目录：别人（用户或另一个进程）在同一个名字下已有内容时一律
     * 不动；清理本身失败也不再覆盖原始失败结论。</p>
     */
    private static void discardCreatedGroup(Path targetDirectory, boolean createdGroup) {
        if (!createdGroup) {
            return;
        }
        try {
            if (Files.isDirectory(targetDirectory)) {
                Files.delete(targetDirectory);
            }
        } catch (IOException | RuntimeException ignored) {
            // 目录非空或删不掉：原始移动失败仍是权威结论。
        }
    }

    /**
     * 批量移动：逐份走 {@link #move(Path, String)}，<b>不因单份失败中止</b>，结果如实回报。
     *
     * <p>与 {@link #deleteAll} 同一条口径：批量操作是「尽力移走能移的」，不是事务——一份挪不动不该让
     * 其余几十份留在原处；但失败必须报出来（「已移动 N 份，M 份失败」），不能只说「移动完成」。</p>
     *
     * @param sources     待移动来源（按给定顺序逐份尝试）
     * @param targetGroup 目标分组名；{@code null} 表示根目录
     * @return 结果报告
     */
    public MoveReport moveAll(List<Path> sources, String targetGroup) {
        Objects.requireNonNull(sources, "sources");
        int moved = 0;
        int failed = 0;
        String firstFailure = null;
        for (Path source : sources) {
            try {
                move(source, targetGroup);
                moved++;
            } catch (IOException | RuntimeException failure) {
                failed++;
                if (firstFailure == null) {
                    firstFailure = source + " -> " + failure;
                }
            }
        }
        return new MoveReport(moved, failed, firstFailure);
    }

    /** 批量移动的结果报告（不可变）。 */
    public static final class MoveReport {

        private final int moved;
        private final int failed;
        private final String firstFailure;

        private MoveReport(int moved, int failed, String firstFailure) {
            this.moved = moved;
            this.failed = failed;
            this.firstFailure = firstFailure;
        }

        public int getMovedCount() {
            return moved;
        }

        public int getFailedCount() {
            return failed;
        }

        /** @return 是否全部移动成功 */
        public boolean isComplete() {
            return failed == 0;
        }

        /** @return 首个失败目标的描述；全部成功时为 {@code null}（详情进日志，不直接给玩家看） */
        public String getFirstFailure() {
            return firstFailure;
        }
    }

    public Path getDirectory() {
        return directory;
    }

    private Path rewriteInPlace(Path target, BlueprintHeader header, final Blueprint blueprint) throws IOException {
        // 临时文件建在**目标所在目录**而不是根目录：同目录才保证 ATOMIC_MOVE 可用，否则会退化成
        // Files.move 的非原子分支（先删目标再复制，中途失败原件不保），与 javadoc 承诺的
        // 「原文件保持不变，原子性由替换保证」相悖。
        Path parent = target.getParent();
        Files.createDirectories(parent == null ? directory : parent);
        revalidateParent(target);
        Path temporary = Files.createTempFile(parent == null ? directory : parent, ".qzbp-", ".tmp");
        boolean moved = false;
        try {
            try (FileOutputStream fileOutput = new FileOutputStream(temporary.toFile());
                OutputStream output = new BufferedOutputStream(fileOutput)) {
                QzbpCodec.write(header, blueprint::getCell, output);
                output.flush();
                fileOutput.getFD().sync();
            }
            // 紧贴原子替换再复核一次：这是守卫到落盘之间最后一段窗口。
            revalidateParent(target);
            moveReplacing(temporary, target);
            moved = true;
            return target;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException | RuntimeException ignored) {
                    // The original rename failure remains authoritative.
                }
            }
        }
    }

    /**
     * 写落地前的父目录复核。
     *
     * <p>守卫是检查—使用式的：{@code requireInside} 通过之后还要读全量字节、解码，窗口内分组目录若被
     * 并发替换成指向根外的 junction / 符号链接，写入就会落到档案目录之外。Windows 没有
     * {@code SecureDirectoryStream}，该竞态无法真正消除；这里用同一套规则在<b>两处</b>复核——建临时
     * 文件/占位文件之前一次（避免在根外留下中间产物），紧贴原子替换之前再一次（把最后一段窗口压到
     * 「复核 → replace」之间）。</p>
     *
     * <p><b>残余风险与为何不再加码</b>：最后那段窗口仍不为零（replace 本身不受保护），且只有在「另一个
     * 进程在同一时刻改写档案目录结构」时才谈得上——那种情况下该进程本就能以同一身份读写用户的任何
     * 文件，不在本仓的防护目标内。写完后复验落盘物、不在根内就删掉，只会把一次失败换成一次「静默删除
     * 用户刚生成的产物」，故不做。</p>
     *
     * <p>根目录直属的写入直接返回：那种情况下父目录就是根，「分组是不是真实目录」这一问不成立
     * （{@code BlueprintPaths#requireAllowedParent} 同样会跳过），复核只会白跑。</p>
     */
    private void revalidateParent(Path target) {
        if (directory.equals(target.toAbsolutePath().normalize().getParent())) {
            return;
        }
        BlueprintPaths.requireAllowedParent(directory, target, "Blueprint write target");
    }

    private static void moveReplacing(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException failure) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void requireFileStem(String fileStem) {
        Objects.requireNonNull(fileStem, "fileStem");
        if (fileStem.isEmpty() || fileStem.length() > MAX_FILE_STEM_LENGTH) {
            throw new IllegalArgumentException(
                "Blueprint file stem length must be between 1 and " + MAX_FILE_STEM_LENGTH);
        }
        for (int index = 0; index < fileStem.length(); index++) {
            char character = fileStem.charAt(index);
            boolean accepted = character >= 'A' && character <= 'Z'
                || character >= 'a' && character <= 'z'
                || character >= '0' && character <= '9'
                || character == '_'
                || character == '-';
            if (!accepted) {
                throw new IllegalArgumentException("Blueprint file stem contains an unsafe character");
            }
        }
    }

    private interface ContentWriter {

        void write(OutputStream output) throws IOException;
    }
}
