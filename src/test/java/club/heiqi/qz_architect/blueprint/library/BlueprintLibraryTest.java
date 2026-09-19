package club.heiqi.qz_architect.blueprint.library;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;

/**
 * 服务端蓝图库的纯逻辑用例（批次 145；批次 148 补「存得下就拼得回」与权限化读取面）。
 *
 * <p><b>核心判据是「库里有 = 下载得下来」</b>：逐片帧从库读回必须与生成期逐字节一致，且
 * {@code header + 各片载荷} 的整份摘要必须等于 meta 里记下的摘要——库是下载的唯一内容真源，它一旦错位
 * （或 header 没落盘），玩家拿到的就是坏档案或根本拼不出档案，而这类错误在「只测元数据」的用例里看不出来。</p>
 */
public class BlueprintLibraryTest {

    private static final byte[] HEADER = new byte[] { 0x51, 0x5A, 0x42, 0x50 };

    private static BlueprintMetadata metadata(String id, String name, String owner, Visibility visibility) {
        return new BlueprintMetadata(id, name, owner, "玩家-" + owner, 1000L, visibility,
            new BlueprintMetadata.Bounds(0, 10L, 64L, 20L, 13L, 67L, 23L, 1L, 2L, 3L));
    }

    private static ShardStore store(Path directory, long cellCount, int cellsPerShard) throws Exception {
        ShardPlan plan = ShardPlan.of(cellCount, cellsPerShard);
        ShardStore shards = ShardStore.create(directory, plan, HEADER);
        for (long cell = 0; cell < cellCount; cell++) {
            shards.appendCell(cell, cellBytes(cell));
        }
        shards.complete();
        return shards;
    }

    private static void storeEntry(BlueprintLibrary library, Path staging, String id, String owner, Visibility visibility)
        throws Exception {
        ShardStore shards = store(staging, 2L, 1);
        try {
            library.store(metadata(id, id, owner, visibility), shards);
        } finally {
            shards.close();
        }
    }

