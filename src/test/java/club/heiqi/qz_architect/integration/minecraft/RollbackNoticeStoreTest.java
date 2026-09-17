package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import club.heiqi.qz_architect.server.RollbackNotice;

public class RollbackNoticeStoreTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void noticesSurviveARoundTrip() throws Exception {
        File world = temporaryFolder.newFolder("round-trip-world");
        RollbackNotice first = notice("Alice", 0, 10, 64, 20, 12, 66, 22, 27L, false, 1_700_000_000_000L);
        RollbackNotice second = notice("Bob", -1, -5, 30, -6, -3, 32, -4, 8L, true, 1_700_000_100_000L);

        assertTrue(RollbackNoticeStore.append(world, first));
        assertTrue(RollbackNoticeStore.append(world, second));

        List<RollbackNotice> notices = RollbackNoticeStore.read(world);
        assertEquals(2, notices.size());
        assertEquals(first, notices.get(0));
        assertEquals(second, notices.get(1));
    }

    @Test
    public void malformedEntriesOnlyLoseThemselves() throws Exception {
        File world = temporaryFolder.newFolder("malformed-world");
        RollbackNoticeStore.append(world, notice("Alice", 0, 1, 2, 3, 4, 5, 6, 7L, false, 8L));

        // 手工往同一文件塞一条坏条目（player 键在、但为空串 → 构造器拒绝）。
        Path file = world.toPath().resolve("qz_architect").resolve("rollback-notices.nbt");
        net.minecraft.nbt.NBTTagCompound root = net.minecraft.nbt.CompressedStreamTools.read(file.toFile());
        net.minecraft.nbt.NBTTagList list = root.getTagList("notices", 10);
        net.minecraft.nbt.NBTTagCompound broken = new net.minecraft.nbt.NBTTagCompound();
        broken.setString("player", "");
        list.appendTag(broken);
        net.minecraft.nbt.CompressedStreamTools.write(root, file.toFile());

        // 一条坏只损失它自己：修复前整份降级为空，而下一次 append（read + add + write）会把它覆盖掉。
        List<RollbackNotice> notices = RollbackNoticeStore.read(world);
        assertEquals(1, notices.size());
        assertEquals("Alice", notices.get(0).getPlayerName());
    }

    @Test
    public void multipleNoticesForOnePlayerKeepAppendOrder() throws Exception {
        File world = temporaryFolder.newFolder("order-world");
        RollbackNoticeStore.append(world, notice("Alice", 0, 1, 0, 0, 1, 0, 0, 1L, false, 10L));
        RollbackNoticeStore.append(world, notice("Alice", -1, 2, 0, 0, 2, 0, 0, 2L, true, 20L));

        List<RollbackNotice> drained = RollbackNoticeStore.drainFor(world, "Alice");
        assertEquals(2, drained.size());
        assertEquals(10L, drained.get(0).getTimestampMillis());
        assertEquals(20L, drained.get(1).getTimestampMillis());
        assertTrue(RollbackNoticeStore.read(world).isEmpty());
    }

    @Test
    public void drainRemovesOnlyTheMatchingPlayersNotices() throws Exception {
        File world = temporaryFolder.newFolder("drain-world");
        RollbackNoticeStore.append(world, notice("Alice", 0, 1, 2, 3, 4, 5, 6, 11L, false, 1L));
        RollbackNoticeStore.append(world, notice("Bob", 0, 7, 8, 9, 10, 11, 12, 13L, true, 2L));

        // 名字匹配不区分大小写（离线名单与登录名大小写可能不同）。
        List<RollbackNotice> drained = RollbackNoticeStore.drainFor(world, "alice");
        assertEquals(1, drained.size());
        assertEquals("Alice", drained.get(0).getPlayerName());

        assertEquals(1, RollbackNoticeStore.read(world).size());
        assertEquals("Bob", RollbackNoticeStore.read(world).get(0).getPlayerName());
        // 第二次取走同一个人不应再拿到东西（通知只出一次）。
        assertTrue(RollbackNoticeStore.drainFor(world, "Alice").isEmpty());

        List<RollbackNotice> rest = RollbackNoticeStore.drainFor(world, "Bob");
        assertEquals(1, rest.size());
        assertTrue(rest.get(0).isIncomplete());
        // 全部取走后文件应被删除，而不是留一个空列表。
        assertTrue(RollbackNoticeStore.read(world).isEmpty());
        assertFalse(world.toPath().resolve("qz_architect").resolve("rollback-notices.nbt").toFile().exists());
    }

    @Test
    public void missingOrCorruptedStorageReadsAsEmpty() throws Exception {
        File missing = temporaryFolder.newFolder("missing-world");
        assertTrue(RollbackNoticeStore.read(missing).isEmpty());
        assertTrue(RollbackNoticeStore.drainFor(missing, "Alice").isEmpty());
        assertTrue(RollbackNoticeStore.read(null).isEmpty());

        File corrupted = temporaryFolder.newFolder("corrupted-world");
        Path directory = corrupted.toPath().resolve("qz_architect");
        Files.createDirectories(directory);
        Files.write(directory.resolve("rollback-notices.nbt"), new byte[] { 1, 2, 3, 4, 5 });
        assertTrue(RollbackNoticeStore.read(corrupted).isEmpty());
    }

    @Test
    public void entriesWithoutAPlayerNameAreSkipped() throws Exception {
        File world = temporaryFolder.newFolder("partial-world");
        Path directory = world.toPath().resolve("qz_architect");
        Files.createDirectories(directory);
        net.minecraft.nbt.NBTTagCompound root = new net.minecraft.nbt.NBTTagCompound();
        net.minecraft.nbt.NBTTagList list = new net.minecraft.nbt.NBTTagList();
        list.appendTag(new net.minecraft.nbt.NBTTagCompound());
        root.setTag("notices", list);
        net.minecraft.nbt.CompressedStreamTools.write(
            root, directory.resolve("rollback-notices.nbt").toFile());

        assertTrue(RollbackNoticeStore.read(world).isEmpty());
    }

    @Test
    public void appendRejectsNullWorldDirectory() {
        assertFalse(RollbackNoticeStore.append(null, notice("Alice", 0, 0, 0, 0, 0, 0, 0, 1L, false, 1L)));
    }

    private static RollbackNotice notice(
        String player,
        int dimension,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ,
        long restored,
        boolean incomplete,
        long timestamp) {
        return new RollbackNotice(
            player, dimension, minX, minY, minZ, maxX, maxY, maxZ, restored, incomplete, timestamp);
    }

}
