package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;

/**
 * Windows 目录 junction（重解析点）守卫测试。
 *
 * <p>为什么单独一类：junction 由 {@code mklink /J} 创建、<b>不需要</b>管理员或开发者模式，而 Java
 * 既不把它当符号链接（{@code Files.isSymbolicLink} 为 {@code false}）又把它当目录
 * （{@code isDirectory(NOFOLLOW_LINKS)} 为 {@code true}）。只查「是不是符号链接」的守卫会把它当成
 * 合法的一层分组，于是「档案目录之外的文件一个字节都不许动」被静默作废——根外的 {@code *.qzbp}
 * 会被列出来、也能被改名 / 删除 / 复制。这正是本类要钉死的回归。</p>
 *
 * <p>用外部命令建链接是不得已：{@code Files.createSymbolicLink} 在本环境无权限（那两条符号链接用例
 * 因此按 {@code Assume} 跳过），而 junction 恰恰是无权限也能建的那一档，必须真跑。</p>
 */
public class BlueprintReparsePointTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void plainFilesAreNotRealGroups() throws Exception {
        Path root = root("plain-file-root");
        Path file = write(root.resolve("plain.txt"));

        // 只比真实路径的话，普通文件的真实路径同样等于「根的真实路径 + 名字」，会被当成合法分组父目录。
        assertFalse(BlueprintPaths.isRealGroup(root, file));
        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintPaths.requireAllowedParent(root, file.resolve("new.qzbp"), "target"));
    }

    @Test
    public void junctionIsNotARealGroupAndItsFilesAreRejected() throws Exception {
        Path root = root("guard-root");
        Path outside = temporaryFolder.newFolder("guard-outside").toPath().toAbsolutePath().normalize();
        Path victim = outside.resolve("victim.qzbp");
        Files.write(victim, new byte[] { 1 });
        Path junction = root.resolve("link");
        Assume.assumeTrue("本环境无法创建目录 junction", createJunction(junction, outside));
        try {
            // 判据本身：分组的**真实路径**必须正好是「根的真实路径 + 分组名」——junction 的真实路径
            // 指向目标，对不上；真实子目录对得上。
            assertFalse(BlueprintPaths.isRealGroup(root, junction));
            assertTrue(BlueprintPaths.isRealGroup(root, Files.createDirectory(root.resolve("real"))));

            // isInside 是纯词法判定（内部只做路径运算），junction 在它眼里「位置像一层分组」——
            // 所以真正的把关必须落在 isRealGroup 上，两者叠加才是最终结论。
            assertTrue(BlueprintPaths.isInside(root, junction.resolve("victim.qzbp")));
            // 位置判定必须拒绝：否则 delete / rename / duplicate 会作用到根目录之外。
            assertThrows(
                IllegalArgumentException.class,
                () -> BlueprintPaths.requireInside(root, junction.resolve("victim.qzbp"), "target"));
        } finally {
            Files.deleteIfExists(junction);
        }
    }

    @Test
    public void listingSkipsJunctionGroupsAndKeepsRealOnes() throws Exception {
        Path game = temporaryFolder.newFolder("list-reparse-game").toPath();
        Path root = game.resolve("qz_architect").resolve("blueprints");
        Path realGroup = Files.createDirectories(root.resolve("castle"));
        Files.write(realGroup.resolve("tower.qzbp"), new byte[] { 1 });
        Path outside = temporaryFolder.newFolder("list-reparse-outside").toPath().toAbsolutePath().normalize();
        Files.write(outside.resolve("outside.qzbp"), new byte[] { 1 });
        Path junction = root.resolve("link");
        Assume.assumeTrue("本环境无法创建目录 junction", createJunction(junction, outside));
        try {
            BlueprintFileLoader.Listing listing = new BlueprintFileLoader(game).list();
            List<BlueprintFileLoader.Entry> entries = listing.getEntries();

            // 根外目录里的文件一个都不许出现；junction 不算「读不出来」，而是「不是真实分组」，
            // 两类都要如实回报，玩家才不至于以为文件凭空消失。
            assertEquals(1, entries.size());
            assertEquals("tower.qzbp", entries.get(0).getFileName());
            assertEquals("castle", entries.get(0).getGroup());
            assertEquals(java.util.Arrays.asList("link"), listing.getSkippedGroups());
            assertTrue(listing.getUnreadableGroups().isEmpty());
            assertFalse(listing.isComplete());
            // 分组名清单与列举同源：junction 不是分组，真实分组照常在列。
            assertEquals(java.util.Arrays.asList("castle"), new BlueprintFileLoader(game).listGroupNames());
            for (BlueprintFileLoader.Entry entry : entries) {
                assertFalse(entry.getPath().startsWith(junction));
            }
        } finally {
            Files.deleteIfExists(junction);
        }
    }

    @Test
    public void danglingReparsePointGroupsAreReportedInsteadOfVanishing() throws Exception {
        Path game = temporaryFolder.newFolder("dangling-game").toPath();
        Path root = game.resolve("qz_architect").resolve("blueprints");
        Files.createDirectories(root);
        Path target = Files.createDirectory(root.resolve("backing"));
        Path junction = root.resolve("link");
        Assume.assumeTrue("本环境无法创建目录 junction", createJunction(junction, target));
        try {
            // 目标被删（等价于「盘没挂载」）：链接悬空，跟随判定看不到目录，但它正是最需要解释的
            // 一类——玩家的蓝图会直接从列表里消失。
            Files.delete(target);
            BlueprintFileLoader.Listing listing = new BlueprintFileLoader(game).list();

            assertTrue(listing.getEntries().isEmpty());
            assertEquals(java.util.Arrays.asList("link"), listing.getSkippedGroups());
            assertTrue(listing.getUnreadableGroups().isEmpty());
            assertFalse(listing.isComplete());
        } finally {
            Files.deleteIfExists(junction);
        }
    }

    /**
     * 列举侧与读写侧同源：<b>列出来的每一个条目都必须能被 requireInside 原样接受</b>。
     *
     * <p>这条不变量正是加分组时最容易破的缝——「读允许、写拒绝」会在界面上表现为「看得见、
     * 点一下就报错」，而不是任何单侧测试能发现的错误。</p>
     */
    @Test
    public void everyListedEntryIsAcceptedByTheReadWriteGuard() throws Exception {
        Path game = temporaryFolder.newFolder("symmetry-game").toPath();
        Path root = game.resolve("qz_architect").resolve("blueprints");
        Path realGroup = Files.createDirectories(root.resolve("castle"));
        Path direct = write(root.resolve("direct.qzbp"));
        Path grouped = write(realGroup.resolve("tower.qzbp"));
        Path outside = temporaryFolder.newFolder("symmetry-outside").toPath().toAbsolutePath().normalize();
        Files.write(outside.resolve("outside.qzbp"), new byte[] { 1 });
        Path junction = root.resolve("link");
        Assume.assumeTrue("本环境无法创建目录 junction", createJunction(junction, outside));
        try {
            BlueprintFileLoader.Listing listing = new BlueprintFileLoader(game).list();
            List<BlueprintFileLoader.Entry> entries = listing.getEntries();
            assertEquals(2, entries.size());
            for (BlueprintFileLoader.Entry entry : entries) {
                assertEquals(entry.getPath(),
                    BlueprintPaths.requireInside(root, entry.getPath(), "listed entry"));
            }
            assertEquals(direct, entries.get(0).getPath());
            assertEquals(grouped, entries.get(1).getPath());
        } finally {
            Files.deleteIfExists(junction);
        }
    }

    private Path root(String name) throws IOException {
        return temporaryFolder.newFolder(name).toPath().toAbsolutePath().normalize();
    }

    private static Path write(Path path) throws IOException {
        Files.write(path, new byte[] { 1 });
        return path;
    }

    /** @return 是否真的建出了 junction；非 Windows 或命令不可用时为 false（调用方按 Assume 跳过）。 */
    private static boolean createJunction(Path link, Path target) {
        try {
            Process process = new ProcessBuilder(
                "cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true)
                .start();
            byte[] buffer = new byte[256];
            try (InputStream output = process.getInputStream()) {
                while (output.read(buffer) >= 0) {
                    // 必须读完，否则子进程可能因输出缓冲填满而阻塞。
                }
            }
            return process.waitFor() == 0;
        } catch (IOException | InterruptedException unavailable) {
            return false;
        }
    }
}
