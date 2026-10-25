package club.heiqi.qz_architect.client.runtime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URLConnection;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import club.heiqi.qz_architect.QzArchitect;

/** 唯一受限本机目录的事件收件箱；所有方法中的文件访问只在本类后台线程执行。 */
final class RuntimeProbeFiles implements AutoCloseable {
    static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    static final int MAX_COMMAND_BYTES = 16 * 1024;
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final long MAX_JAR_BYTES = 512L * 1024L * 1024L;
    private static final long MAX_JOURNAL_BYTES = 8L * 1024L * 1024L;
    private static final int MAX_RESPONSES = 128;
    private final Path game;
    private final String session;
    private final Consumer<Command> receiver;
    private final Runnable activated, disabled;
    private final ThreadPoolExecutor io;
    private final Semaphore inFlight = new Semaphore(8);
    private final Object admission = new Object();
    private final Map<String, Command> accepted = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<String, Long> seen = new LinkedHashMap<>();
    private final ArrayDeque<Path> responses = new ArrayDeque<>();
    private volatile WatchService watcher;
    private volatile boolean enabled;
    private Path root, inbox, outbox;
    private Thread watchThread;

    RuntimeProbeFiles(Path game, String session, Consumer<Command> receiver, Runnable activated, Runnable disabled) {
        this.game = game.toAbsolutePath().normalize();
        this.session = session;
        this.receiver = receiver;
        this.activated = activated;
        this.disabled = disabled;
        io = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(16), action -> {
            Thread thread = new Thread(action, "qz-architect-probe-io"); thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    void start(boolean systemProperty) {
        io.execute(() -> bootstrap(systemProperty));
    }

    private void bootstrap(boolean systemProperty) {
        try {
            Path realGame = game.toRealPath();
            Path candidate = realGame.resolve("qz_architect").resolve("runtime");
            if (!systemProperty && !Files.isRegularFile(candidate.resolve("enable"), LinkOption.NOFOLLOW_LINKS)) {
                // 默认关闭，不创建任何诊断目录；只做这次后台开关读取，此后句柄无操作。
                io.shutdown(); return;
            }
            if (Files.exists(candidate.resolve("disable"), LinkOption.NOFOLLOW_LINKS)) { io.shutdown(); return; }
            root = directory(directory(realGame, "qz_architect"), "runtime");
            inbox = directory(root, "inbox");
            outbox = directory(root, "responses");
            loadResponses();
            WatchService opened = root.getFileSystem().newWatchService();
            watcher = opened;
            root.register(opened, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY,
                StandardWatchEventKinds.ENTRY_DELETE);
            inbox.register(opened, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
            if (closed.get()) { opened.close(); return; }
            enabled = true;
            lifecycleDirect("starting", null, 0L);
            activated.run();
            watchThread = new Thread(this::watch, "qz-architect-probe-watch");
            watchThread.setDaemon(true);
            watchThread.start();
        } catch (Exception failure) {
            enabled = false;
            QzArchitect.LOG.warn("[ArchitectRuntimeProbe] 本机诊断初始化失败: {}", failure.toString());
            closeWatcher();
            io.shutdown();
        }
    }

    private void watch() {
        try {
            scanInbox();
            while (!closed.get()) {
                WatchKey key = watcher.take();
                if (Files.exists(root.resolve("disable"), LinkOption.NOFOLLOW_LINKS)) {
                    enabled = false;
                    lifecycleDirect("disabled", null, 0L);
                    disabled.run();
                    return;
                }
                for (WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() == StandardWatchEventKinds.OVERFLOW) scanInbox();
                    else if (inbox.equals(key.watchable()) && event.context() instanceof Path) {
                        consume((Path) event.context());
                    }
                }
                if (!key.reset()) throw new IOException("本机收件箱 watcher 已失效");
            }
        } catch (ClosedWatchServiceException expected) {
            // close 唤醒阻塞 take；不轮询、不休眠。
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            enabled = false;
            QzArchitect.LOG.warn("[ArchitectRuntimeProbe] 本机诊断收件箱停止: {}", failure.toString());
            try { lifecycleDirect("io_error", null, 0L); } catch (IOException ignored) { }
            try { disabled.run(); } catch (RuntimeException ignored) { }
        } finally {
            closeWatcher();
        }
    }

    private void scanInbox() throws IOException {
        int examined = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(inbox, "*.json")) {
            for (Path entry : entries) {
                if (examined++ >= 64) {
                    QzArchitect.LOG.warn("[ArchitectRuntimeProbe] 收件箱启动/overflow 扫描达到上限；请采集后处理积压");
                    break;
                }
                consume(entry.getFileName());
            }
        }
    }

    private void consume(Path leaf) throws IOException {
        String name = leaf.toString();
        if (leaf.getNameCount() != 1 || !name.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}\\.json")) return;
        Path path = inbox.resolve(leaf);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        String id = name.substring(0, name.length() - ".json".length());
        Command command = null;
        try {
            checkDirectory(inbox);
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || Files.isSymbolicLink(path)) throw new IOException("命令必须是收件箱内的普通文件");
            if (attributes.size() > MAX_COMMAND_BYTES) throw new IOException("命令文件超过长度上限");
            byte[] body = readBounded(path, MAX_COMMAND_BYTES);
            String json = new String(body, StandardCharsets.UTF_8);
            checkDepth(json);
            JsonElement parsed = new JsonParser().parse(json);
            if (!parsed.isJsonObject()) throw new IllegalArgumentException("命令顶层必须是 JSON object");
            JsonObject object = parsed.getAsJsonObject();
            if (!id.equals(string(object, "id", true))) throw new IllegalArgumentException("id 必须与命令文件名相同");
            long expires = number(object, "expiresAtEpochMillis", true);
            long remaining = expires - System.currentTimeMillis();
            if (remaining <= 0L || remaining > 60_000L) throw new IllegalArgumentException("命令已过期或有效期超过本机上限");
            command = new Command(id, string(object, "op", true), string(object, "probeSession", false),
                number(object, "screenGeneration", false), string(object, "page", false), string(object, "target", false),
                string(object, "text", false), System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(remaining));
            if ("text".equals(command.op) && command.text == null) throw new IllegalArgumentException("text 命令缺少文本");
            long now = System.currentTimeMillis();
            Iterator<Map.Entry<String, Long>> previous = seen.entrySet().iterator();
            while (previous.hasNext()) if (previous.next().getValue().longValue() < now) previous.remove();
            if (seen.containsKey(id) || Files.exists(outbox.resolve(id + ".json"), LinkOption.NOFOLLOW_LINKS)) return;
            String refusal = null;
            synchronized (admission) {
                if (!enabled || closed.get()) refusal = "disabled";
                else if (seen.size() >= 256 || !inFlight.tryAcquire()) refusal = "busy";
                else {
                    command.reserved = true;
                    accepted.put(id, command);
                    seen.put(id, Long.valueOf(expires));
                }
            }
            // admission 只保护纯内存接收，客户端 close 不等待 watcher 的磁盘写入。
            if (refusal != null) {
                writeResponse(command, rejection(command, refusal, "disabled".equals(refusal)
                    ? "探针未启用或已退休" : "探针请求或去重窗口已满；未执行"));
                return;
            }
            receiver.accept(command);
        } catch (Exception failure) {
            if (command == null) command = new Command(id, "invalid", null, -1L, null, null, null, System.nanoTime());
            if (command.reserved) respond(command, rejection(command, "invalid_command", failure.toString()));
            else writeResponse(command, rejection(command, "invalid_command", failure.toString()));
        } finally {
            // 收件箱协议拥有已消费命令；请求与结论保留在响应与有界 JSONL 中。
            Files.deleteIfExists(path);
        }
    }

