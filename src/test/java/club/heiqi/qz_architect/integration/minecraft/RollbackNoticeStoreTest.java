package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.server.RollbackNotice;
import club.heiqi.qz_architect.server.RollbackNotice.Kind;

/**
 * <b>作业结果告知的唯一读写链</b>（Q17 泛化后）。
 *
 * <p>判据分三层：① 三种世界处置各自能原样往返（kind 是显式码，不靠裸布尔）；② 缺 kind / 未知 kind 的条目
 * <b>不被猜成</b>某一类，只损失它自己；③ 存储健康事实（storageFailure）与运行事实（operation / phase）随
 * 告知一起保留。</p>
 */
public class RollbackNoticeStoreTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void noticesSurviveARoundTrip() throws Exception {
        File world = temporaryFolder.newFolder("round-trip-world");
        RollbackNotice first = notice("Alice", 0, 10, 64, 20, 12, 66, 22, 27L,
            Kind.ROLLBACK_COMPLETE, 1_700_000_000_000L);
        RollbackNotice second = notice("Bob", -1, -5, 30, -6, -3, 32, -4, 8L,
            Kind.ROLLBACK_INCOMPLETE, 1_700_000_100_000L);

        assertTrue(RollbackNoticeStore.append(world, first));
        assertTrue(RollbackNoticeStore.append(world, second));

