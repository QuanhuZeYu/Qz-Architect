package club.heiqi.qz_architect.client.capture;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.transfer.ShardBitmap;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;

/**
 * 一次捕获的接收侧暂存会话（S7-3 / S7-4）：片落盘、进度重建、到齐拼接、整体丢弃。
 *
 * <p><b>为什么落盘而不是留在内存</b>：验收要求「断开连接再重连只补齐缺失片」。片一旦收到就写进游戏
 * 目录下的 {@code qz_architect/capture-pending/capture-<blueprintId>/}，重连（甚至重启客户端）后由目录里的
 * {@code shard-<i>.bin} 重建进度，只请求缺失片，已确认片不重收。</p>
 *
 * <p><b>会话身份 = 蓝图 id</b>（批次 149；设计裁定 §五）：目录名用服务端生成的稳定蓝图 id，不再是客户端
 * 会话内自增的一次性 requestId——同一 id 的下载随时可以重来、可中断续传，重启后也不会因为 requestId 归 1
 * 而把上一次捕获的片当成本次会话的片（第 70 路 R70-O7 的残留）。header 指纹仍然落盘并参与判定：它是
 * 「这份内容确实是这次下载要的那份」的一致性判据，指纹不符即整目录丢弃重建（第 68 路 F1）。</p>
 *
 * <p><b>持久化真源是文件存在性</b>，不是位图文件：{@link ShardBitmap} 只是本次会话内的查询缓存，
 * {@link #open} 扫描目录重建它。片文件内容是完整片帧（含片头），重建与拼接都逐片复核 CRC32——半截写坏
 * 的片在重建阶段就被删掉，不会污染拼接结果。</p>
 *
 * <p><b>到齐后整体交付</b>：{@link #assemble} 按片号顺序拼出 header + 各片载荷，交给调用方做整体摘要
 * 校验与原子落盘（{@code AtomicBlueprintStore}）；取消或整体校验失败时 {@link #discard} 整目录删除，
 * 不产出半成品档案。</p>
 */
public final class CaptureReception {

    /** 未完成接收会话的根目录名（游戏目录下）。 */
    static final String PENDING_ROOT = "capture-pending";

    /**
     * 蓝图 id 的长度上界。
     *
     * <p>服务端生产的是 32 位十六进制（{@code BlueprintLibrary.newId}），这里给一个宽裕的上界只为挡住病态输入：
     * 无上界时超长 id 会被拼成超长目录名，落到 {@code FileSystemException}（第 72 路 F72-O3 探针：300 字符即触发）。</p>
     */
    static final int MAX_BLUEPRINT_ID_LENGTH = 128;
    /**
     * 孤儿暂存的保留窗口：7 天。
     *
     * <p>窗口内不清理，是为了让「同一蓝图 id 的下载」在客户端重启后仍能续收（蓝图在服务端持久、id 稳定，
     * 下载随时可重来）；窗口本身仍是常量，超出窗口的孤儿会话在下一次启动时清理。</p>
     */
    public static final long PENDING_RETENTION_MILLIS = 7L * 24L * 60L * 60L * 1000L;
    private static final String SESSION_PREFIX = "capture-";
    private static final String SESSION_FILE = "session.meta";
    private static final String SHARD_PREFIX = "shard-";
    private static final String SHARD_SUFFIX = ".bin";

    private final Path directory;
    private final int shardCount;
    private final ShardBitmap received;

    private CaptureReception(Path directory, int shardCount, ShardBitmap received) {
        this.directory = directory;
        this.shardCount = shardCount;
        this.received = received;
    }