    void respond(Command command, JsonObject response) {
        synchronized (admission) {
            if (!command.responded.compareAndSet(false, true)) return;
            try {
                io.execute(() -> {
                    try {
                        if (response.has("snapshot")) hashArtifacts(response.getAsJsonObject("snapshot"));
                        writeResponse(command, response);
                    } catch (Exception failure) {
                        QzArchitect.LOG.warn("[ArchitectRuntimeProbe] 响应写入失败 id={} reason={}", command.id, failure.toString());
                        try { writeResponse(command, rejection(command, "io_error", failure.toString())); }
                        catch (IOException ignored) { }
                    } finally {
                        accepted.remove(command.id, command);
                        if (command.reserved) inFlight.release();
                    }
                });
            } catch (RejectedExecutionException rejected) {
                accepted.remove(command.id, command);
                if (command.reserved) inFlight.release();
                QzArchitect.LOG.warn("[ArchitectRuntimeProbe] 有界 I/O 队列拒绝 id={}", command.id);
            }
        }
    }

    private JsonObject rejection(Command command, String status, String reason) {
        JsonObject response = new JsonObject(); response.addProperty("schema", 1); response.addProperty("id", command.id);
        response.addProperty("op", command.op); response.addProperty("probeSession", session);
        response.addProperty("status", status); response.addProperty("reason", reason);
        response.addProperty("observedAtEpochMillis", System.currentTimeMillis()); return response;
    }

