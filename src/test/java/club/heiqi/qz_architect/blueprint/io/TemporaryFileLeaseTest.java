package club.heiqi.qz_architect.blueprint.io;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Assert;
import org.junit.Test;

public class TemporaryFileLeaseTest {
    @Test public void recoveryCannotDeleteActiveLeasesOrUnownedFiles() throws Exception {
        Path directory = Files.createTempDirectory("temporary-lease-test");
        Path foreign = directory.resolve("foreign.bin");
        Files.write(foreign, new byte[] { 7 });
        TemporaryFileLease lease = TemporaryFileLease.create(directory);
        Path data = lease.path();
        Files.write(data, new byte[] { 1, 2, 3 });
        Assert.assertEquals(0, TemporaryFileLease.recover(directory, 32));
        Assert.assertArrayEquals(new byte[] { 1, 2, 3 }, Files.readAllBytes(data));
        Assert.assertTrue(lease.release());
        Assert.assertFalse(Files.exists(data));
        Assert.assertArrayEquals(new byte[] { 7 }, Files.readAllBytes(foreign));
        Files.delete(foreign);
        Files.delete(directory.resolve(".qz-architect-temporary"));
        Files.delete(directory);
    }

    @Test public void foreignSiblingKeepsOwnershipUntilCleanupCanFinish() throws Exception {
        Path directory = Files.createTempDirectory("temporary-lease-test");
        TemporaryFileLease lease = TemporaryFileLease.create(directory);
        Path entry = lease.path().getParent();
        Path foreign = entry.resolve("foreign.bin");
        Files.write(foreign, new byte[] { 9 });
        Assert.assertFalse(lease.release());
        Assert.assertTrue(Files.exists(entry.resolve("owner")));
        Assert.assertEquals(0, TemporaryFileLease.recover(directory, 1));
        Assert.assertArrayEquals(new byte[] { 9 }, Files.readAllBytes(foreign));
        Files.delete(foreign);
        Assert.assertEquals(1, TemporaryFileLease.recover(directory, 1));
        Assert.assertFalse(Files.exists(entry));
        Files.delete(directory.resolve(".qz-architect-temporary"));
        Files.delete(directory);
    }

    @Test public void failedDeletionHandsOffToPersistentRecordAndNeverRecursivelyDeletes() throws Exception {
        Path directory = Files.createTempDirectory("temporary-lease-test");
        TemporaryFileLease lease = TemporaryFileLease.create(directory);
        Path data = lease.path();
        // 非空目录稳定制造真实删除失败，避免依赖操作系统权限或注入测试专用 IO 分支。
        Files.delete(data);
        Files.createDirectory(data);
        Path obstacle = data.resolve("foreign.txt");
        Files.write(obstacle, new byte[] { 9 });
        Assert.assertFalse(lease.release());
        Assert.assertEquals(0, TemporaryFileLease.recover(directory, 1));
        Assert.assertTrue(Files.exists(obstacle));
        Files.delete(obstacle);
        // 恢复只依赖磁盘记录，不需要原租约对象或原作业继续推进。
        Assert.assertEquals(1, TemporaryFileLease.recover(directory, 1));
        Assert.assertFalse(Files.exists(data));
        Assert.assertTrue(lease.release());
        Files.delete(directory.resolve(".qz-architect-temporary"));
        Files.delete(directory);
    }

