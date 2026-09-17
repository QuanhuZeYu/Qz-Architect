package club.heiqi.qz_architect.client.capture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/**
 * 蓝图目录内的路径守卫——保存 / 重命名 / 删除 / 复制 / 列举共用这一套规则。
 *
 * <p><b>允许范围</b>：蓝图根目录的直属文件，或<b>一层</b>分组子目录下的文件。分组刻意不做嵌套：
 * 更深的结构会让守卫要处理无界深度、列举要递归、界面要树形，收益却不匹配。</p>
 *
 * <p><b>分组必须是「真实的一层子目录」</b>（{@link #isRealGroup}）。这里最容易漏掉的是 Windows 的
 * <b>目录 junction</b>（{@code mklink /J}，<b>不需要</b>管理员或开发者模式）：Java 既不把它当符号
 * 链接（{@code Files.isSymbolicLink} 为 {@code false}），又把它当目录
 * （{@code isDirectory(NOFOLLOW_LINKS)} 为 {@code true}），只有
 * {@code BasicFileAttributes.isOther()}——重解析点标记——能把它与真实目录区分开。不查这一项，
 * 「一层分组」就能被重定向到根目录之外，本类承诺的「档案目录之外的文件一个字节都不许动」当场作废。</p>
 *
 * <p><b>一律拒绝</b>：根目录之外的路径、不是真实一层子目录的分组父目录、符号链接目标、非普通文件
 * 目标。{@code ..} 由 {@code normalize()} 先消解再判定，所以 {@code dir/group/../a.qzbp} 等价于
 * {@code dir/a.qzbp}、仍落在允许范围内，而 {@code dir/../a.qzbp} 会解析到根目录之外并被拒——
 * 不需要额外的字符串匹配。</p>
 *
 * <p>「位置是否允许」只在 {@link #isInside}（词法范围）与 {@link #isRealGroup}（分组真实身份）两处
 * 定义，读写两侧调用同一对判定：原来三处各写一遍规则，加分组时若不收敛就会出现「读允许、写不允许」
 * 这类不对称的缝。</p>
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
     * @throws IllegalArgumentException 落在允许范围之外，或分组父目录不是真实的一层子目录
     * @throws NoSuchFileException      目标不是存在的普通文件（含符号链接）
     */
    public static Path requireInside(Path directory, Path target, String what) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(target, "target");
        Path normalized = target.toAbsolutePath().normalize();
        if (!isInside(directory, normalized)) {
            throw new IllegalArgumentException(
                what + " must be inside the blueprint directory, directly or in one group: " + target);
        }
        Path parent = normalized.getParent();
        if (parent != null && !directory.equals(parent) && !isRealGroup(parent)) {
            throw new IllegalArgumentException(what + " group must be a real directory: " + parent);
        }
        if (Files.isSymbolicLink(normalized) || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new NoSuchFileException(normalized.toString());
        }
        return normalized;
    }

    /**
     * 只判定「在不在允许的词法范围内」——给已知父目录合法的列举路径做候选过滤用。
     *
     * <p>纯路径运算，不碰磁盘：调用方（{@code BlueprintFileLoader.collectInto}）的父目录已经过
     * {@link #isRealGroup} 校验，逐个候选再去 stat 一次父目录纯属浪费。</p>
     *
     * @param directory 蓝图根目录（绝对规范化）
     * @param candidate 候选路径
     * @return 是否落在根目录直属或一层子目录内
     */
    public static boolean isInside(Path directory, Path candidate) {
        Path parent = candidate.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            return false;
        }
        return directory.equals(parent) || directory.equals(parent.getParent());
    }

    /**
     * 分组目录是不是「真实的一层子目录」：不是符号链接、不是任何其它重解析点（Windows junction /
     * 卷挂载点）、并且确实是目录。
     *
     * <p>三者缺一，一层分组就能被重定向到根目录之外；读取侧用它决定下探哪些目录，写入侧用它决定
     * 放行哪些路径，两侧同源才不会出现「列得出来却删不掉」或反过来的缝。</p>
     *
     * @param group 候选分组目录
     * @return 是否可以作为一个分组使用；读不到属性（不存在、权限不足）一律为 {@code false}
     */
    public static boolean isRealGroup(Path group) {
        if (Files.isSymbolicLink(group)) {
            return false;
        }
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(group, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException notReadable) {
            return false;
        }
        return attributes.isDirectory() && !attributes.isOther();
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