    /**
     * 打开（或接管）一次接收会话。
     *
     * <p><b>会话身份 = 蓝图 id + header 指纹</b>：目录名是稳定蓝图 id（同一 id 的重复调用接管同一目录，
     * 即断点续传），另在会话目录里落一份 header 指纹（SHA-256）作为内容一致性判据——同一 id 的两次下载
     * 本该是同一份内容，指纹不符说明目录里有别人的片（残留 / 手改），<b>整目录丢弃重建</b>；指纹文件缺失
     * （旧版本残留 / 损坏）同样按不符处理——宁可重收，不冒串片风险（第 66 路 R66-I1、第 68 路 F1）。</p>
     *
     * <p>指纹相符时扫描目录重建进度（断点续收）；畸形、越界或与本次会话片数不符的片文件直接删除。
     * 指纹不符（含指纹文件缺失 / 损坏）时清空目录后重建会话，<b>清不掉即抛 {@link IOException}</b>——
     * 「文件存在」不等于「属于本次会话」（第 68 路 F1）。</p>
     *
     * @param gameDirectory 客户端游戏目录（会话目录落在其 {@code qz_architect/capture-pending} 下）
     * @param blueprintId   服务端生成的蓝图 id（十六进制；见 {@link #normalizeBlueprintId}），同一 id + 同一指纹的重复调用接管同一目录
     * @param shardCount    总片数，必须为正
     * @param headerBytes   本次捕获的 QZBP header 字节（会话身份指纹的来源）
     * @return 接收会话
     * @throws IOException 目录创建、指纹写入或扫描失败
     */
    public static CaptureReception open(
        File gameDirectory, String blueprintId, int shardCount, byte[] headerBytes) throws IOException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(headerBytes, "headerBytes");
        ShardBitmap received = ShardBitmap.of(shardCount);
        byte[] fingerprint = sha256(headerBytes);
        Path directory = pendingRoot(gameDirectory).resolve(SESSION_PREFIX + normalizeBlueprintId(blueprintId));
        // 续收判据是「指纹值相符」，不是「指纹文件存在」（第 68 路 F1 实测 ADOPTED_STALE_SHARD）：
        // deleteSessionBestEffort 尽力而为，删除失败时旧目录会连指纹带片一起留下，旧实现据此 restore，
        // 把上一次捕获的片当成本次会话的片。指纹不符 ⇒ 目录必须真的清空，清不掉即明确失败
        // （调用方按捕获失败提示玩家），绝不带着别人的片继续收。
        boolean resumable = Files.isDirectory(directory) && fingerprintMatches(directory, fingerprint);
        if (Files.isDirectory(directory) && !resumable) {
            clearSessionOrThrow(directory);
        }
        Files.createDirectories(directory);
        if (resumable) {
            restore(directory, shardCount, received);
        } else {
            writeFingerprint(directory, fingerprint);
        }
        return new CaptureReception(directory, shardCount, received);
    }

    /**
     * 蓝图 id 的会话判据：非空、全为十六进制字符，统一按小写使用。
     *
     * <p><b>为什么卡这一条</b>：id 来自服务端元数据（跨网络的不透明文本），却直接参与目录名拼接——含
     * {@code /}、{@code ..} 或盘符的 id 会把暂存写到游戏目录之外。服务端生产的 id 是 32 位十六进制
     * （{@code BlueprintLibrary.newId}），这里只认这个字符集（严格 ASCII，不用 {@code Character.digit}——
     * 它接受全角与 Arabic-Indic 数字），并给一个宽裕的长度上界 {@link #MAX_BLUEPRINT_ID_LENGTH} 挡住超长目录名。
     * 大小写统一成小写，避免同一 id 的两种写法各占一份暂存（不变量 I2）。</p>
     */
    public static String normalizeBlueprintId(String blueprintId) {
        if (blueprintId == null || blueprintId.isEmpty()) {
            throw new IllegalArgumentException("Blueprint id must not be empty");
        }
        if (blueprintId.length() > MAX_BLUEPRINT_ID_LENGTH) {
            throw new IllegalArgumentException("Blueprint id is longer than " + MAX_BLUEPRINT_ID_LENGTH
                + " characters: " + blueprintId.length());
        }
        if (!isAsciiHex(blueprintId)) {
            throw new IllegalArgumentException("Blueprint id is not hexadecimal: " + blueprintId);
        }
        return blueprintId.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 严格 ASCII 十六进制判据。
     *
     * <p>不用 {@code Character.digit}：它接受全角与 Arabic-Indic 等 Unicode 数字，校验就名不符实
     * （第 72 路 F72-O2 探针：{@code ＡＢ} 曾被接受并落成 {@code capture-ａｂ}）。id 校验与会话名判据共用它。</p>
     */
    private static boolean isAsciiHex(String text) {
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            boolean hex = (character >= '0' && character <= '9')
                || (character >= 'a' && character <= 'f')
                || (character >= 'A' && character <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /** @return header 的 SHA-256（会话身份指纹；header 含 blueprintId / 尺寸 / 原点，足以区分两次捕获） */
    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available", impossible);
        }
    }

    private static boolean fingerprintMatches(Path directory, byte[] fingerprint) {
        Path file = directory.resolve(SESSION_FILE);
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            return MessageDigest.isEqual(Files.readAllBytes(file), fingerprint);
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    private static void writeFingerprint(Path directory, byte[] fingerprint) throws IOException {
        Path target = directory.resolve(SESSION_FILE);
        Path temporary = Files.createTempFile(directory, SESSION_FILE, ".tmp");
        boolean moved = false;
        try {
            Files.write(temporary, fingerprint);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(temporary);
            }
        }
    }

    /** @return 本次会话的暂存目录 */
    public Path directory() {
        return directory;
    }

    /** @return 总片数 */
    public int shardCount() {
        return shardCount;
    }

    /** @return 已收到的片数 */
    public int receivedCount() {
        return received.receivedCount();
    }

    /** @return 是否全部到齐 */
    public boolean isComplete() {
        return received.isComplete();
    }

    /**
     * 查一片是否已收到。
     *
     * @param shardIndex 片号
     * @return true = 已收到
     */
    public boolean isReceived(int shardIndex) {
        return received.isReceived(shardIndex);
    }

    /**
     * 缺失片号（升序）——只请求这些片即完成续收。
     *
     * @return 缺失片号数组
     */
    public int[] missingShards() {
        return received.missingShards();
    }

    /**
     * 接收一片：复核片头与载荷 CRC32 后原子落盘。
     *
     * @param shardIndex 片号（调用方从元数据推得，须与片头一致）
     * @param frame      完整片帧（片头 + 载荷）
     * @return true = 本次新收到；false = 重复片（既有文件保留，新帧被忽略）
     * @throws IOException 片帧畸形、片号/片数与本次会话不符、或落盘失败
     */
    public boolean accept(int shardIndex, byte[] frame) throws IOException {
        requireIndex(shardIndex);
        ShardHeader header = ShardHeader.decode(frame);
        if (header.shardIndex() != shardIndex) {
            throw new BlueprintFormatException(
                "Shard frame index mismatch: " + header.shardIndex() + " vs " + shardIndex);
        }
        if (header.shardCount() != shardCount) {
            throw new BlueprintFormatException(
                "Shard frame count mismatch: " + header.shardCount() + " vs " + shardCount);
        }
        ShardHeader.payloadOf(frame);
        Path target = directory.resolve(shardFileName(shardIndex));
        if (Files.exists(target) && MessageDigest.isEqual(Files.readAllBytes(target), frame)) {
            received.markReceived(shardIndex);
            return false;
        }
        // 同名文件内容不同 = 上一次捕获的残留（清理失败）或损坏件，不是本次的重复片。旧实现只判
        // 「文件存在」就忽略新帧，于是 assemble 拼出旧片（第 68 路 F1 的同源路径）；内容不同即覆盖。
        Files.deleteIfExists(target);
        Path temporary = Files.createTempFile(directory, SHARD_PREFIX, ".tmp");
        boolean moved = false;
        try {
            Files.write(temporary, frame);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(temporary);
            }
        }
        received.markReceived(shardIndex);
        return true;
    }

    /**
     * 全部到齐后按片号顺序拼成整份字节（QZBP header + 各片载荷）。
     *
     * <p>拼接前逐片复核 CRC32：暂存文件被截断或篡改时抛 {@link BlueprintFormatException}，由调用方
     * 整体丢弃，绝不交付拼接半成品。</p>
     *
     * @param headerBytes 元数据里带回的 QZBP header 字节
     * @return 整份 QZBP 字节
     * @throws IOException              片未到齐、暂存文件缺失或片校验失败
     */
    public byte[] assemble(byte[] headerBytes) throws IOException {
        Objects.requireNonNull(headerBytes, "headerBytes");
        if (!received.isComplete()) {
            throw new IllegalStateException(
                "Shard reception is incomplete: " + received.receivedCount() + "/" + shardCount);
        }
        ByteArrayOutputStream assembled = new ByteArrayOutputStream();
        assembled.write(headerBytes, 0, headerBytes.length);
        for (int shardIndex = 0; shardIndex < shardCount; shardIndex++) {
            byte[] frame = Files.readAllBytes(directory.resolve(shardFileName(shardIndex)));
            ShardHeader header = ShardHeader.decode(frame);
            if (header.shardIndex() != shardIndex || header.shardCount() != shardCount) {
                throw new BlueprintFormatException(
                    "Stored shard frame does not match its session: " + header);
            }
            byte[] payload = ShardHeader.payloadOf(frame);
            assembled.write(payload, 0, payload.length);
        }
        return assembled.toByteArray();
    }

    /**
     * 丢弃整个会话的暂存（取消 / 整体校验失败 / 交付完成）。
     *
     * <p>清空会话目录的直接子项并删掉目录本身——<b>浅删除，不递归</b>（会话目录是平铺的；见
     * {@link #deleteSessionBestEffort}）。尽力而为，失败不抛异常：残骸留给下次 {@link #open} 按指纹重新
     * 判定，判为外来会话时走 {@link #clearSessionOrThrow} 的响亮失败路径。</p>
     */
    public void discard() {
        deleteSessionBestEffort(directory);
    }

    /**
     * 清理过期的未完成接收会话（客户端启动时调用一次）。
     *
     * <p>正常路径（交付成功 / 摘要不符 / 取消）都会删掉自己的会话目录；只有「客户端在接收中途退出」会留下
     * 孤儿。保留窗口 {@link #PENDING_RETENTION_MILLIS} 内的会话不动，让同一蓝图 id 还能续收。</p>
     *
     * <p><b>只认会话名</b>（{@code capture-<十六进制>}）：暂存根目录下可能同时存在用户或其它工具放的东西，
     * 宽判据（只判前缀）会把 {@code capture-pending/user-backup} 这类外来目录当成过期会话清理
     * （第 67 路 R67-I1 实测：去掉前缀过滤后全仓 0 红，而真实后果是删用户数据）。</p>
     *
     * @param gameDirectory   客户端游戏目录
     * @param retentionMillis 保留窗口（毫秒）；负值按 0 处理（清理一切早于 {@code nowMillis} 的会话）
     * @param nowMillis       当前时刻（注入以便用例驱动，不读系统时钟）
     * @return 实际删除的会话目录数
     */
    public static int prune(File gameDirectory, long retentionMillis, long nowMillis) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Path root = pendingRoot(gameDirectory);
        if (!Files.isDirectory(root)) {
            return 0;
        }
        long threshold = nowMillis - Math.max(0L, retentionMillis);
        List<Path> sessions = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path session : stream) {
                sessions.add(session);
            }
        } catch (IOException | RuntimeException unreadable) {
            // 读不到暂存根：返回 0（不阻断启动），但留一条 WARN——否则「根不可读」与「没有根」在调用方
            // 完全无法区分（第 67 路 R67-O1：ClientProxy 的 WARN 实际不可达）。
            QzArchitect.LOG.warn("Could not list capture pending sessions", unreadable);
            return 0;
        }
        int removed = 0;
        for (Path session : sessions) {
            try {
                if (!Files.isDirectory(session) || !isSessionName(session.getFileName().toString())) {
                    continue;
                }
                if (Files.getLastModifiedTime(session).toMillis() >= threshold) {
                    continue;
                }
                deleteSessionBestEffort(session);
                if (!Files.exists(session)) {
                    removed++;
                }
            } catch (IOException | RuntimeException ignored) {
                // 单个会话清理失败不阻断其余会话；残留件下次启动还会被扫到。
            }
        }
        return removed;
    }

    private static Path pendingRoot(File gameDirectory) {
        return gameDirectory.toPath()
            .resolve("qz_architect")
            .resolve(PENDING_ROOT)
            .toAbsolutePath()
            .normalize();
    }

    private static void restore(Path directory, int shardCount, ShardBitmap received) throws IOException {
        List<Path> files = new ArrayList<Path>();
        try (DirectoryStream<Path> stream =
            Files.newDirectoryStream(directory, SHARD_PREFIX + "*" + SHARD_SUFFIX)) {
            for (Path file : stream) {
                files.add(file);
            }
        }
        for (Path file : files) {
            String fileName = file.getFileName().toString();
            int shardIndex = shardIndexOf(fileName);
            // 只认规范名：Integer.parseInt 接受前导零与正号（shard-00.bin / shard-+0.bin 都解析成片 0），
            // 但 assemble 读的是规范名 shard-0.bin——放行非规范名会让会话被判「已到齐」却拼不出
            // （第 65 路 R65-I2 实测 NoSuchFileException）。非规范名一律当垃圾清掉。
            if (shardIndex < 0 || shardIndex >= shardCount || received.isReceived(shardIndex)
                || !shardFileName(shardIndex).equals(fileName)) {
                Files.deleteIfExists(file);
                continue;
            }
            try {
                byte[] frame = Files.readAllBytes(file);
                ShardHeader header = ShardHeader.decode(frame);
                if (header.shardIndex() != shardIndex || header.shardCount() != shardCount) {
                    throw new BlueprintFormatException("Stored shard frame does not match its session");
                }
                ShardHeader.payloadOf(frame);
            } catch (IOException | RuntimeException malformed) {
                Files.deleteIfExists(file);
                continue;
            }
            received.markReceived(shardIndex);
        }
    }

    /**
     * 会话目录名的严格判据：{@code capture-<十六进制>}。
     *
     * <p>不能只判前缀——{@code capture-pending/user-backup} 一旦过期就会被递归删除（第 67 路 R67-I1）。
     * 判据与 {@link #normalizeBlueprintId} 共用同一条严格 ASCII 十六进制判据，且不接受空身份：
     * 判据退化会让真实孤儿永不清理，反向退化会误删 {@code capture-<非十六进制>} 的外来目录
     * （第 72 路 F72-I2，该发现靠用例而非注释承重）。</p>
     */
    private static boolean isSessionName(String fileName) {
        if (!fileName.startsWith(SESSION_PREFIX)) {
            return false;
        }
        String identity = fileName.substring(SESSION_PREFIX.length());
        return !identity.isEmpty() && isAsciiHex(identity);
    }

    private static int shardIndexOf(String fileName) {
        if (!fileName.startsWith(SHARD_PREFIX) || !fileName.endsWith(SHARD_SUFFIX)) {
            return -1;
        }
        String digits = fileName.substring(SHARD_PREFIX.length(), fileName.length() - SHARD_SUFFIX.length());
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException malformed) {
            return -1;
        }
    }

    private static String shardFileName(int shardIndex) {
        return SHARD_PREFIX + shardIndex + SHARD_SUFFIX;
    }

    /**
     * 尽力而为地删除会话目录的直接子项与目录本身（<b>浅删除，不递归</b>）。
     *
     * <p>名字里的「会话」是范围，不是保证：删除失败一律吞掉——本方法只服务「丢弃 / 过期清理」这两条
     * 非关键路径（第 68 路 O4：旧名 {@code deleteRecursively} 与实际行为不符）。残留的会话目录下次
     * {@link #open} 会按指纹重新判定，判为外来会话时走 {@link #clearSessionOrThrow} 的响亮失败路径
     * （第 68 路 F1：旧注释「残留件不影响正确性」是错的，那正是串片路径）。</p>
     */
    private static void deleteSessionBestEffort(Path directory) {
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
                // 尽力而为：任一子项删不掉都不阻断其余子项的清理，残留由调用方与下次 open 收口。
            }
        }
        try {
            Files.deleteIfExists(directory);
        } catch (IOException | RuntimeException ignored) {
            // 同上。
        }
    }

    /**
     * 接管一个属于别的会话的目录：内容必须真的删掉，删不掉即失败。
     *
     * <p>与 {@link #deleteSessionBestEffort} 的「尽力而为」相反——残留片一旦留下，本次会话的空位图会把
     * 它们当成自己的片（{@link #restore} 按目录内容重建进度、{@link #accept} 的同名判据），
     * 因此这里任何删除失败都必须抛给调用方，由它按捕获失败收口（第 68 路 F1）。</p>
     */
    private static void clearSessionOrThrow(Path directory) throws IOException {
        List<Path> children = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path child : stream) {
                children.add(child);
            }
        }
        for (Path child : children) {
            Files.deleteIfExists(child);
        }
        Files.deleteIfExists(directory);
    }

    private void requireIndex(int shardIndex) {
        if (shardIndex < 0 || shardIndex >= shardCount) {
            throw new IllegalArgumentException(
                "Shard index is outside the shard count: " + shardIndex + " / " + shardCount);
        }
    }
}