    /** 变长 cell：片载荷长度不等，才能暴露「按固定长度切」这类错位。 */
    private static byte[] cellBytes(long cell) {
        byte[] bytes = new byte[3 + (int) (cell % 4)];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) (cell * 31 + index);
        }
        return bytes;
    }

    @Test
    public void aStoredBlueprintIsReadableShardByShardAfterReopen() throws Exception {
        Path root = Files.createTempDirectory("qz-library");
        Path staging = Files.createTempDirectory("qz-library-staging");
        ShardStore shards = store(staging, 5L, 2);
        byte[][] frames = new byte[shards.shardCount()][];
        for (int shard = 0; shard < frames.length; shard++) {
            frames[shard] = shards.readShardFrame(shard);
        }

        BlueprintEntry stored = BlueprintLibrary.open(root)
            .store(metadata("bp-1", "测试塔", "owner-a", Visibility.PRIVATE), shards);
        shards.close();

        BlueprintLibrary reopened = BlueprintLibrary.open(root);
        BlueprintAccess.Viewer ownerA = new BlueprintAccess.Viewer("owner-a", false, false);
        BlueprintEntry found = reopened.findVisible("bp-1", ownerA);
        assertNotNull("入库的蓝图必须能被重建的索引找到", found);
        assertEquals("5 cell / 每片 2 ⇒ 3 片", 3, found.shardCount());
        assertEquals(stored.digest(), found.digest());
        assertEquals(stored.contentBytes(), found.contentBytes());
        assertEquals("测试塔", found.metadata().name());
        assertEquals("owner-a", found.metadata().ownerId());
        assertEquals(1000L, found.metadata().createdAt());
        assertEquals(Visibility.PRIVATE, found.metadata().visibility());
        assertEquals("几何必须随元数据往返", 10L, found.metadata().bounds().minX());
        assertEquals(3L, found.metadata().bounds().originZ());
        assertEquals(1, reopened.list().size());
        assertArrayEquals("header 必须原样落盘往返（下载侧靠它拼档案）", HEADER, found.headerBytes());
        MessageDigest overall = MessageDigest.getInstance("SHA-256");
        overall.update(found.headerBytes());
        for (int shard = 0; shard < frames.length; shard++) {
            byte[] fromLibrary = reopened.readShardFrame("bp-1", shard, ownerA);
            assertArrayEquals("入库后逐片帧必须与源逐字节一致", frames[shard], fromLibrary);
            overall.update(ShardHeader.payloadOf(fromLibrary));
        }
        assertEquals("库里的 header + 片必须还原出整份摘要（「库里有」等于「下载得下来」）",
            found.digest(), hex(overall.digest()));
        assertNull("未知 id 不得读到片", reopened.readShardFrame("missing", 0, ownerA));
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value >> 4) & 0xF, 16));
            text.append(Character.forDigit(value & 0xF, 16));
        }
        return text.toString();
    }

    @Test
    public void visibilityChangesSurviveAReopen() throws Exception {
        Path root = Files.createTempDirectory("qz-library-visibility");
        Path staging = Files.createTempDirectory("qz-library-visibility-staging");
        BlueprintLibrary library = BlueprintLibrary.open(root);
        storeEntry(library, staging, "bp-2", "owner-a", Visibility.PRIVATE);

        BlueprintAccess.Viewer ownerA = new BlueprintAccess.Viewer("owner-a", false, false);
        assertEquals("未知 id 切换可见性按不存在回答", VisibilityChange.NOT_FOUND,
            library.setVisibility("missing", Visibility.PUBLIC, ownerA));
        assertEquals(VisibilityChange.CHANGED, library.setVisibility("bp-2", Visibility.PUBLIC, ownerA));

        assertEquals(Visibility.PUBLIC,
            BlueprintLibrary.open(root).findVisible("bp-2", ownerA).metadata().visibility());
    }

    /** 权限四条硬语义：创建者全见、他人只见公开、服主与 OP 不受限、非创建者不得改他人公开状态。 */
    @Test
    public void accessFollowsTheRuling() throws Exception {
        Path root = Files.createTempDirectory("qz-library-access");
        Path staging = Files.createTempDirectory("qz-library-access-staging");
        BlueprintLibrary library = BlueprintLibrary.open(root);
        storeEntry(library, staging, "own-private", "owner-a", Visibility.PRIVATE);
        storeEntry(library, staging, "own-public", "owner-a", Visibility.PUBLIC);
        storeEntry(library, staging, "other-private", "owner-b", Visibility.PRIVATE);

        BlueprintAccess.Viewer ownerA = new BlueprintAccess.Viewer("owner-a", false, false);
        BlueprintAccess.Viewer ownerB = new BlueprintAccess.Viewer("owner-b", false, false);
        BlueprintAccess.Viewer operator = new BlueprintAccess.Viewer("owner-b", false, true);
        BlueprintAccess.Viewer serverOwner = new BlueprintAccess.Viewer("owner-b", true, false);

        assertEquals("创建者看到自己的两份 + 公开的一份", 2, library.visible(ownerA).size());
        assertEquals("他人看到公开的一份 + 自己的一份", 2, library.visible(ownerB).size());
        assertEquals("OP 不受限", 3, library.visible(operator).size());
        assertEquals("服主不受限", 3, library.visible(serverOwner).size());
        assertTrue(BlueprintAccess.canChangeVisibility(library.find("own-private"), ownerA));
        assertFalse("非创建者不得改他人蓝图的公开状态",
            BlueprintAccess.canChangeVisibility(library.find("own-private"), ownerB));
        assertTrue("OP 可改任意蓝图", BlueprintAccess.canChangeVisibility(library.find("other-private"), operator));

        // 权限化读取面：不可见按「不存在」回答，不给存在性探测接口
        assertNull("不可见蓝图按不存在回答", library.findVisible("other-private", ownerA));
        assertNull("不可见的蓝图不得读到片", library.readShardFrame("other-private", 0, ownerA));
        assertNull("特权角色拿到 null 只可能是真不存在", library.findVisible("missing", serverOwner));
        assertNotNull("公开蓝图对所有连接者可见", library.findVisible("own-public", ownerB));
        assertNotNull("OP 可读任意蓝图", library.findVisible("other-private", operator));

        // 可见性切换的三值结果（拒绝语义显式，且「不可见」不泄露存在性）
        assertEquals("看得见但不是自己的：明确拒绝", VisibilityChange.FORBIDDEN,
            library.setVisibility("own-public", Visibility.PRIVATE, ownerB));
        assertEquals("看不见的蓝图按不存在回答（不泄露存在性）", VisibilityChange.NOT_FOUND,
            library.setVisibility("own-private", Visibility.PUBLIC, ownerB));
        assertEquals("服主可改任意蓝图", VisibilityChange.CHANGED,
            library.setVisibility("other-private", Visibility.PUBLIC, serverOwner));
        assertNotNull("特权角色改成公开后，他人即可见", library.findVisible("other-private", ownerA));
        assertEquals("可见不等于可改：他人仍无切换权", VisibilityChange.FORBIDDEN,
            library.setVisibility("other-private", Visibility.PRIVATE, ownerA));
    }

    @Test
    public void aCorruptedEntryIsSkippedInsteadOfBreakingTheLibrary() throws Exception {
        Path root = Files.createTempDirectory("qz-library-corrupted");
        Path staging = Files.createTempDirectory("qz-library-corrupted-staging");
        storeEntry(BlueprintLibrary.open(root), staging, "healthy", "owner-a", Visibility.PUBLIC);

        Path broken = Files.createDirectories(root.resolve("broken"));
        Files.write(broken.resolve("meta"), "name=缺 id\nvisibility=PUBLIC\n".getBytes(StandardCharsets.UTF_8));

        // 少 header 的条目拼不回档案：必须按畸形条目跳过，不能让「库里有」变成「下载不下来」
        storeEntry(BlueprintLibrary.open(root), staging, "headerless", "owner-a", Visibility.PUBLIC);
        Path headerlessMeta = root.resolve("headerless").resolve("meta");
        StringBuilder stripped = new StringBuilder();
        for (String line : Files.readAllLines(headerlessMeta, StandardCharsets.UTF_8)) {
            if (!line.startsWith("header=")) {
                stripped.append(line).append('\n');
            }
        }
        Files.write(headerlessMeta, stripped.toString().getBytes(StandardCharsets.UTF_8));

        BlueprintLibrary reopened = BlueprintLibrary.open(root);
        assertEquals("畸形条目被跳过，健康条目照常可读", 1, reopened.size());
        assertNotNull(reopened.find("healthy"));
        assertNull(reopened.find("broken"));
        assertNull("缺 header 的条目不进索引", reopened.find("headerless"));
    }
}
