package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * 蓝图路径守卫（{@link BlueprintPaths}）的负例优先测试。
 *
 * <p>这套规则是「档案目录之外的文件一个字节都不许动」的边界，加分组（一层）时又是唯一被放宽过的
 * 地方，所以先证伪：越界、二级分组、非普通文件、符号链接逐一必须被拒，正向只留能区分「直属」与
 * 「一层分组」的用例。</p>
 *
 * <p>异常类型本身也是契约：{@code IllegalArgumentException} 表示<b>位置越界</b>（与文件是否存在
 * 无关），{@code NoSuchFileException} 表示<b>位置合法但目标不是存在的普通文件</b>。调用方按这两种
 * 语义分别处理，测试就不许只断言「抛了异常」。</p>
 */
public class BlueprintPathsTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void acceptsDirectChildAndOneGroupLevel() throws Exception {
        Path directory = root("accept-root");
        Path direct = write(directory.resolve("direct.qzbp"));
        Path grouped = write(Files.createDirectory(directory.resolve("castle")).resolve("tower.qzbp"));

        assertEquals(direct, BlueprintPaths.requireInside(directory, direct, "target"));
        assertEquals(grouped, BlueprintPaths.requireInside(directory, grouped, "target"));
        // `..` 先被 normalize 消解再判范围，所以「绕一圈仍落在组内」的写法等价、不需要字符串匹配。
        assertEquals(
            direct,
            BlueprintPaths.requireInside(
                directory, directory.resolve("castle").resolve("..").resolve("direct.qzbp"), "target"));
    }

    @Test
    public void rejectsSecondGroupLevelSiblingDirectoriesAndEscapes() throws Exception {
        Path directory = root("reject-root");
        Path secondLevel = write(
            Files.createDirectories(directory.resolve("a").resolve("b")).resolve("deep.qzbp"));
        Path sibling = write(root("reject-sibling").resolve("other.qzbp"));
        Path above = write(temporaryFolder.newFile("above.qzbp").toPath());
        Path escaped = directory.resolve("..").resolve("escaped.qzbp");

        // 二级分组：位置越界先于「文件存不存在」判定。
        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintPaths.requireInside(directory, secondLevel, "target"));
        // 同级的另一个档案根目录、临时目录根下的文件：都在根目录之外。
        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintPaths.requireInside(directory, sibling, "target"));
        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintPaths.requireInside(directory, above, "target"));
        // dir/../x 归一化后落到根目录之外；该文件不存在也必须按位置拒绝，而不是退化成 NoSuchFileException。
        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintPaths.requireInside(directory, escaped, "target"));
    }

    @Test
    public void rejectsMissingFilesAndDirectoriesAtLegalPositions() throws Exception {
        Path directory = root("missing-root");
        Path missing = directory.resolve("missing.qzbp");
        Path asDirectory = Files.createDirectory(directory.resolve("directory.qzbp"));
        Path missingInGroup = Files.createDirectory(directory.resolve("group")).resolve("missing.qzbp");

        assertThrows(
            NoSuchFileException.class,
            () -> BlueprintPaths.requireInside(directory, missing, "target"));
        assertThrows(
            NoSuchFileException.class,
            () -> BlueprintPaths.requireInside(directory, asDirectory, "target"));
        assertThrows(
            NoSuchFileException.class,
            () -> BlueprintPaths.requireInside(directory, missingInGroup, "target"));
    }

    @Test
    public void rejectsSymbolicLinkTargets() throws Exception {
        Path directory = root("symlink-file-root");
        Path real = write(directory.resolve("real.qzbp"));
        Path link = directory.resolve("link.qzbp");
        Assume.assumeTrue("本环境无法创建符号链接（Windows 需开发者模式或管理员权限）", symlink(link, real));

        // 指向普通文件的链接不是普通文件本身：跟随它去删/改名会作用到链接之外的目标上。
        assertThrows(
            NoSuchFileException.class,
            () -> BlueprintPaths.requireInside(directory, link, "target"));
    }

    @Test
    public void rejectsGroupParentsThatAreSymbolicLinks() throws Exception {
        Path directory = root("symlink-group-root");
        Path realGroup = Files.createDirectory(directory.resolve("real-group"));
        Path inside = write(realGroup.resolve("inside.qzbp"));
        Path linkGroup = directory.resolve("link-group");
        Assume.assumeTrue("本环境无法创建符号链接（Windows 需开发者模式或管理员权限）",
            symlink(linkGroup, realGroup));

        // 位置的祖先链上出现链接就拒绝：允许的话「一层分组」会被链接绕成任意深度。
        assertThrows(
            IllegalArgumentException.class,
            () -> BlueprintPaths.requireInside(directory, linkGroup.resolve("inside.qzbp"), "target"));
        assertTrue(Files.exists(inside));
    }

    @Test
    public void isInsideAndGroupOfAgreeOnTheOneLevelBoundary() throws Exception {
        Path directory = root("pure-root");
        Path direct = directory.resolve("a.qzbp");
        Path grouped = directory.resolve("g").resolve("a.qzbp");
        Path secondLevel = directory.resolve("g").resolve("h").resolve("a.qzbp");
        Path outside = temporaryFolder.getRoot().toPath().toAbsolutePath().normalize().resolve("a.qzbp");

        assertTrue(BlueprintPaths.isInside(directory, direct));
        assertTrue(BlueprintPaths.isInside(directory, grouped));
        assertFalse(BlueprintPaths.isInside(directory, secondLevel));
        assertFalse(BlueprintPaths.isInside(directory, outside));

        assertNull(BlueprintPaths.groupOf(directory, direct));
        assertEquals("g", BlueprintPaths.groupOf(directory, grouped));
    }

    /** 蓝图根目录；不建目录，位置判定本身不碰磁盘。 */
    private Path root(String name) throws IOException {
        return temporaryFolder.newFolder(name).toPath().toAbsolutePath().normalize();
    }

    private static Path write(Path path) throws IOException {
        Files.write(path, new byte[] { 1 });
        return path;
    }

    /** @return 是否真的建出了链接；Windows 上需要开发者模式或管理员权限。 */
    private static boolean symlink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException unsupported) {
            return false;
        }
    }
}
