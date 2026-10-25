package club.heiqi.qz_architect.client.placement;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;
import club.heiqi.qz_architect.client.capture.BlueprintPaths;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;

/**
 * 授权可见投影的本地内容工作集；所有公开方法只由客户端线程调用。
 *
 * <p>后台仅枚举、限额读取和解码本地档案，不访问世界、注册表或 UI。每个持续授权需求只尝试一次，
 * 成功和失败均由 advance 非阻塞发布；离域后释放，重新授权或 remember 可以重新取得来源。
 * clear 使在途结果作废；共享单 worker 与一个等待槽也约束换世界后尚未退出的旧读取。</p>
 *
 * <p>完整原始 QZBP 的 SHA-256 才是来源身份。此处只提供内容，不授予显示权限，调用方仍须核对
 * target 的授权、变换、锚点、边界和代次。文件字节由 request 的 byteBudget 限制，解码结构由 policy 限制；
 * 不另建磁盘存储，不持有编辑 session、世界或 GPU 资源。</p>
 */
public final class ProjectionBlueprintSources {

    public enum State { IDLE, READING, READY, FAILED }

    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(
        0, 1, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(1), runnable -> {
            Thread thread = new Thread(runnable, "Qz-Architect projection source reader");
            thread.setDaemon(true);
            return thread;
        });

    private final Set<String> retained = new HashSet<>();
    private final Map<String, Source> sources = new HashMap<>();
    private String handoffDigest;
    private Blueprint handoff;
    private Read pending;
    private long generation;

    /**
     * 移交 CREATE 已校验的原始内容；digest 必须由同一份上传 QZBP 的完整字节计算。
     * 仅保留最近一份待授权移交，避免回执先于授权清单时被 retain(empty) 丢弃；它不建立授权。
     */
    public void remember(Blueprint blueprint, String digest) {
        Objects.requireNonNull(blueprint, "blueprint");
        requireDigest(digest);
        handoff = blueprint;
        handoffDigest = digest;
        if (pending != null && digest.equals(pending.digest)) cancelPending();
        promoteHandoff();
    }

    /** 只返回当前 retain 工作集内已取得的来源；不会等待、读盘或授予授权。 */
    public Blueprint find(String digest) {
        Source source = sources.get(digest);
        return source == null ? null : source.blueprint;
    }

    public State state(String digest) {
        Source source = sources.get(digest);
        if (source != null) return source.state;
        return pending != null && pending.digest.equals(digest) ? State.READING : State.IDLE;
    }

    /** 已发布的失败原因；同一持续需求的失败不会逐帧重新扫描或打印。 */
    public String failure(String digest) {
        Source source = sources.get(digest);
        return source == null ? null : source.failure;
    }

    /**
     * 受理一个授权需求；false 表示未授权、已有结果或唯一读取槽正在使用，调用方可在后续 tick 再询问。
     * loader 和 policy 必须在客户端捕获；byteBudget 是读取前与读取中的单文件硬上限。
     */
    public boolean request(BlueprintFileLoader loader, BlueprintDecodePolicy policy, String digest, long byteBudget) {
        Objects.requireNonNull(loader, "loader");
        Objects.requireNonNull(policy, "policy");
        requireDigest(digest);
        if (byteBudget < 0L) throw new IllegalArgumentException("Source byte budget must not be negative");
        if (!retained.contains(digest) || sources.containsKey(digest) || pending != null) return false;
        if (byteBudget == 0L) {
            publish(digest, LoadResult.failed("本地投影内容读取预算为零", null));
            return false;
        }
        Read read = new Read(digest, generation,
            new FutureTask<>(() -> search(loader, policy, digest, Math.min(byteBudget, Integer.MAX_VALUE))));
        pending = read;
        try {
            IO.execute(read.task);
            return true;
        } catch (RejectedExecutionException failure) {
            pending = null;
            publish(digest, LoadResult.failed("本地投影内容读取队列已满", failure));
            return false;
        }
    }

