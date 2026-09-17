package club.heiqi.qz_architect.blueprint.model;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 分组目录名的规范化与校验。
 *
 * <p><b>为什么不复用既有那两套口径</b>：文件 stem 白名单（{@code [A-Za-z0-9_-]}）是给本仓自己
 * <b>生成</b>的文件名用的，套到分组名上，「城堡」这类中文分组名根本建不出来；显示名规则只管内容、
 * 不管文件名语义。分组名是<b>用户输入的目录名</b>，所以按目录名的真实约束来：内容与显示名同口径
 * （非空、无控制字符、合法 UTF-8、字节数有界），再叠上文件系统安全的一半（无路径分隔符与 Windows
 * 非法字符、不是 {@code .} / {@code ..}、不以点结尾、不是保留设备名）。</p>
 *
 * <p>只管「能不能作为目录名」，不管重名：同名分组就是同一个目录，归一交给文件系统。</p>
 */
public final class BlueprintGroupNames {

    /** 分组名 UTF-8 字节数上限：与显示名同口径（中文 3 字节/字），足够长又不会撞文件系统上限。 */
    public static final int MAX_UTF8_BYTES = BlueprintNameRules.MAX_UTF8_BYTES;

    /** 路径分隔符与 Windows 文件名非法字符。 */
    private static final String ILLEGAL_CHARACTERS = "/\\:*?\"<>|";

    /**
     * Windows 保留设备名：这些名字（取到第一个点为止的部分）不能作为目录名，写成
     * {@code CON.txt} 也一样不行。
     */
    private static final Set<String> RESERVED_DEVICE_NAMES = Collections.unmodifiableSet(
        new HashSet<String>(Arrays.asList(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9")));

    private BlueprintGroupNames() {}

    /**
     * 去除首尾空白，不改动中间内容；{@code null} 归一为空串（调用方随后必定校验失败）。
     *
     * @param rawName 原始输入
     * @return trim 后的名字
     */
    public static String sanitize(String rawName) {
        return rawName == null ? "" : rawName.trim();
    }

    /**
     * 校验并规范化分组名。
     *
     * @param rawName 原始输入（允许含首尾空白）
     * @return 规范化后的名字（首尾空白已去除）
     * @throws NullPointerException     rawName 为 null（与 {@link BlueprintNameRules#validate} 的入参契约一致）
     * @throws IllegalArgumentException 空、纯空白、含控制字符或非法字符、保留设备名、以点结尾、超长
     */
    public static String validate(String rawName) {
        Objects.requireNonNull(rawName, "rawName");
        String normalized = sanitize(rawName);
        if (!isValid(normalized)) {
            throw new IllegalArgumentException(
                "Blueprint group name is invalid: empty, containing control or illegal characters, "
                    + "a reserved device name, or longer than " + MAX_UTF8_BYTES + " UTF-8 bytes");
        }
        return normalized;
    }

    /**
     * 判定已规范化的名字是否可作为分组目录名。
     *
     * <p>本方法不做 trim：带首尾空白的输入一律非法（{@code " 城堡"} 与 {@code "城堡 "} 在文件系统里是
     * 两种名字）。因此它与 {@link #validate} 对同一输入可能给出不同结论——{@code validate(" 城堡 ")}
     * 会先 trim 再判，返回 {@code "城堡"}。这是刻意的分工，不是矛盾：</p>
     * <ul>
     *   <li>面向用户的入口（如「移到分组」界面、落盘前的 {@code store.move}）用 {@link #validate}：
     *       用户手输的首尾空白几乎总是误敲，静默去掉比报错友好，且两者指向同一个分组。</li>
     *   <li>需要「这个词素本身能不能当目录名」的判定用 {@link #isValid}：传进来的必须已经是最终名字。</li>
     * </ul>
     * <p>混用两者要小心：拿 {@link #isValid} 做门禁、却把未 trim 的原串交给落盘侧，就会出现
     * 「界面拒绝、落盘接受」的错位。</p>
     *
     * @param name 待判定的名字
     * @return 合法返回 true；{@code null} 或非法返回 false
     */
    public static boolean isValid(String name) {
        if (name == null || name.isEmpty() || !name.equals(name.trim())) {
            return false;
        }
        // "." / ".." 是路径语义，尾随点在 Windows 上会被静默去掉——两者都会让「名字 → 目录」不再一一对应。
        if (name.equals(".") || name.equals("..") || name.endsWith(".")) {
            return false;
        }
        for (int index = 0; index < name.length(); index++) {
            if (ILLEGAL_CHARACTERS.indexOf(name.charAt(index)) >= 0) {
                return false;
            }
        }
        // 内容口径与显示名同源：控制字符、严格 Unicode、UTF-8 字节上界都在这里判掉。
        if (!BlueprintNameRules.isValid(name)) {
            return false;
        }
        return !RESERVED_DEVICE_NAMES.contains(deviceStem(name));
    }

    /** @return 名字里第一个点之前的部分（大写）；没有点则整名 */
    private static String deviceStem(String name) {
        int dot = name.indexOf('.');
        return (dot < 0 ? name : name.substring(0, dot)).toUpperCase(Locale.ROOT);
    }
}