    @Test public void stuckPrefixCannotStarveTrailingOrphansAcrossBoundedRecoveries() throws Exception {
        Path directory = Files.createTempDirectory("temporary-lease-test");
        Path root = directory.resolve(".qz-architect-temporary");
        // owner 标记样板取自真实租约落盘，测试不复制格式常量：租约持锁期间 owner 被 Windows
        // 强制锁挡住无法读取，先制造一次 data 删除失败的 release 交接（锁随之释放、记录留盘），
        // 读完样板即清掉该条目。手工铺条目 = 模拟进程崩溃后 FileLock 自动释放、owner/data 留盘的现场。
        TemporaryFileLease probe = TemporaryFileLease.create(directory);
        Path probeEntry = probe.path().getParent();
        Path probeData = probe.path();
        Files.delete(probeData);
        Files.createDirectory(probeData);
        Files.write(probeData.resolve("obstacle.bin"), new byte[] { 9 });
        Assert.assertFalse(probe.release());
        byte[] ownerMark = Files.readAllBytes(probeEntry.resolve("owner"));
        Files.delete(probeData.resolve("obstacle.bin"));
        Files.delete(probeData);
        Files.delete(probeEntry.resolve("owner"));
        Files.delete(probeEntry);
        int stuckCount = 3;
        int orphanCount = 5;
        // 卡壳位（回收失败项）：data 是含障碍的非空目录，删除必然失败，稳定占据扫描窗口。
        // 名字取 0000… 前缀且先创建：在按名字序（NTFS）与按创建序两种常见目录枚举序下都在
        // 扫描前缀，旧的固定前缀扫描会把每轮预算全耗在卡壳位上、永久饿死后缀孤儿——
        // 这正是本测试要防的回归；轮转水位扫描必须与枚举序无关地把后缀孤儿全部轮到。
        for (int i = 0; i < stuckCount; i++) {
            Path entry = root.resolve(String.format("00000000-0000-0000-0000-%012d", i));
            Files.createDirectories(entry);
            Files.write(entry.resolve("owner"), ownerMark);
            Path obstacle = entry.resolve("data").resolve("obstacle.bin");
            Files.createDirectories(obstacle.getParent());
            Files.write(obstacle, new byte[] { 9 });
        }
        // 孤儿（可回收的崩溃残留）：owner/data 布局齐全、无锁持有，名字排在后缀。
        List<Path> orphans = new ArrayList<Path>();
        for (int j = 0; j < orphanCount; j++) {
            Path entry = root.resolve(String.format("ffffffff-ffff-ffff-ffff-%012d", j));
            Files.createDirectories(entry);
            Files.write(entry.resolve("owner"), ownerMark);
            Files.write(entry.resolve("data"), new byte[] { 1, 2, 3 });
            orphans.add(entry);
        }
        // 孤儿数超过单次扫描上限：分多次有界回收必须靠覆盖轮转把孤儿全部轮到，后缀不被饿死。
        int budget = 2;
        int maxRounds = stuckCount + orphanCount + 1;
        int reclaimed = 0;
        int rounds = 0;
        while (reclaimed < orphanCount && rounds < maxRounds) {
            int cleaned = TemporaryFileLease.recover(directory, budget);
            Assert.assertTrue("单次回收数不得超过扫描上限 " + budget, cleaned <= budget);
            reclaimed += cleaned;
            rounds++;
        }
        Assert.assertEquals("持续调用必须把后缀孤儿全部轮转回收，不得饿死", orphanCount, reclaimed);
        for (Path entry : orphans) Assert.assertFalse(Files.exists(entry));
        // 卡壳位的回收失败语义不变：障碍还在时不被误删，记录保留。
        for (int i = 0; i < stuckCount; i++) {
            Assert.assertTrue(Files.exists(
                root.resolve(String.format("00000000-0000-0000-0000-%012d", i)).resolve("owner")));
        }
        // 障碍移除后卡壳位照常被回收，恢复只依赖磁盘记录。
        for (int i = 0; i < stuckCount; i++) {
            Files.delete(root.resolve(String.format("00000000-0000-0000-0000-%012d", i))
                .resolve("data").resolve("obstacle.bin"));
        }
        int tail = 0;
        for (int round = 0; round < maxRounds; round++) tail += TemporaryFileLease.recover(directory, budget);
        Assert.assertEquals(stuckCount, tail);
        Files.delete(root);
        Files.delete(directory);
    }
}
