package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.library.BlueprintEntry;
import club.heiqi.qz_architect.blueprint.library.BlueprintMetadata;
import club.heiqi.qz_architect.blueprint.library.Visibility;

/**
 * 库端点线协议的用例：四种请求 + 两种回执的往返与畸形拒绝。
 *
 * <p>判据是「编解码不丢语义」：id / 片号 / 可见性、以及条目描述的全部字段（几何、归属、派生量、header）
 * 都必须原样往返——线协议一旦丢字段，客户端拿到的是「看起来对、下载下来错」的结果。</p>
 */
public class BlueprintLibraryProtocolTest {

    /** 32 字节摘要：SHA-256 是 {@code BlueprintEntry} 的长度硬约束，两个构造入口都按它校验。 */
    private static final byte[] DIGEST = {
        1, 2, 3, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    };

    private static BlueprintEntry entry(String id, Visibility visibility) {
        return BlueprintEntry.of(
            new BlueprintMetadata(id, "塔-" + id, "owner-a", "玩家甲", 1234L, visibility,
                new BlueprintMetadata.Bounds(-1, -30L, 4L, -20L, 50L, 200L, 70L, 5L, 2L, 3L)),
            3,
            DIGEST,
            4096L,
            new byte[] { 0x51, 0x5A, 0x42, 0x50, 7 });
    }

    @Test
    public void everyRequestKindRoundTrips() throws Exception {
        BlueprintLibraryProtocol.Request list = BlueprintLibraryProtocol.decodeRequest(
            BlueprintLibraryProtocol.encodeRequest(BlueprintLibraryProtocol.Request.list()));
        assertEquals(BlueprintLibraryProtocol.Kind.LIST, list.kind());

        BlueprintLibraryProtocol.Request head = BlueprintLibraryProtocol.decodeRequest(
            BlueprintLibraryProtocol.encodeRequest(BlueprintLibraryProtocol.Request.head("bp-1")));
        assertEquals(BlueprintLibraryProtocol.Kind.HEAD, head.kind());
        assertEquals("bp-1", head.blueprintId());

        BlueprintLibraryProtocol.Request shard = BlueprintLibraryProtocol.decodeRequest(
            BlueprintLibraryProtocol.encodeRequest(BlueprintLibraryProtocol.Request.shard("bp-2", 17)));
        assertEquals(BlueprintLibraryProtocol.Kind.SHARD, shard.kind());
        assertEquals("bp-2", shard.blueprintId());
        assertEquals(17, shard.shardIndex());

        BlueprintLibraryProtocol.Request toggle = BlueprintLibraryProtocol.decodeRequest(
            BlueprintLibraryProtocol.encodeRequest(
                BlueprintLibraryProtocol.Request.setVisibility("bp-3", Visibility.PUBLIC)));
        assertEquals(BlueprintLibraryProtocol.Kind.SET_VISIBILITY, toggle.kind());
        assertEquals("bp-3", toggle.blueprintId());
        assertEquals(Visibility.PUBLIC, toggle.visibility());
    }

    @Test
    public void malformedRequestsAreRejected() throws Exception {
        assertThrows(IOException.class, () -> BlueprintLibraryProtocol.decodeRequest(new byte[] { 1, 2, 3 }));
        assertThrows(IllegalArgumentException.class, () -> BlueprintLibraryProtocol.Request.shard("bp-1", -1));
        assertThrows(IllegalArgumentException.class, () -> BlueprintLibraryProtocol.Request.head(""));

        byte[] encoded = BlueprintLibraryProtocol.encodeRequest(BlueprintLibraryProtocol.Request.list());
        byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
        assertThrows("尾随字节必须拒绝", IOException.class,
            () -> BlueprintLibraryProtocol.decodeRequest(trailing));

        byte[] unknownKind = encoded.clone();
        unknownKind[5] = (byte) 0x7F;
        assertThrows("未知请求类型必须拒绝", IOException.class,
            () -> BlueprintLibraryProtocol.decodeRequest(unknownKind));

        byte[] badMagic = encoded.clone();
        badMagic[0] = (byte) 0x7F;
        assertFalse("魔数不符不得被识别为库请求", BlueprintLibraryProtocol.isLibraryRequest(badMagic));
        assertTrue("库请求必须能被魔数识别", BlueprintLibraryProtocol.isLibraryRequest(encoded));
        assertFalse("捕获端点帧不得被误判为库请求", BlueprintLibraryProtocol.isLibraryRequest(
            BlueprintCaptureProtocol.encodeRequest(new BlueprintCaptureProtocol.Request(
                1L, 0, 0, 0, 0, 15, 15, 15, "qz_architect:capture/test", "name", 0L, 0L, 0L))));
    }