    /** 在客户端 tick 采纳已完成结果；不等待后台，也不进行平台内容解析。 */
    public void advance() {
        Read read = pending;
        if (read == null || !read.task.isDone()) return;
        pending = null;
        if (read.generation != generation || !retained.contains(read.digest)) return;
        try {
            publish(read.digest, read.task.get());
        } catch (CancellationException cancelled) {
            // clear、离域或 remember 已转移责任；取消不是新的内容结论。
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            publish(read.digest, LoadResult.failed("采纳本地投影内容时被中断", interrupted));
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Error && !(cause instanceof LinkageError)) throw (Error) cause;
            publish(read.digest, LoadResult.failed("本地投影内容读取失败", cause));
        }
    }

    /** 每 tick 先同步当前授权可见 digest；工作集上限复用投影视图协议条数上限。 */
    public void retain(Set<String> digests) {
        Objects.requireNonNull(digests, "digests");
        if (digests.size() > BlueprintPlacementProtocol.VIEW_MAX_PROJECTIONS) {
            throw new IllegalArgumentException("Projection source working set exceeds view limit");
        }
        for (String digest : digests) requireDigest(digest);
        retained.clear();
        retained.addAll(digests);
        sources.keySet().retainAll(retained);
        if (pending != null && !retained.contains(pending.digest)) cancelPending();
        promoteHandoff();
    }

    /** 换世界、断线或 owner 释放时调用；迟到读取不能交付到新的工作集。 */
    public void clear() {
        generation++;
        cancelPending();
        retained.clear();
        sources.clear();
        handoff = null;
        handoffDigest = null;
    }

    private void promoteHandoff() {
        if (handoff == null || !retained.contains(handoffDigest)) return;
        sources.put(handoffDigest, Source.ready(handoff));
        handoff = null;
        handoffDigest = null;
    }

    private void cancelPending() {
        Read read = pending;
        pending = null;
        if (read == null) return;
        read.task.cancel(true);
        IO.remove(read.task);
    }

    private void publish(String digest, LoadResult result) {
        if (!retained.contains(digest)) return;
        if (result.blueprint != null) {
            sources.put(digest, Source.ready(result.blueprint));
            return;
        }
        sources.put(digest, new Source(State.FAILED, null, result.failure));
        String message = "无法取得授权投影的本地蓝图来源 " + digest + ": " + result.failure;
        if (result.cause == null) QzArchitect.LOG.warn(message);
        else QzArchitect.LOG.warn(message, result.cause);
    }

    private static LoadResult search(BlueprintFileLoader loader, BlueprintDecodePolicy policy,
        String digest, long byteBudget) throws IOException {
        checkCancelled();
        BlueprintFileLoader.Listing listing = loader.listForSourceRead(byteBudget);
        IOException firstFailure = null;
        for (BlueprintFileLoader.Entry entry : listing.getEntries()) {
            checkCancelled();
            if (entry.getByteLength() <= 0L || entry.getByteLength() > byteBudget) continue;
            byte[] bytes;
            try {
                bytes = readBounded(loader.getDirectory(), entry.getPath(), byteBudget);
            } catch (IOException failure) {
                if (firstFailure == null) firstFailure = failure;
                continue;
            }
            checkCancelled();
            if (!digest.equals(BudgetIdentity.digest(bytes))) continue;
            Blueprint blueprint = PlacementBlueprints.decode(bytes, policy);
            checkCancelled();
            return new LoadResult(blueprint, null, null);
        }
        String reason = "本地档案未找到摘要完全匹配且不超过 " + byteBudget + " 字节的 QZBP";
        if (!listing.isComplete()) reason += "；部分分组不可读取或被目录守卫排除";
        return LoadResult.failed(reason, firstFailure);
    }

    /** 先 stat 再定长读取，文件增长也不能越过预算；完整字节匹配后才允许解码。 */
    private static byte[] readBounded(Path directory, Path candidate, long byteBudget) throws IOException {
        Path path = BlueprintPaths.requireInside(directory, candidate, "Projection blueprint source");
        long size = Files.size(path);
        if (size <= 0L || size > byteBudget || size > Integer.MAX_VALUE) {
            throw new IOException("本地投影来源文件为空或超过字节预算");
        }
        byte[] bytes = new byte[(int) size];
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            int offset = 0;
            while (offset < bytes.length) {
                checkCancelled();
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) throw new IOException("本地投影来源文件在读取时缩短");
                offset += count;
            }
            if (input.read() != -1) throw new IOException("本地投影来源文件在读取时增长");
        }
        return bytes;
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Projection source read cancelled");
    }

    private static void requireDigest(String digest) {
        if (digest == null || digest.length() != 64) {
            throw new IllegalArgumentException("Projection source requires a full SHA-256 digest");
        }
        for (int i = 0; i < digest.length(); i++) {
            char digit = digest.charAt(i);
            if (!(digit >= '0' && digit <= '9') && !(digit >= 'a' && digit <= 'f')) {
                throw new IllegalArgumentException("Projection source digest must use lowercase hexadecimal");
            }
        }
    }

    private static final class Source {
        final State state;
        final Blueprint blueprint;
        final String failure;
        Source(State state, Blueprint blueprint, String failure) {
            this.state = state;
            this.blueprint = blueprint;
            this.failure = failure;
        }
        static Source ready(Blueprint blueprint) { return new Source(State.READY, blueprint, null); }
    }

    private static final class Read {
        final String digest;
        final long generation;
        final FutureTask<LoadResult> task;
        Read(String digest, long generation, FutureTask<LoadResult> task) {
            this.digest = digest;
            this.generation = generation;
            this.task = task;
        }
    }

    private static final class LoadResult {
        final Blueprint blueprint;
        final String failure;
        final Throwable cause;
        LoadResult(Blueprint blueprint, String failure, Throwable cause) {
            this.blueprint = blueprint;
            this.failure = failure;
            this.cause = cause;
        }
        static LoadResult failed(String failure, Throwable cause) {
            String detail = cause == null ? null : cause.getMessage();
            return new LoadResult(null, detail == null || detail.isEmpty() ? failure : failure + "：" + detail, cause);
        }
    }
}
