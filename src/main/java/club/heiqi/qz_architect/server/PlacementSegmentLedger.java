package club.heiqi.qz_architect.server;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 有界的段级责任账本；先原子落盘状态，再由调用方推进业务提交水位。
 * 该类只保存纯数据，不访问世界、Minecraft 对象或后台线程。
 */
public final class PlacementSegmentLedger {
    public enum Status { PREPARED, COMMITTED, CLEANUP_PENDING }

    public static final class Entry {
        private final String runId;
        private final long segment;
        private final Status status;
        private final String diagnostic;
        Entry(String runId, long segment, Status status, String diagnostic) {
            this.runId = runId; this.segment = segment; this.status = status; this.diagnostic = diagnostic;
        }
        public String runId() { return runId; }
        public long segment() { return segment; }
        public Status status() { return status; }
        public String diagnostic() { return diagnostic; }
    }

    private final Path file;
    private final int maxEntries;
    private final Map<String, Entry> entries = new LinkedHashMap<String, Entry>();

    public PlacementSegmentLedger(File file, int maxEntries) throws IOException {
        if (file == null) throw new NullPointerException("file");
        if (maxEntries <= 0) throw new IllegalArgumentException("maxEntries must be positive");
        this.file = file.toPath();
        this.maxEntries = maxEntries;
        load();
    }

    public synchronized void prepare(String runId, long segment, String unitId) throws IOException {
        String key = key(runId, segment);
        Entry existing = entries.get(key);
        if (existing != null) return;
        if (entries.size() >= maxEntries) throw new IOException("Placement ledger capacity exhausted");
        put(key, new Entry(runId, segment, Status.PREPARED, unitId));
    }

    public synchronized void commit(String runId, long segment) throws IOException {
        String key = key(runId, segment);
        Entry existing = entries.get(key);
        if (existing == null) throw new IllegalStateException("Cannot commit unprepared segment: " + key);
        if (existing.status == Status.COMMITTED) return;
        put(key, new Entry(runId, segment, Status.COMMITTED, existing.diagnostic));
    }

    public synchronized void markCleanupPending(String runId, long segment, String diagnostic) throws IOException {
        if (diagnostic == null || diagnostic.isEmpty()) throw new IllegalArgumentException("Missing cleanup diagnostic");
        String key = key(runId, segment);
        Entry existing = entries.get(key);
        if (existing == null) {
            if (entries.size() >= maxEntries) throw new IOException("Placement ledger capacity exhausted");
            put(key, new Entry(runId, segment, Status.CLEANUP_PENDING, diagnostic));
        } else {
            put(key, new Entry(runId, segment, Status.CLEANUP_PENDING, diagnostic));
        }
    }

    public synchronized Status status(String runId, long segment) {
        Entry entry = entries.get(key(runId, segment));
        return entry == null ? null : entry.status;
    }

    public synchronized String diagnostic(String runId, long segment) {
        Entry entry = entries.get(key(runId, segment));
        return entry == null ? null : entry.diagnostic;
    }

    public synchronized long commitWatermark(String runId) {
        long watermark = -1L;
        for (Entry entry : entries.values()) {
            if (entry.runId.equals(runId) && entry.status == Status.COMMITTED && entry.segment > watermark) watermark = entry.segment;
        }
        return watermark;
    }

    public synchronized List<Entry> recoverPending() {
        List<Entry> result = new ArrayList<Entry>();
        for (Entry entry : entries.values()) {
            if (entry.status != Status.COMMITTED) result.add(entry);
        }
        return Collections.unmodifiableList(result);
    }

    private void put(String key, Entry entry) throws IOException {
        Entry previous = entries.put(key, entry);
        try {
            persist();
        } catch (IOException failure) {
            if (previous == null) entries.remove(key);
            else entries.put(key, previous);
            throw failure;
        }
    }

    private void load() throws IOException {
        if (!Files.isRegularFile(file)) return;
        Properties properties = new Properties();
        InputStream input = Files.newInputStream(file);
        try { properties.load(input); } finally { input.close(); }
        for (String key : properties.stringPropertyNames()) {
            if (!key.startsWith("entry.")) continue;
            String[] parts = properties.getProperty(key).split("\t", -1);
            if (parts.length < 4) continue;
            String runId = decode(parts[0]);
            long segment = Long.parseLong(parts[1]);
            Status status = Status.valueOf(parts[2]);
            String diagnostic = decode(parts[3]);
            if (entries.size() >= maxEntries) throw new IOException("Placement ledger exceeds capacity");
            entries.put(key.substring("entry.".length()), new Entry(runId, segment, status, diagnostic));
        }
    }

    private void persist() throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Properties properties = new Properties();
        for (Map.Entry<String, Entry> item : entries.entrySet()) {
            Entry entry = item.getValue();
            properties.setProperty("entry." + item.getKey(), encode(entry.runId) + "\t" + entry.segment + "\t"
                + entry.status.name() + "\t" + encode(entry.diagnostic == null ? "" : entry.diagnostic));
        }
        Path temporary = file.resolveSibling(file.getFileName().toString() + ".tmp");
        boolean moved = false;
        OutputStream output = Files.newOutputStream(temporary);
        try {
            properties.store(output, "Qz Architect placement segment ledger");
            output.close();
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) { try { Files.deleteIfExists(temporary); } catch (IOException ignored) { } }
            try { output.close(); } catch (IOException ignored) { }
        }
    }

    private static String key(String runId, long segment) {
        if (runId == null || runId.isEmpty()) throw new IllegalArgumentException("Missing run id");
        return encode(runId) + "." + segment;
    }
    private static String encode(String value) { return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
    private static String decode(String value) { return new String(Base64.getUrlDecoder().decode(value), java.nio.charset.StandardCharsets.UTF_8); }
}