    @Test
    public void listRoundTripsAllEntryFields() throws Exception {
        List<BlueprintLibraryProtocol.Summary> summaries = BlueprintLibraryProtocol.decodeList(
            BlueprintLibraryProtocol.encodeList(Arrays.asList(
                entry("bp-1", Visibility.PRIVATE), entry("bp-2", Visibility.PUBLIC))));

        assertEquals(2, summaries.size());
        BlueprintLibraryProtocol.Summary first = summaries.get(0);
        assertEquals("bp-1", first.id());
        assertEquals("塔-bp-1", first.name());
        assertEquals("owner-a", first.ownerId());
        assertEquals("玩家甲", first.ownerName());
        assertEquals(1234L, first.createdAt());
        assertEquals(Visibility.PRIVATE, first.visibility());
        assertEquals("维度必须原样往返", -1, first.bounds().dimension());
        assertEquals(-30L, first.bounds().minX());
        assertEquals(200L, first.bounds().maxY());
        assertEquals(70L, first.bounds().maxZ());
        assertEquals(3L, first.bounds().originZ());
        assertEquals(3, first.shardCount());
        assertEquals(4096L, first.contentBytes());
        assertEquals("摘要以十六进制文本往返的长度", 64, first.digest().length());
        assertEquals("摘要以十六进制文本往返的前缀", "01020304", first.digest().substring(0, 8));
        assertEquals(Visibility.PUBLIC, summaries.get(1).visibility());

        assertTrue("空库是可表达的结果", BlueprintLibraryProtocol.decodeList(
            BlueprintLibraryProtocol.encodeList(Collections.<BlueprintEntry>emptyList())).isEmpty());
    }

    @Test
    public void entryRoundTripCarriesTheHeader() throws Exception {
        BlueprintLibraryProtocol.Entry decoded = BlueprintLibraryProtocol.decodeEntry(
            BlueprintLibraryProtocol.encodeEntry(entry("bp-9", Visibility.PRIVATE)));

        assertEquals("bp-9", decoded.summary().id());
        assertEquals(3, decoded.summary().shardCount());
        assertArrayEquals("header 必须原样往返（客户端靠它拼整份档案）",
            new byte[] { 0x51, 0x5A, 0x42, 0x50, 7 }, decoded.headerBytes());

        byte[] encoded = BlueprintLibraryProtocol.encodeEntry(entry("bp-9", Visibility.PRIVATE));
        byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
        assertThrows(IOException.class, () -> BlueprintLibraryProtocol.decodeEntry(trailing));
    }

    /**
     * <b>畸形帧必须被拒绝，不得静默接受</b>（第 70 路 R70-O1）：严格 UTF-8 与未知可见性码此前只有注释声明、
     * 没有防线——两端同源时这不构成越权，但契约声称的拒绝语义必须有守卫。
     */
    @Test
    public void malformedStringsAndUnknownVisibilityCodesAreRejected() throws Exception {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(frame);
        output.writeInt(0x515A4C52); // QZLR
        output.writeByte(1);         // 版本
        output.writeByte(2);         // Kind.SHARD
        output.writeInt(2);          // 蓝图 id 的字节长度
        output.write(new byte[] { (byte) 0xC3, 0x28 }); // 非法 UTF-8 序列
        output.flush();
        assertThrows("非 UTF-8 的蓝图 id 必须拒绝", IOException.class,
            () -> BlueprintLibraryProtocol.decodeRequest(frame.toByteArray()));

        byte[] toggle = BlueprintLibraryProtocol.encodeRequest(
            BlueprintLibraryProtocol.Request.setVisibility("bp-1", Visibility.PUBLIC));
        byte[] unknownVisibility = toggle.clone();
        unknownVisibility[unknownVisibility.length - 1] = (byte) 9;
        assertThrows("未知可见性码必须拒绝", IOException.class,
            () -> BlueprintLibraryProtocol.decodeRequest(unknownVisibility));
    }

    @Test
    public void statusesRejectUnknownWireValues() throws Exception {
        assertThrows(IOException.class, () -> BlueprintLibraryProtocol.Status.fromWire("NOT_A_STATUS"));
        assertEquals(BlueprintLibraryProtocol.Status.NOT_FOUND,
            BlueprintLibraryProtocol.Status.fromWire("NOT_FOUND"));
        assertEquals(404, BlueprintLibraryProtocol.errorCode(BlueprintLibraryProtocol.Status.NOT_FOUND));
    }
}
