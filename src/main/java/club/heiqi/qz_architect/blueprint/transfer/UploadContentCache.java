package club.heiqi.qz_architect.blueprint.transfer;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 上传内容缓存：按内容摘要记住"这份字节服务端已经收到过"，让重复提交免于第二次搬运。
 *
 * <p><b>它解决什么</b>：玩家反复放置同一份蓝图（同一个本地文件、同一个巨构）时，每一次提交都会把这
 * 整份字节再传一遍。有了内容标识，第二次起服务端直接说"我有了"，一个字节都不用传——用户
 * 2026-09-20 明确要求的口径。</p>
 *
 * <p><b>为什么是磁盘而不是内存</b>：巨构蓝图是几十 MB 到 GB 量级的连续字节，常驻内存等着复用，
 * 换来的收益只是"省一次传输"，代价却是服务端基线内存永久抬高。磁盘上多一个文件则完全等价且免费。</p>
 *
 * <p><b>缓存永远不是正确性依赖</b>：读失败、写失败、淘汰失败都只让"下次要再传一遍"，绝不改变任何一次
 * 创建的业务结论。因此这里的每个方法都把失败收成返回值（{@code null} / {@code false}），
 * 由调用方决定要不要记日志——本类不持有日志器，可在纯 JVM 用例里直接压。</p>
 */
public final class UploadContentCache {

    /** 缓存文件后缀；与 {@link #STAGING_PREFIX} 一起把"完整文件"与"写到一半的文件"分开。 */
    private static final String SUFFIX = ".qzbp";
    private static final String STAGING_PREFIX = ".staging-";

    /**
     * 缓存容量上限。
     *
     * <p>它<b>不是</b>业务限额（业务限额是服务端的 {@code maxQzbpBytes}），而是这块贴片磁盘的容量边界：
     * 缓存只影响"要不要再传一遍"，满了就丢弃最久没用过的，后果只是下次重新传，不会拒绝任何操作。
     * 正因为它不改变业务结论，才不需要配置入口——把它读成限额会得出错误的可用性判断。</p>
     */
    public static final long MAX_CACHE_BYTES = 256L * 1024 * 1024;

    private final Path root;

    /**
     * @param root 缓存目录（不存在时由 {@link #put} 创建）
     */
    public UploadContentCache(Path root) {
        if (root == null) {
            throw new IllegalArgumentException("Upload cache root must not be null");
        }
        this.root = root;
    }

    /** @return 缓存目录 */
    public Path root() {
        return root;
    }

    /**
     * 按摘要取回整份字节。
     *
     * @param digest 内容摘要
     * @return 命中且读得到的字节；未命中或读不到返回 {@code null}
     */
    public byte[] find(byte[] digest) {
        if (digest == null || digest.length == 0) {
            return null;
        }
        Path file = fileOf(digest);
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            byte[] bytes = Files.readAllBytes(file);
            touch(file);
            return bytes;
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    /**
     * 记住一份字节。
     *
     * <p>先写暂存文件再原子改名：读到半个文件比读不到更糟——它会被后来的 {@link #find} 当成"已经有了"，
     * 而复用出去的其实是一份断掉的内容。原子改名让目录里只可能出现完整文件。</p>
     *
     * @param digest 内容摘要
     * @param bytes  整份字节
     * @return 是否写入成功
     */
    public boolean put(byte[] digest, byte[] bytes) {
        if (digest == null || digest.length == 0 || bytes == null) {
            return false;
        }
        // 单份就超过容量上限时直接放弃缓存，并如实返回失败让调用方留痕。
        // 否则淘汰会把目录里包括这一份在内的所有缓存删光，而 put 还报成功——
        // "缓存已生效"就成了一句没有事实支撑的话。
        if (bytes.length > MAX_CACHE_BYTES) {
            return false;
        }
        try {
            Files.createDirectories(root);
            Path staging = Files.createTempFile(root, STAGING_PREFIX, ".tmp");
            try {
                Files.write(staging, bytes);
                move(staging, fileOf(digest));
            } finally {
                Files.deleteIfExists(staging);
            }
        } catch (IOException | RuntimeException failure) {
            return false;
        }
        evictIfNeeded();
        return true;
    }

    /**
     * 丢弃一份缓存。
     *
     * <p>唯一的调用场景是「读回来的内容与摘要对不上」——那份文件已经不是我们写进去的东西了。
     * 删失败无妨：下次 {@link #put} 会覆盖它。</p>
     *
     * @param digest 内容摘要
     */
    public void discard(byte[] digest) {
        if (digest == null || digest.length == 0) {
            return;
        }
        try {
            Files.deleteIfExists(fileOf(digest));
        } catch (IOException | RuntimeException ignored) {
            // 删不掉只是下次还要再读一遍坏文件，不影响任何业务结论
        }
    }

    private Path fileOf(byte[] digest) {
        return root.resolve(BlueprintDigest.hex(digest) + SUFFIX);
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            // 有些文件系统不支持原子改名（跨卷、部分网络盘）；退化成普通替换。
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void evictIfNeeded() {
        try {
            if (!Files.isDirectory(root)) {
                return;
            }
            List<Path> files = new ArrayList<Path>();
            long total = 0L;
            DirectoryStream<Path> stream = Files.newDirectoryStream(root, "*" + SUFFIX);
            try {
                for (Path path : stream) {
                    if (!Files.isRegularFile(path)) {
                        continue;
                    }
                    files.add(path);
                    total += Files.size(path);
                }
            } finally {
                stream.close();
            }
            if (total <= MAX_CACHE_BYTES) {
                return;
            }
            files.sort(Comparator.comparingLong(UploadContentCache::lastModifiedQuietly));
            for (Path path : files) {
                if (total <= MAX_CACHE_BYTES) {
                    return;
                }
                long size = Files.size(path);
                if (Files.deleteIfExists(path)) {
                    total -= size;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 淘汰失败只让缓存暂时偏大，下一次 put 会再试一遍。绝不能让它影响调用方的业务结论。
        }
    }

    /** 读不到时间的按最旧处理：它本来就是最不该留着的那个。 */
    private static long lastModifiedQuietly(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException | RuntimeException failure) {
            return 0L;
        }
    }

    private static void touch(Path file) {
        try {
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
        } catch (IOException | RuntimeException ignored) {
            // 更新时间只影响淘汰顺序；失败只是让这份缓存可能被提前丢掉。
        }
    }
}
