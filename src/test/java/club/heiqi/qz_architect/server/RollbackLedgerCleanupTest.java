package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * 启动清扫：只删除上一次运行残留的溢出账本临时件，不碰同目录的其它文件。
 *
 * <p>为什么值得一条用例：清扫是<b>删除</b>操作，判据写宽一点就会误删玩家数据
 * （同目录里还有 {@code rollback-notices.nbt} 这种真正的持久件）。这里把"删什么、不删什么"
 * 固定下来。</p>
 */
public class RollbackLedgerCleanupTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void removesOnlyOrphanedSpillFiles() throws Exception {
        Path world = temporaryFolder.newFolder("world").toPath();
        Path directory = Files.createDirectories(world.resolve("qz_architect"));

        Path orphanA = Files.write(directory.resolve("rollback-ledger-123.tmp"), new byte[] { 1, 2, 3 });
        Path orphanB = Files.write(directory.resolve("rollback-ledger-456.tmp"), new byte[] { 4, 5 });
        Path notices = Files.write(directory.resolve("rollback-notices.nbt"), new byte[] { 9 });
        Path unrelated = Files.write(directory.resolve("notes.txt"), new byte[] { 7 });
        Path wrongSuffix = Files.write(directory.resolve("rollback-ledger-789.bak"), new byte[] { 8 });

        int removed = RollbackLedger.cleanOrphanedSpillFiles(world);

        assertEquals("只应删掉两个孤儿溢出件", 2, removed);
        assertFalse(Files.exists(orphanA));
        assertFalse(Files.exists(orphanB));
        assertTrue("持久留痕不得被删", Files.exists(notices));
        assertTrue("无关文件不得被删", Files.exists(unrelated));
        assertTrue("后缀不匹配不得被删", Files.exists(wrongSuffix));
    }

    @Test
    public void isSafeWhenThereIsNothingToCleanOrNoDirectory() throws Exception {
        Path world = temporaryFolder.newFolder("empty-world").toPath();

        assertEquals("目录不存在时应安静返回 0", 0, RollbackLedger.cleanOrphanedSpillFiles(world));
        assertEquals("null 世界目录应安静返回 0", 0, RollbackLedger.cleanOrphanedSpillFiles(null));

        Path directory = Files.createDirectories(world.resolve("qz_architect"));
        Files.write(directory.resolve("rollback-notices.nbt"), "keep".getBytes(StandardCharsets.UTF_8));
        assertEquals("无孤儿件时返回 0", 0, RollbackLedger.cleanOrphanedSpillFiles(world));
        assertTrue(Files.exists(directory.resolve("rollback-notices.nbt")));
    }

    @Test
    public void isIdempotentAcrossRepeatedRuns() throws Exception {
        Path world = temporaryFolder.newFolder("repeat-world").toPath();
        Path directory = Files.createDirectories(world.resolve("qz_architect"));
        Files.write(directory.resolve("rollback-ledger-a.tmp"), new byte[] { 1 });

        assertEquals(1, RollbackLedger.cleanOrphanedSpillFiles(world));
        assertEquals("重复清扫必须无事可做", 0, RollbackLedger.cleanOrphanedSpillFiles(world));
    }
}
