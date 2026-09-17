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
 * <p><b>分组必须是「真实的一层子目录」</b>（{@link #isRealGroup}）。这里最容易漏掉的是 Windows 的
 * <b>目录 junction</b>（{@code mklink /J}，<b>不需要</b>管理员或开发者模式）：Java 既不把它当符号
 * 链接（{@code Files.isSymbolicLink} 为 {@code false}），又把它当目录
 * （{@code isDirectory(NOFOLLOW_LINKS)} 为 {@code true}）。判定刻意用<b>正向</b>比对而不是属性否定：
 * 分组的真实路径必须正好等于「根的真实路径 + 分组名」。{@code BasicFileAttributes.isOther()} 在
 * Windows 上确实对 junction 为真，但那是「目录同时算 other」的非契约行为（OpenJDK 已按缺陷跟踪
 * JDK-8364277 并在新版本改动），一旦它的取值变化，靠属性否定写成的守卫会静默失效。真实路径比对不
 * 依赖任何实现细节：junction 的 {@code toRealPath()} 指向目标、真实目录指向自己，两者一比即分。</p>
 *
 * <p><b>根目录自身不做重解析点判定</b>：根就是「档案在哪」的定义，它指向哪里，档案就在哪里
 * （把档案搬去另一块盘正是不需要权限的 junction 的常规用法）。受管的是根<b>之下</b>的一层分组：
 * 那里出现重解析点才会把一次操作悄悄重定向到根之外。</p>
 *
 * <p><b>已知边界</b>：本类做的是检查—使用式守卫（Windows 无 {@code SecureDirectoryStream}），无法
 * 防御「校验通过之后、写落地之前」由<b>并发</b>动作把分组换成 junction 的竞态；写路径在建立临时文件/
 * 占位文件之前与<b>紧贴原子替换之前</b>各复核一次父目录，把窗口压到「最后一次复核到 replace 之间」，
 * 但残余窗口不为零，理由见 {@code AtomicBlueprintStore#revalidateParent}。</p>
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
        Path normalized = requireAllowedParent(directory, target, what);
        if (Files.isSymbolicLink(normalized) || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new NoSuchFileException(normalized.toString());
        }
        return normalized;
    }

    /**
     * 只校验「位置允许」这一半（词法范围 + 分组必须是真实一层子目录），不要求目标已存在。
     *
     * <p>给两类调用方用：一是 {@link #requireInside} 自身，二是<b>写落地前的复核</b>——写入目标此刻
     * 还不存在（复制品/新文件），只有父目录可查。写路径在守卫通过之后还要读全量字节、解码，窗口内
     * 分组若被并发换成指向根外的 junction，写入就会落到根外；复核在同一条规则上再查一次，把窗口压到
     * 一次系统调用级（Windows 无 {@code SecureDirectoryStream}，竞态无法真正消除，残余风险见
     * {@code AtomicBlueprintStore#revalidateParent}）。</p>
     *
     * @param directory 蓝图根目录（绝对规范化）
     * @param target    待校验路径（可以尚不存在）
     * @param what      出现在异常消息里的角色名
     * @return 规范化后的绝对路径
     * @throws IllegalArgumentException 落在允许范围之外，或分组父目录不是真实的一层子目录
     */
    public static Path requireAllowedParent(Path directory, Path target, String what) {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(target, "target");
        Path normalized = target.toAbsolutePath().normalize();
        if (!isInside(directory, normalized)) {
            throw new IllegalArgumentException(
                what + " must be inside the blueprint directory, directly or in one group: " + target);
        }
        Path parent = normalized.getParent();
        if (parent != null && !directory.equals(parent) && !isRealGroup(directory, parent)) {
            throw new IllegalArgumentException(what + " group must be a real directory: " + parent);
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
     * 分组目录是不是「真实的一层子目录」——它的真实路径必须正好是「根的真实路径 + 分组名」。
     *
     * <p>这一条同时挡掉符号链接、Windows junction、卷挂载点与任何其它重解析点：它们的真实路径指向
     * 别处，与「根下的同名子目录」对不上。反过来，根路径里含链接（例如整个 {@code .minecraft}
     * 是个 junction）不影响判定——两侧都用真实路径比。</p>
     *
     * <p>读取侧用它决定下探哪些目录，写入侧用它决定放行哪些路径：两侧同源，才不会出现「列得出来却
     * 操作不了」或反过来的缝。</p>
     *
     * <p>判定只认<b>规范拼法</b>：8.3 短名（{@code VERYLO~1}）与尾随点（{@code castle.}）这类 OS 层
     * 别名会被拒（fail-closed，偏严不偏松）。列举给出的分组名天然是规范拼法，所以正常路径不受影响；
     * 「移到分组」界面允许用户手输名字，只有用户真的照着资源管理器的短名去敲（罕见）才会撞上这条，
     * 表现为该份移动失败、原因写日志。要支持这种拼法得把判据换成真实路径比对，那会同时改到读侧共用
     * 守卫，收益不抵风险，故留作已知边界。</p>
     *
     * @param directory 蓝图根目录
     * @param group     候选分组目录
     * @return 是否可以作为一个分组使用；根不可达、分组不存在或指向别处一律为 {@code false}
     */
    public static boolean isRealGroup(Path directory, Path group) {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(group, "group");
        // 先要「确实是目录」：只比真实路径的话，根目录下一个普通文件
        // （{@code root/plain.txt}）的真实路径同样等于「根的真实路径 + 名字」，会被当成合法分组父目录。
        if (Files.isSymbolicLink(group) || !Files.isDirectory(group, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        Path name = group.getFileName();
        if (name == null) {
            return false;
        }
        try {
            return group.toRealPath().equals(directory.toRealPath().resolve(name));
        } catch (IOException notReadable) {
            return false;
        }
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
