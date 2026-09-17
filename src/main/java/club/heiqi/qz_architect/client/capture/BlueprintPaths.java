package club.heiqi.qz_architect.client.capture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 蓝图目录内的路径守卫——保存 / 重命名 / 删除 / 复制 / 列举共用这一套规则。
 *
 * <p><b>允许范围</b>：蓝图根目录的直属文件，或<b>一层</b>分组子目录下的文件。分组刻意不做嵌套：
 * 更深的结构会让守卫要处理无界深度、列举要递归、界面要树形，收益却不匹配。</p>
 *
 * <p><b>一律拒绝</b>：根目录之外的路径、作为分组的父目录是符号链接（或不是真实目录）、目标本身是符号
 * 链接、目标不是普通文件。{@code ..} 由 {@code normalize()} 先消解再判定，所以
 * {@code dir/group/../a.qzbp} 等价于 {@code dir/a.qzbp}、仍落在允许范围内，而
 * {@code dir/../a.qzbp} 会解析到根目录之外并被拒——不需要额外的字符串匹配。</p>
 *
 * <p>这套规则原本在三处实现里各写一遍（且都只在「直属」这一档），加分组时若不收敛成一处，
 * 就会出现「读允许、写不允许」这类不对称的缝。</p>
 */
public final class BlueprintPaths {

    private BlueprintPaths() {}

    /**
     * 校验并规范化一个蓝图文件路径。
     *
     * @param directory 蓝图根目录（绝对规范化）
     * @param target    待校验路径
     * @param what      出现在异常消息里的角色名（如 {@code "Blueprint delete target"}）
     * @return 规范化后的绝对路径
     * @throws IllegalArgumentException 落在允许范围之外，或分组父目录不是真实目录
     * @throws NoSuchFileException      目标不是存在的普通文件（含符号链接）
     */
    public static Path requireInside(Path directory, Path target, String what) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(target, "target");
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null) {
            throw new IllegalArgumentException(what + " has no parent directory: " + target);
        }
        if (!directory.equals(parent)) {
            Path grandParent = parent.getParent();
            if (grandParent == null || !directory.equals(grandParent)) {
                throw new IllegalArgumentException(
                    what + " must be inside the blueprint directory, directly or in one group: " + target);
            }
            if (Files.isSymbolicLink(parent) || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException(what + " group must be a real directory: " + parent);
            }
        }
        if (Files.isSymbolicLink(normalized) || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new NoSuchFileException(normalized.toString());
        }
        return normalized;
    }

    /**
     * 只判定「在不在允许范围内」，不抛异常、不要求存在——给列举路径做候选过滤用。
     *
     * @param directory 蓝图根目录（绝对规范化）
     * @param candidate 候选路径
     * @return 是否落在根目录直属或一层分组内
     */
    public static boolean isInside(Path directory, Path candidate) {
        Path parent = candidate.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            return false;
        }
        return directory.equals(parent) || directory.equals(parent.getParent());
    }

    /**
     * @param directory 蓝图根目录（绝对规范化）
     * @param file      已确认在允许范围内的文件
     * @return 分组名；直属文件返回 {@code null}
     */
    public static String groupOf(Path directory, Path file) {
        Path parent = file.toAbsolutePath().normalize().getParent();
        if (parent == null || directory.equals(parent)) {
            return null;
        }
        Path name = parent.getFileName();
        return name == null ? null : name.toString();
    }
}
