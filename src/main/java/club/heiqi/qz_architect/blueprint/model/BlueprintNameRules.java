package club.heiqi.qz_architect.blueprint.model;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 蓝图显示名（{@code BlueprintHeader.name}）的默认名生成、规范化与校验规则。
 *
 * <p>显示名与文件 stem（{@code capture-<token>}，白名单 {@code [A-Za-z0-9_-]}）严格解耦：
 * 显示名允许中文等任意合法 Unicode，仅在 GUI 提交与重命名时按本类规则校验；
 * 旧文件/第三方文件的不规范 name 只展示不校验、不回写。</p>
 *
 * <h3>规则摘要（对应设计文档第六章）</h3>
 * <ul>
 *   <li>默认名保留现状：{@code "Capture " + displayTime}（displayTime 形如
 *       {@code yyyy-MM-dd HH:mm:ss UTC}），生成规则统一收口至 {@link #defaultName}。</li>
 *   <li>提交前 trim 首尾空白；trim 后为空视为校验失败。</li>
 *   <li>拒绝 ISO 控制字符（含换行、制表、{@code \u0000} 等），避免日志/UI 排版问题。</li>
 *   <li>必须为合法 UTF-8（复用 {@link StateValue#requireStrictUnicode} 的严格编码语义），
 *       UTF-8 编码字节数不得超过 {@link #MAX_UTF8_BYTES}（中文 3 字节/字）。</li>
 *   <li>允许重名：name 仅是显示名，唯一性由 ContentId 承担，本类不校验重名。</li>
 * </ul>
 */
public final class BlueprintNameRules {

    /** 显示名 UTF-8 编码字节数上限（单点定义，GUI 提示与校验统一引用此处）。 */
    public static final int MAX_UTF8_BYTES = 64;

    private BlueprintNameRules() {
    }

    /**
     * 生成现状默认显示名：{@code "Capture " + displayTime}。
     *
     * @param displayTime 捕获时刻的显示时间（形如 {@code yyyy-MM-dd HH:mm:ss UTC}）
     * @return 默认显示名
     */
    public static String defaultName(String displayTime) {
        Objects.requireNonNull(displayTime, "displayTime");
        return "Capture " + displayTime;
    }

    /**
     * 去除首尾空白，不改变中间内容；trim 后是否为空由 {@link #validate} 与 {@link #isValid} 判定。
     *
     * @param rawName 原始输入
     * @return trim 后的名字
     */
    public static String sanitize(String rawName) {
        Objects.requireNonNull(rawName, "rawName");
        return rawName.trim();
    }

    /**
     * 校验并规范化显示名：trim 首尾空白后按 {@link #isValid} 规则校验。
     *
     * @param rawName 原始输入（允许含首尾空白）
     * @return 规范化后的名字（首尾空白已去除）
     * @throws NullPointerException     rawName 为 null；与 {@link #sanitize}、{@link #defaultName} 的入参契约一致
     *                                  （纯判定入口 {@link #isValid} 对 null 返回 false，不参与“入参非空”契约）
     * @throws IllegalArgumentException 名字为空、纯空白、含控制字符、非合法 UTF-8 或超长
     */
    public static String validate(String rawName) {
        Objects.requireNonNull(rawName, "rawName");
        String normalized = rawName.trim();
        if (!isValid(normalized)) {
            throw new IllegalArgumentException(
                "Blueprint display name is invalid: empty, containing control characters, "
                    + "not well-formed Unicode, or longer than " + MAX_UTF8_BYTES + " UTF-8 bytes");
        }
        return normalized;
    }

    /**
     * 判定已规范化（或未含首尾空白）的名字是否合法。
     *
     * <p>校验项：trim 后非空、无 ISO 控制字符、合法 UTF-8（严格编码）、
     * UTF-8 字节数不超过 {@link #MAX_UTF8_BYTES}。本方法不做 trim，
     * 提交路径应优先使用 {@link #validate}。</p>
     *
     * @param name 待判定的名字
     * @return 合法返回 true；{@code null} 或非法返回 false
     */
    public static boolean isValid(String name) {
        if (name == null || name.trim().isEmpty()) {
            return false;
        }
        for (int index = 0; index < name.length(); index++) {
            if (Character.isISOControl(name.charAt(index))) {
                return false;
            }
        }
        try {
            StateValue.requireStrictUnicode(name, "name");
        } catch (IllegalArgumentException exception) {
            return false;
        }
        return utf8Bytes(name) <= MAX_UTF8_BYTES;
    }

    /**
     * 计算字符串的 UTF-8 编码字节数——长度口径的唯一真源。
     *
     * <p>公开给 UI 用：命名界面要实时显示「已用 N / 64 字节」，若界面自己另算一份
     * （例如按键位或按 {@code String.length()}），就会与 {@link #validate} 的拒绝口径错位，
     * 表现成「输入框允许但提交报错」。中文 3 字节/字，故 1 字符 ≥ 1 字节。</p>
     */
    public static int utf8Bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
