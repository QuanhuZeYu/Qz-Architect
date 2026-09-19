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

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;

/**
 * 服务端蓝图库的纯逻辑用例（批次 145）。
 *
 * <p><b>核心判据是「入库不改数据」</b>：逐片帧从库读回必须与生成期逐字节一致——库是下载的唯一内容真源，
 * 它一旦错位，玩家拿到的就是坏档案，而这类错误在「只测元数据」的用例里看不出来。</p>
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
        BlueprintEntry found = reopened.find("bp-1");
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
        for (int shard = 0; shard < frames.length; shard++) {
            assertArrayEquals("入库后逐片帧必须与源逐字节一致", frames[shard], reopened.readShardFrame("bp-1", shard));
        }
        assertNull("未知 id 不得读到片", reopened.readShardFrame("missing", 0));
    }

    @Test
    public void visibilityChangesSurviveAReopen() throws Exception {
        Path root = Files.createTempDirectory("qz-library-visibility");
        Path staging = Files.createTempDirectory("qz-library-visibility-staging");
        BlueprintLibrary library = BlueprintLibrary.open(root);
        storeEntry(library, staging, "bp-2", "owner-a", Visibility.PRIVATE);

        assertNull("未知 id 切换可见性返回 null", library.setVisibility("missing", Visibility.PUBLIC));
        library.setVisibility("bp-2", Visibility.PUBLIC);

        assertEquals(Visibility.PUBLIC, BlueprintLibrary.open(root).find("bp-2").metadata().visibility());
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

        assertEquals("创建者看到自己的两份 + 公开的一份", 2, BlueprintAccess.visibleTo(library.list(), ownerA).size());
        assertEquals("他人看到公开的一份 + 自己的一份", 2, BlueprintAccess.visibleTo(library.list(), ownerB).size());
        assertEquals("OP 不受限", 3, BlueprintAccess.visibleTo(library.list(), operator).size());
        assertEquals("服主不受限", 3, BlueprintAccess.visibleTo(library.list(), serverOwner).size());
        assertTrue(BlueprintAccess.canChangeVisibility(library.find("own-private"), ownerA));
        assertFalse("非创建者不得改他人蓝图的公开状态",
            BlueprintAccess.canChangeVisibility(library.find("own-private"), ownerB));
        assertTrue("OP 可改任意蓝图", BlueprintAccess.canChangeVisibility(library.find("other-private"), operator));
    }

    @Test
    public void aCorruptedEntryIsSkippedInsteadOfBreakingTheLibrary() throws Exception {
        Path root = Files.createTempDirectory("qz-library-corrupted");
        Path staging = Files.createTempDirectory("qz-library-corrupted-staging");
        storeEntry(BlueprintLibrary.open(root), staging, "healthy", "owner-a", Visibility.PUBLIC);

        Path broken = Files.createDirectories(root.resolve("broken"));
        Files.write(broken.resolve("meta"), "name=缺 id\nvisibility=PUBLIC\n".getBytes(StandardCharsets.UTF_8));

        BlueprintLibrary reopened = BlueprintLibrary.open(root);
        assertEquals("畸形条目被跳过，健康条目照常可读", 1, reopened.size());
        assertNotNull(reopened.find("healthy"));
        assertNull(reopened.find("broken"));
    }
}
