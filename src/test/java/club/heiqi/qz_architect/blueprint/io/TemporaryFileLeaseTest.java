package club.heiqi.qz_architect.blueprint.io;

import java.nio.file.Files;
import java.nio.file.Path;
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
}