    private synchronized void writeResponse(Command command, JsonObject response) throws IOException {
        checkDirectory(outbox);
        response.addProperty("requestedProbeSession", command.session);
        response.addProperty("requestedScreenGeneration", command.screenGeneration);
        response.addProperty("target", command.target);
        response.addProperty("page", command.page);
        if (command.text != null) response.addProperty("textLength", command.text.length());
        byte[] body = GSON.toJson(response).getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_RESPONSE_BYTES) {
            response = rejection(command, "response_size_limit", "真实快照超过输出体积上限；没有写入截断 JSON");
            body = GSON.toJson(response).getBytes(StandardCharsets.UTF_8);
        }
        Path target = outbox.resolve(command.id + ".json");
        atomicWrite(target, body);
        responses.remove(target);
        responses.addLast(target);
        while (responses.size() > MAX_RESPONSES) Files.deleteIfExists(responses.removeFirst());
        JsonObject event = new JsonObject();
        event.addProperty("id", command.id); event.addProperty("op", command.op); event.addProperty("probeSession", session);
        event.addProperty("target", command.target); event.addProperty("page", command.page);
        event.addProperty("requestedScreenGeneration", command.screenGeneration);
        event.add("status", response.get("status")); event.add("reason", response.get("reason"));
        event.addProperty("writtenAtEpochMillis", System.currentTimeMillis());
        appendEvent(event);
    }

    private void loadResponses() throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(outbox, "*.json")) {
            for (Path path : entries) {
                if (!path.getFileName().toString().matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}\\.json")) continue;
                if (Files.isSymbolicLink(path)) throw new IOException("响应目录中存在符号链接");
                responses.addLast(path);
                if (responses.size() > MAX_RESPONSES) Files.deleteIfExists(responses.removeFirst());
            }
        }
    }

    private void appendEvent(JsonObject event) throws IOException {
        Path journal = root.resolve("events.jsonl");
        byte[] line = (GSON.toJson(event) + "\n").getBytes(StandardCharsets.UTF_8);
        checkRegularOrAbsent(journal);
        if (Files.exists(journal, LinkOption.NOFOLLOW_LINKS) && Files.size(journal) + line.length > MAX_JOURNAL_BYTES) {
            Path previous = root.resolve("events.previous.jsonl");
            checkRegularOrAbsent(previous);
            Files.move(journal, previous, StandardCopyOption.REPLACE_EXISTING);
        }
        try (java.io.OutputStream output = Files.newOutputStream(journal, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS)) { output.write(line); }
    }

    void lifecycle(String state, String pid, long screenGeneration) {
        try { io.execute(() -> {
            try { lifecycleDirect(state, pid, screenGeneration); }
            catch (IOException failure) { QzArchitect.LOG.warn("[ArchitectRuntimeProbe] 状态写入失败: {}", failure.toString()); }
        }); } catch (RejectedExecutionException ignored) { }
    }

    private synchronized void lifecycleDirect(String state, String pid, long generation) throws IOException {
        if (root == null) return;
        checkDirectory(root);
        JsonObject value = new JsonObject(); value.addProperty("schema", 1); value.addProperty("probeSession", session);
        value.addProperty("state", state); value.addProperty("pid", pid); value.addProperty("screenGeneration", generation);
        value.addProperty("updatedAtEpochMillis", System.currentTimeMillis());
        value.addProperty("enableRequiresRestart", true);
        atomicWrite(root.resolve("state.json"), GSON.toJson(value).getBytes(StandardCharsets.UTF_8));
    }

    private static void hashArtifacts(JsonObject snapshot) {
        if (!snapshot.has("artifacts")) return;
        for (JsonElement element : snapshot.getAsJsonArray("artifacts")) {
            JsonObject artifact = element.getAsJsonObject();
            try {
                JsonElement location = artifact.get("codeSource");
                if (location == null || location.isJsonNull()) continue;
                URI uri = URI.create(location.getAsString());
                if ("jar".equalsIgnoreCase(uri.getScheme())) {
                    // RFB 可发布具体 class 的 jar: URL；交给正式协议解析外层 JAR，保留原 codeSource。
                    URLConnection connection = uri.toURL().openConnection();
                    connection.setUseCaches(false);
                    if (!(connection instanceof JarURLConnection)) throw new IOException("CodeSource 的 jar 协议未提供 JarURLConnection");
                    // 只解析 URL，不 connect/getJarFile，避免为摘要额外打开或缓存 JAR 句柄。
                    uri = ((JarURLConnection) connection).getJarFileURL().toURI();
                }
                if (!"file".equalsIgnoreCase(uri.getScheme())) throw new IOException("CodeSource 外层不是本机 file URI");
                Path path = Paths.get(uri);
                BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class);
                if (!before.isRegularFile()) throw new IOException("CodeSource 为开发目录，无法提供 JAR SHA256");
                if (before.size() > MAX_JAR_BYTES) throw new IOException("CodeSource 超过后台哈希体积上限");
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long read = 0L;
                try (InputStream input = Files.newInputStream(path)) {
                    byte[] buffer = new byte[64 * 1024];
                    for (int count; (count = input.read(buffer)) >= 0;) {
                        read += count;
                        if (read > MAX_JAR_BYTES) throw new IOException("CodeSource 在读取期间超出体积上限");
                        digest.update(buffer, 0, count);
                    }
                }
                BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class);
                if (read != before.size() || before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime()))
                    throw new IOException("CodeSource 在哈希期间变化；摘要不作为稳定制品证据");
                StringBuilder hex = new StringBuilder();
                for (byte value : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
                artifact.addProperty("sha256", hex.toString()); artifact.addProperty("bytes", read);
                artifact.addProperty("hashState", "observed");
                artifact.addProperty("hashObservation", "摘要针对当前磁盘 CodeSource 文件；不证明全部已加载 class 字节与替换后的磁盘一致");
            } catch (Exception failure) {
                artifact.addProperty("hashState", "unavailable"); artifact.addProperty("hashReason", failure.toString());
            }
        }
    }

    private static Path directory(Path parent, String name) throws IOException {
        checkDirectory(parent);
        Path path = parent.resolve(name);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(path);
        checkDirectory(path); return path;
    }
    private static void checkDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)
            || !path.toAbsolutePath().normalize().equals(path.toRealPath())) throw new IOException("诊断目录不允许符号链接、junction 或路径逃逸: " + path);
    }
    private static void checkRegularOrAbsent(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
            && (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)))
            throw new IOException("诊断输出不允许链接或特殊文件: " + path);
    }
    private static void atomicWrite(Path target, byte[] body) throws IOException {
        checkDirectory(target.getParent()); checkRegularOrAbsent(target);
        Path temporary = target.resolveSibling("." + target.getFileName() + ".tmp");
        try {
            try (java.io.OutputStream output = Files.newOutputStream(temporary, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) { output.write(body); }
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(temporary); }
    }
    private static byte[] readBounded(Path path, int maximum) throws IOException {
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            for (int count; (count = input.read(buffer)) >= 0;) {
                if (output.size() + count > maximum) throw new IOException("命令读取超过体积上限");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }
    private static void checkDepth(String json) {
        int depth = 0; boolean quoted = false, escape = false;
        for (int i = 0; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (quoted) {
                if (escape) escape = false; else if (ch == '\\') escape = true; else if (ch == '"') quoted = false;
            } else if (ch == '"') quoted = true;
            else if (ch == '{' || ch == '[') { if (++depth > 8) throw new IllegalArgumentException("命令嵌套超过上限"); }
            else if (ch == '}' || ch == ']') depth--;
        }
    }
    private static String string(JsonObject value, String key, boolean required) {
        JsonElement field = value.get(key);
        if (field == null || field.isJsonNull()) {
            if (required) throw new IllegalArgumentException("缺少字段 " + key); return null;
        }
        if (!field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(key + " 必须是字符串");
        return field.getAsString();
    }
    private static long number(JsonObject value, String key, boolean required) {
        JsonElement field = value.get(key);
        if (field == null || field.isJsonNull()) {
            if (required) throw new IllegalArgumentException("缺少字段 " + key); return -1L;
        }
        return Long.parseLong(field.getAsString());
    }

    private void closeWatcher() {
        WatchService current = watcher;
        if (current != null) try { current.close(); } catch (IOException ignored) { }
    }
    @Override public void close() {
        synchronized (admission) {
            if (!closed.compareAndSet(false, true)) return;
            enabled = false;
            closeWatcher();
            // 包括已接收但尚未进入客户端域的命令；迟到回调不会覆盖这次单次结算。
            for (Command command : accepted.values()) respond(command, rejection(command, "closed", "探针生命周期已结束；未结算命令已退休"));
            lifecycle("closed", null, 0L);
            // 不在客户端线程等待磁盘；队列有界且仅含已采集的纯值，结算后线程退出。
            io.shutdown();
        }
    }

    static final class Command {
        final String id, op, session, page, target, text;
        final long screenGeneration, deadlineNanos;
        final AtomicBoolean responded = new AtomicBoolean();
        boolean reserved;
        Command(String id, String op, String session, long generation, String page, String target, String text, long deadline) {
            this.id = id; this.op = op; this.session = session; screenGeneration = generation;
            this.page = page; this.target = target; this.text = text; deadlineNanos = deadline;
        }
    }
}