        List<RollbackNotice> notices = RollbackNoticeStore.read(world);
        assertEquals(2, notices.size());
        assertEquals(first, notices.get(0));
        assertEquals(second, notices.get(1));
    }

    /** 三种世界处置的 kind / operation / phase 都要显式往返，不能只回一个"回滚了没有"。 */
    @Test
    public void everyDispositionKindRoundTripsExplicitly() throws Exception {
        File world = temporaryFolder.newFolder("kinds-world");
        RollbackNotice complete = notice("Alice", 0, 0, 64, 0, 1, 64, 1, 3L,
            Kind.ROLLBACK_COMPLETE, 1L);
        RollbackNotice incomplete = notice("Alice", 0, 0, 64, 0, 1, 64, 1, 3L,
            Kind.ROLLBACK_INCOMPLETE, 2L);
        RollbackNotice interrupted = interrupted("Alice", 0, 0, 64, 0, 1, 64, 1, 5L, 3L);

        assertTrue(RollbackNoticeStore.append(world, complete));
        assertTrue(RollbackNoticeStore.append(world, incomplete));
        assertTrue(RollbackNoticeStore.append(world, interrupted));

        List<RollbackNotice> notices = RollbackNoticeStore.read(world);
        assertEquals(3, notices.size());
        assertEquals(Kind.ROLLBACK_COMPLETE, notices.get(0).getKind());
        assertEquals(Kind.ROLLBACK_INCOMPLETE, notices.get(1).getKind());
        assertEquals(Kind.INTERRUPTED_NOT_ROLLED_BACK, notices.get(2).getKind());
        assertEquals(Operation.REMOVE, notices.get(0).getOperation());
        assertEquals(Operation.BUILD, notices.get(2).getOperation());
        assertEquals(RunPhase.INTERRUPTED, notices.get(2).getPhase());
        assertTrue("回滚不完整只由 ROLLBACK_INCOMPLETE 承认", notices.get(1).isIncomplete());
        assertFalse("中断未回滚不是回滚不完整", notices.get(2).isIncomplete());
        assertTrue(notices.get(2).isInterruptedNotRolledBack());
    }

    /** 存储健康事实是独立字段：非空往返，无故障时为 null。 */
    @Test
    public void storageFailureSurvivesTheRoundTrip() throws Exception {
        File world = temporaryFolder.newFolder("storage-world");
        RollbackNotice notice = new RollbackNotice(
            "Alice", 0, 0, 64, 0, 1, 64, 1, 4L,
            Kind.INTERRUPTED_NOT_ROLLED_BACK, Operation.BUILD, RunPhase.INTERRUPTED,
            "disk full", 7L);
        assertTrue(RollbackNoticeStore.append(world, notice));

        RollbackNotice read = RollbackNoticeStore.read(world).get(0);
        assertEquals("disk full", read.getStorageFailure());
        assertNull("没有故障时必须是 null，不得填哨兵串",
            notice("Bob", 0, 0, 0, 0, 0, 0, 0, 1L, Kind.ROLLBACK_COMPLETE, 8L).getStorageFailure());
    }

    /**
     * <b>旧载体缺 kind 时绝不被猜成新结论</b>：只剩裸 {@code incomplete} 布尔的条目按缺必需字段跳过，
     * 而同文件里的新条目照常读回（单条坏只损失它自己）。
     */
    @Test
    public void entriesWithoutAnExplicitKindAreNotGuessed() throws Exception {
        File world = temporaryFolder.newFolder("legacy-world");
        assertTrue(RollbackNoticeStore.append(world, notice("Alice", 0, 1, 2, 3, 4, 5, 6, 7L,
            Kind.ROLLBACK_COMPLETE, 8L)));

        Path file = world.toPath().resolve("qz_architect").resolve("rollback-notices.nbt");
        net.minecraft.nbt.NBTTagCompound root = net.minecraft.nbt.CompressedStreamTools.read(file.toFile());
        net.minecraft.nbt.NBTTagList list = root.getTagList("notices", 10);
        net.minecraft.nbt.NBTTagCompound legacy = new net.minecraft.nbt.NBTTagCompound();
        legacy.setString("player", "Alice");
        legacy.setLong("restored", 9L);
        legacy.setBoolean("incomplete", true);
        legacy.setLong("time", 10L);
        list.appendTag(legacy);
        net.minecraft.nbt.CompressedStreamTools.write(root, file.toFile());

        List<RollbackNotice> notices = RollbackNoticeStore.read(world);
        assertEquals("旧布尔载体不得被当成某一种新处置", 1, notices.size());
        assertEquals(Kind.ROLLBACK_COMPLETE, notices.get(0).getKind());
    }

    /** 未知 kind 码必须拒收（当前格式单一，不做兼容读）。 */
    @Test
    public void unknownKindCodeIsRejected() throws Exception {
        File world = temporaryFolder.newFolder("unknown-kind-world");
        Path directory = world.toPath().resolve("qz_architect");
        Files.createDirectories(directory);
        net.minecraft.nbt.NBTTagCompound root = new net.minecraft.nbt.NBTTagCompound();
        net.minecraft.nbt.NBTTagList list = new net.minecraft.nbt.NBTTagList();
        net.minecraft.nbt.NBTTagCompound entry = new net.minecraft.nbt.NBTTagCompound();
        entry.setString("player", "Alice");
        entry.setInteger("kind", 99);
        entry.setInteger("operation", Operation.REMOVE.getCode());
        entry.setInteger("phase", RunPhase.FAILED.getCode());
        list.appendTag(entry);
        root.setTag("notices", list);
        net.minecraft.nbt.CompressedStreamTools.write(root, directory.resolve("rollback-notices.nbt").toFile());

        assertTrue("未知 kind 码不得被当成任何已知处置", RollbackNoticeStore.read(world).isEmpty());
    }

    @Test
    public void malformedEntriesOnlyLoseThemselves() throws Exception {
        File world = temporaryFolder.newFolder("malformed-world");
        RollbackNoticeStore.append(world, notice("Alice", 0, 1, 2, 3, 4, 5, 6, 7L,
            Kind.ROLLBACK_COMPLETE, 8L));

        // 手工往同一文件塞一条坏条目（player 键在、但为空串 → 构造器拒绝）。
        Path file = world.toPath().resolve("qz_architect").resolve("rollback-notices.nbt");
        net.minecraft.nbt.NBTTagCompound root = net.minecraft.nbt.CompressedStreamTools.read(file.toFile());
        net.minecraft.nbt.NBTTagList list = root.getTagList("notices", 10);
        net.minecraft.nbt.NBTTagCompound broken = new net.minecraft.nbt.NBTTagCompound();
        broken.setString("player", "");
        broken.setInteger("kind", Kind.ROLLBACK_COMPLETE.getCode());
        broken.setInteger("operation", Operation.REMOVE.getCode());
        broken.setInteger("phase", RunPhase.CANCELLED.getCode());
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
        RollbackNoticeStore.append(world, notice("Alice", 0, 1, 0, 0, 1, 0, 0, 1L,
            Kind.ROLLBACK_COMPLETE, 10L));
        RollbackNoticeStore.append(world, notice("Alice", -1, 2, 0, 0, 2, 0, 0, 2L,
            Kind.ROLLBACK_INCOMPLETE, 20L));

        List<RollbackNotice> drained = RollbackNoticeStore.drainFor(world, "Alice");
        assertEquals(2, drained.size());
        assertEquals(10L, drained.get(0).getTimestampMillis());
        assertEquals(20L, drained.get(1).getTimestampMillis());
        assertTrue(RollbackNoticeStore.read(world).isEmpty());
    }

    @Test
    public void drainRemovesOnlyTheMatchingPlayersNotices() throws Exception {
        File world = temporaryFolder.newFolder("drain-world");
        RollbackNoticeStore.append(world, notice("Alice", 0, 1, 2, 3, 4, 5, 6, 11L,
            Kind.ROLLBACK_COMPLETE, 1L));
        RollbackNoticeStore.append(world, notice("Bob", 0, 7, 8, 9, 10, 11, 12, 13L,
            Kind.ROLLBACK_INCOMPLETE, 2L));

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
        assertTrue("MOVE / REMOVE 的「回滚不完整」原义保留", rest.get(0).isIncomplete());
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
        assertFalse(RollbackNoticeStore.append(null, notice("Alice", 0, 0, 0, 0, 0, 0, 0, 1L,
            Kind.ROLLBACK_COMPLETE, 1L)));
    }

    /** 一次"回滚"类告知：操作是 REMOVE，相位随完整性（完整 = 放弃、不完整 = 失败）。 */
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
        Kind kind,
        long timestamp) {
        return new RollbackNotice(
            player, dimension, minX, minY, minZ, maxX, maxY, maxZ, restored,
            kind, Operation.REMOVE,
            kind == Kind.ROLLBACK_INCOMPLETE ? RunPhase.FAILED : RunPhase.CANCELLED,
            null, timestamp);
    }

    /** 一次"中断未回滚"告知：BUILD 停机形态（操作 FILL，相位 INTERRUPTED）。 */
    private static RollbackNotice interrupted(
        String player,
        int dimension,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ,
        long placed,
        long timestamp) {
        return new RollbackNotice(
            player, dimension, minX, minY, minZ, maxX, maxY, maxZ, placed,
            Kind.INTERRUPTED_NOT_ROLLED_BACK, Operation.BUILD, RunPhase.INTERRUPTED, null, timestamp);
    }
}
