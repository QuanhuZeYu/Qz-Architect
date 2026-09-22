package club.heiqi.qz_architect.server;

import static org.junit.Assert.*;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;

public class RefundObservationTest {
    static RefundObservation fact(MaterialIdentity key, String summary) {
        return new RefundObservation("same-event", 7L, 2, 11L, 13L, -1,
            new int[] {1, 64, 2, 1, 65, 2}, key, Long.MAX_VALUE, summary,
            123456L, 1L, "minecraft:stone", Integer.valueOf(3));
    }

    @Test
    public void unicodeAndCompleteIdentityStayBoundedWithoutLosingLongAmounts() {
        String huge = String.join("", java.util.Collections.nCopies(20000, "汉😀\"\n"));
        RefundObservation first = fact(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:huge", 7, huge + "a"), huge);
        RefundObservation second = fact(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:huge", 7, huge + "b"), huge);
        byte[] bytes = first.encode();
        assertTrue(bytes.length <= 4096);
        assertEquals(10, bytes[bytes.length - 1]);
        JsonObject json = new JsonParser().parse(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject other = new JsonParser().parse(new String(second.encode(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(Long.MAX_VALUE, json.get("amount").getAsLong());
        assertTrue(json.get("summary").getAsString().getBytes(StandardCharsets.UTF_8).length <= 1024);
        assertNotEquals(json.get("identityDigest"), other.get("identityDigest"));
        JsonObject absent = json(fact(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:item", 0, null), "unknown"));
        JsonObject empty = json(fact(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:item", 0, ""), "unknown"));
        assertNotEquals(absent.get("identityDigest"), empty.get("identityDigest"));
    }

    @Test
    public void fixedSlotsRepairCrashTailsAndRotateEvenWithEqualTimes() throws Exception {
        Path directory = Files.createTempDirectory("refund-slots-");
        Path unrelated = directory.resolve("keep.txt");
        Files.write(unrelated, "keep".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 3; i++) {
            Files.write(directory.resolve("refund-" + i + ".jsonl"), fullLine(i));
            Files.setLastModifiedTime(directory.resolve("refund-" + i + ".jsonl"), FileTime.fromMillis(1000));
        }
        RefundObservationStore store = new RefundObservationStore(directory);
        store.configure(4096);
        for (int i = 3; i < 9; i++) store.append(fullLine(i));
        java.util.Set<Integer> retained = new java.util.HashSet<Integer>();
        for (int i = 0; i < 3; i++) {
            byte[] bytes = Files.readAllBytes(directory.resolve("refund-" + i + ".jsonl"));
            assertEquals(4096, bytes.length);
            retained.add(new JsonParser().parse(new String(bytes, StandardCharsets.UTF_8))
                .getAsJsonObject().get("id").getAsInt());
        }
        assertEquals(new java.util.HashSet<Integer>(Arrays.asList(6, 7, 8)), retained);
        Path crash = directory.resolve("refund-2.jsonl");
        Files.write(crash, "{\"ok\":1}\n{\"partial".getBytes(StandardCharsets.UTF_8));
        new RefundObservationStore(directory).configure(4096);
        assertEquals("{\"ok\":1}\n", new String(Files.readAllBytes(crash), StandardCharsets.UTF_8));
        Files.write(crash, new byte[262145]);
        store.configure(4096);
        assertEquals(0L, Files.size(crash));
        assertEquals("keep", new String(Files.readAllBytes(unrelated), StandardCharsets.UTF_8));
    }

    @Test
    public void queueCountBytesAndStoppingLeaseAreIndependentHardBounds() throws Exception {
        Path world = Files.createTempDirectory("refund-queue-");
        RefundObservationSink sink = new RefundObservationSink(world);
        ReentrantLock lock = (ReentrantLock) field(sink, "lock");
        lock.lock();
        try {
            for (int i = 0; i < 128; i++) assertTrue(sink.tryOffer(fullLine(i)));
            assertFalse(sink.tryOffer(fullLine(129)));
            assertEquals(4096 * 128, field(sink, "queuedBytes"));
            assertEquals(524288, field(sink, "queuedBytes"));
            // 工作器被此锁挡住，停机仍必须按期限返回，并保留旧路径租约。
            long start = System.nanoTime();
            sink.close();
            assertTrue(System.nanoTime() - start < 2_000_000_000L);
            RefundObservationSink replacement = new RefundObservationSink(world);
            assertFalse(replacement.tryOffer(fullLine(1)));
            replacement.close();
        } finally {
            lock.unlock();
            sink.close();
            ((Thread) field(sink, "worker")).join(2000L);
        }
        RefundObservationSink bytesSink = new RefundObservationSink(Files.createTempDirectory("refund-byte-limit-"));
        ReentrantLock bytesLock = (ReentrantLock) field(bytesSink, "lock");
        bytesLock.lock();
        try {
            set(bytesSink, "applied", new ServerPlacementConfig.RefundLimits(262144, 128, 4096));
            assertTrue(bytesSink.tryOffer(fullLine(1)));
            assertFalse(bytesSink.tryOffer(new byte[] {'{', '}', '\n'}));
        } finally { bytesLock.unlock(); bytesSink.close(); }
    }

    @Test
    public void failedConfigurationAndBrokenSlotsDropInsteadOfAppending() throws Exception {
        Path world = Files.createTempDirectory("refund-disk-failure-");
        Path directory = world.resolve("refund-observations");
        Files.createDirectories(directory.resolve("refund-2.jsonl"));
        RefundObservationSink sink = new RefundObservationSink(world);
        sink.publish(fact(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:item", 0, null), "unknown"));
        sink.close();
        assertTrue(((java.util.concurrent.atomic.AtomicInteger) field(sink, "dropped")).get() > 0);
        assertFalse(Files.exists(directory.resolve("refund-0.jsonl")));
        Path healthy = Files.createTempDirectory("refund-broken-slot-");
        RefundObservationStore store = new RefundObservationStore(healthy);
        store.configure(4096);
        Files.createDirectory(healthy.resolve("refund-2.jsonl"));
        assertThrows(java.io.IOException.class, () -> store.append(fullLine(1)));
        Files.delete(healthy.resolve("refund-2.jsonl"));
        assertThrows(java.io.IOException.class, () -> store.append(fullLine(2)));
        store.configure(8192);
        store.append(fullLine(3));
        // 降限时一个旧槽不可打开，也不能回到旧的大上限继续写其他槽。
        Files.createDirectory(healthy.resolve("refund-0.jsonl"));
        assertThrows(java.io.IOException.class, () -> store.configure(4096));
        assertThrows(java.io.IOException.class, () -> store.append(fullLine(4)));
        assertEquals(4096L, Files.size(healthy.resolve("refund-2.jsonl")));
        Files.delete(healthy.resolve("refund-0.jsonl"));
        store.configure(4096);
        store.append(fullLine(5));
    }

    private static byte[] fullLine(int id) {
        String prefix = "{\"id\":" + id + ",\"padding\":\"";
        byte[] bytes = new byte[4096];
        Arrays.fill(bytes, (byte) 'x');
        byte[] head = prefix.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(head, 0, bytes, 0, head.length);
        bytes[4093] = '"'; bytes[4094] = '}'; bytes[4095] = '\n';
        return bytes;
    }

    private static JsonObject json(RefundObservation fact) {
        return new JsonParser().parse(new String(fact.encode(), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
