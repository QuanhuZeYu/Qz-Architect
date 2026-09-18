package club.heiqi.qz_architect.blueprint;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * <b>核心零平台依赖守卫</b>——用户 2026-09-17 裁定「确保核心可以与 MC 无关，与 MC 无关是非常重要的事项」，
 * 落在本仓 {@code AGENTS.md} §设计取向的第一条；本测试就是那条里的守卫（S10 的守卫项已落地）。
 *
 * <p><b>它判什么</b>：{@code blueprint/**} 下每个 {@code .java} 文件的<b>代码位置</b>不得出现
 * {@code net.minecraft} / {@code net.minecraftforge} 标识符——覆盖 import 行、全限定名（含点号两侧带空格、
 * 跨行书写、以及用反斜杠 u 形式的 Unicode 转义拼出的写法）、以及字符串里的反射目标名。
 * <b>注释与 javadoc 里的提及不算</b>：本包多处 javadoc 用「不得出现 net.minecraft 类型」这类表述说明口径，
 * 把它们算违规会让守卫变成噪声。</p>
 *
 * <p><b>判据是「依赖方向」，不是某段实现文本</b>：本仓此前删除过「读源码文本」的假防线（见 {@code AGENTS.md}
 * 测试从简口径），所以这里只判标识符是否出现在代码位置，不判任何实现细节。处理链是：
 * <b>先解码反斜杠 u 形式的 Unicode 转义</b>（{@link #decodeUnicodeEscapes(String)}）→ 逐行剥离注释
 * （{@link #codePartOf(String, boolean[], boolean[])}，跟踪块注释、字符串 / 字符字面量与文本块）→
 * 拼接成全文件代码文本（跨行写法因此可见）→ 正则匹配（{@link #PLATFORM_REFERENCE}）→ 用匹配偏移换回行号。
 * <b>顺序与 javac 一致</b>：javac 的预处理器也在词法之前解码；反过来的话，用转义拼出的文本块分隔符与
 * 注释标记会骗过剥离器（独立审查实测过两条漏报与一条误报）。</p>
 *
 * <p><b>已知不覆盖（如实登记，独立审查逐条实测过）</b>：① <b>跨字面量拼接</b>——
 * {@code "net." + "minecraft.X"} 这类把包名拆到多个字面量的写法不报（要抓它需要跨 token 语义分析，
 * 真实代码里极罕见，收益不抵复杂度）；② <b>只认 {@code net.minecraft} / {@code net.minecraftforge} 前缀</b>
 * ——其它平台入口（例如 {@code cpw.mods.fml}）不在判据内，核心若将来依赖它们需要显式扩前缀表
 * （此处不写"共几处"这类会随代码变化的数字：写死过一次 61，实测全仓已是 63、口径也不同）；
 * ③ <b>只扫 {@code .java}</b>——非 Java 文件（说明、配置）里的平台名不属依赖方向问题。</p>
 *
 * <p><b>仍然存在的两类偏差（审查实测，登记不修）</b>：① 行号按<b>解码后</b>的文本计算，源码里的换行类
 * 转义会让行号与物理行不一致（偏差幅度 ＝ 该文件里解码出的换行转义个数，可任意放大：独立审查实测
 * 1 / 5 / 6 个转义分别偏 1 / 5 / 6 行——我曾写成「1–5 行」，那只是观察样例、不是上界）。<b>连带的可诊断性问题</b>：若打印源改用物理行，含换行
 * 转义的树会越界、把测试打成 error 并把违规清单吞掉——所以打印源必须是解码后文本。这是<b>可诊断性</b>
 * 修复，不是正确性修复：越界只发生在"已经命中违规"之后，永远不会造成假通过。行号与打印源同源，
 * 因此<b>不需要</b>上限保护（早先那句"已加上限保护"是错的，代码里已删）。
 * ② 表示「一个字面反斜杠」的转义后面的 u 序列会被误解码成字符——本类未实现 javac 的「连续反斜杠奇偶」
 * 规则；<b>后果比"多出一个字符"更重</b>：误解码出的 CR 会切行，若切出的新行以块注释起始符开头，
 * 就会打开块注释、<b>吞掉该文件余下的全部内容</b>（审查给出 javac 可编译的探针）。
 * 两条都只在极端写法下出现，真实代码不受影响。</p>
 *
 * <p>另：字符串字面量与<b>文本块</b>里的平台名<b>会</b>被报（反射目标名就是依赖），这是有意为之；
 * {@code net.minecraft$Helper} 这种用 {@code $} 接在后面、实际不属于平台包的写法会被误报
 * （{@code $} 是非单词字符，边界断言成立）——同属极端构造，登记不修。</p>
 *
 * <p><b>三条防恒真的门</b>：① 源根必须存在，否则直接失败（本测试依赖测试工作目录 ＝ 仓库根，Gradle 的
 * {@code Test} 任务实测 {@code workingDir} 即项目根）；② 扫描到的文件数不得少于 {@link #MIN_EXPECTED_FILES}
 * ——否则「扫到空目录」会静默变成「零命中 ＝ 通过」，独立审查实测把该下界改成 0 后空目录确实 PASS，
 * 证明它是这条退化路径的<b>唯一</b>防线；③ 每个文件都必须真的读到内容（读失败即测试失败，不是跳过）。</p>
 *
 * <p><b>其余已知边界</b>：① 逃逸阀 {@code -Dqz.architect.core.source.root} 指向任何干净目录即可让守卫
 * <b>完全不检查真实源根</b>——它只给变异实验用，<b>CI 与常规测试都不得设置</b>；② 下界 25 是「防扫错目录」
 * 用的（<b>此处不写具体数字</b>——写死过一次「现状 43」，两个提交之后核心就变成 45，同段自相矛盾）；
 * 若核心将来合法缩到该下界以下，要同时改这个常量并把新值写进提交信息；
 * ③ 被测文件若不是 UTF-8，会以编码异常失败（那是编码问题、不是依赖违规）；④ 工作目录不是仓库根、
 * 又恰好存在同名干净树时会静默通过（工作目录假设的边界，已被构造复现）。</p>
 */
public class BlueprintPlatformIndependenceTest {

    /** 指向核心源根的覆盖开关（仅用于变异实验；CI 与常规测试都不得设置）。 */
    private static final String ROOT_PROPERTY = "qz.architect.core.source.root";

    /** 仓库默认的核心源根，相对测试工作目录（Gradle 默认＝仓库根）。 */
    private static final String DEFAULT_ROOT = "src/main/java/club/heiqi/qz_architect/blueprint";

    /**
     * 文件数下界：只用来识别「扫错目录 / 目录为空」，取一个明显低于核心文件数、又不至于随正常重构失效的值
     * （刻意不写死具体数字：写死过一次，两个提交后就失真了）。
     * 调低它等于关掉第 ② 道门（审查实测：改成 0 后空目录 PASS）；核心合法缩到 25 以下时<b>改它并写明新值</b>。
     */
    private static final int MIN_EXPECTED_FILES = 25;

    /**
     * 平台标识符：{@code net} ＋ 点号（两侧允许空白，因此跨行写法也命中）＋ {@code minecraft[MODFORGE]}。
     * 前导负向断言排除 {@code subnet.minecraft} / {@code a.net.minecraft} 这类同形子串。
     */
    private static final Pattern PLATFORM_REFERENCE = Pattern.compile(
        "(?<![\\w$.])net\\s*\\.\\s*minecraft(?:forge)?(?:\\s*\\.|\\b)");

    /**
     * 平台<b>包</b>的引用：{@code club.heiqi.qz_architect.integration}（依赖方向判据，不是 MC 标识符）。
     *
     * <p>为什么单列：本守卫此前只扫 {@code net.minecraft} 标识符，查不到「核心 import 平台包」这条
     * ——而 {@code ScopedPlacementCursor} 曾直接依赖 {@code integration.minecraft.TransformedPlacementCursor}，
     * 那是核心目录里唯一一条反向依赖；它同时让放置流水线在纯 JVM 里注入不了替身（独立审查实测十余条
     * 真实回归因此在仓内无防线）。依赖方向归位后，把「核心只依赖核心契约，实现留在平台侧」补进守卫。</p>
     */
    private static final Pattern PLATFORM_PACKAGE_REFERENCE = Pattern.compile(
        "(?<![\\w$.])club\\s*\\.\\s*heiqi\\s*\\.\\s*qz_architect\\s*\\.\\s*integration(?:\\s*\\.|\\b)");

    /**
     * Java 源码里的 Unicode 转义（反斜杠 ＋ 一个或多个 u ＋ 四位十六进制），词法阶段就等价于对应字符。
     *
     * <p><b>写法说明（含一次事实订正）</b>：Java 的 Unicode 转义预处理器对<b>注释与字符串一律生效</b>
     * ——本类首版 javadoc 里写了占位符形式的转义，编译直接失败（首跑 8 个错误即此）。但首版接着写的
     * 「字面反斜杠必须与 {@code u} 拆开」是<b>错的</b>：独立审查用 {@code javac} 对单字面量写法与拆开写法
     * 各编译一次，<b>两种都通过</b>；真正会失败的是「转义后不是四位十六进制」或「解码结果改变了词法结构」
     * （例如解出注释结束标记，把注释提前闭合）。本处拆开写只是为了可读。</p>
     */
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\" + "u+([0-9a-fA-F]{4})");

    @Test
    public void blueprintDoesNotDependOnThePlatform() throws IOException {
        assertNoViolations(PLATFORM_REFERENCE,
            "核心包的代码位置不得出现平台标识符（用户口径：与 MC 无关非常重要）——"
                + "注释里的提及不算；若这里是一条新端口，请把实现放到 integration/minecraft 侧、契约留在核心：");
    }

    /**
     * <b>核心不得依赖平台包</b>：平台实现核心契约，方向不能反过来。
     *
     * <p>这条判据是「可注入才可测」的前提——核心一旦 import 平台具体类，放置流水线就只能在实机里驱动，
     * 写入/校验/回滚这些最危险的路径永远拿不到仓内防线。</p>
     */
    @Test
    public void blueprintDoesNotDependOnThePlatformPackage() throws IOException {
        assertNoViolations(PLATFORM_PACKAGE_REFERENCE,
            "核心不得 import 平台包（依赖方向：平台实现核心契约，不是反过来）——"
                + "若这里真的需要平台能力，请把契约上提到核心、实现留在 integration：");
    }

    private void assertNoViolations(Pattern pattern, String message) throws IOException {
        Path root = Paths.get(System.getProperty(ROOT_PROPERTY, DEFAULT_ROOT)).toAbsolutePath();
        assertTrue("核心源根必须存在（本测试依赖测试工作目录 ＝ 仓库根，可用 -D" + ROOT_PROPERTY
            + " 指向副本）：" + root, Files.isDirectory(root));

        List<Path> sources = new ArrayList<Path>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(path -> path.toString().endsWith(".java")).forEach(sources::add);
        }
        assertTrue("扫描到的核心源文件太少（" + sources.size() + " < " + MIN_EXPECTED_FILES
            + "），守卫可能扫错了目录：" + root, sources.size() >= MIN_EXPECTED_FILES);

        List<String> violations = new ArrayList<String>();
        for (Path source : sources) {
            List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);   // 读失败即失败，不跳过
            String code = codeOf(lines);
            List<String> codeLines = Arrays.asList(code.split("\n", -1));
            Matcher matcher = pattern.matcher(code);
            while (matcher.find()) {
                int line = lineOf(code, matcher.start());
                // 打印**解码后**文本的对应行：不能用物理行 lines（行号来自解码后文本，两者行数可能不同；
                // 独立审查实测：改回物理行会 IndexOutOfBounds，测试直接 error 并把违规清单吞掉）。
                // 这里不需要"上限保护"——line 与 codeLines 同源，该条件恒真（审查指出后已删）
                String shown = codeLines.get(line - 1).trim();
                violations.add(root.relativize(source) + ":" + line + ": " + shown);
            }
        }
        assertEquals(message + violations, new ArrayList<String>(), violations);
    }

    /**
     * 把整份源码规范成「代码文本」：<b>先解码 Unicode 转义</b>，再逐行剥离注释，最后拼接（跨行写法因此可见）。
     *
     * <p><b>顺序很要紧</b>：javac 的预处理器在词法之前就把转义换成字符，所以「先剥注释、后解码」会让
     * 转义拼出的文本块分隔符与注释标记骗过剥离器（独立审查实测过两条漏报与一条误报）。改成先解码后，
     * 这两类形态与 javac 的判断一致。代价是行号按<b>解码后</b>的文本计算——源码里的换行类转义会让行号
     * 与物理行不一致（见类 javadoc 的偏差登记）。</p>
     */
    private static String codeOf(List<String> lines) {
        // javac 的行终止符是 LF / CR / CRLF：解码出的孤立 CR 也要切行，否则「行注释 + 反斜杠 u 形式的
        // CR 转义 + 真实依赖」会被整段当注释丢掉（独立审查给出的 javac 合法漏报路径）。
        // 注意：本注释里不能写出那个转义的字面形式——Java 的 Unicode 预处理对注释同样生效，
        // 写了会把注释就地截断、编译报非法字符（本批首跑 2 个错误即此）
        String decoded = decodeUnicodeEscapes(String.join("\n", lines))
            .replace("\r\n", "\n")
            .replace('\r', '\n');
        StringBuilder code = new StringBuilder();
        boolean[] inBlockComment = new boolean[1];
        boolean[] inTextBlock = new boolean[1];
        for (String line : decoded.split("\n", -1)) {
            code.append(codePartOf(line, inBlockComment, inTextBlock)).append('\n');
        }
        return code.toString();
    }

    /**
     * 取出一行里属于<b>代码</b>的部分：丢掉 {@code //} 之后的内容与整段块注释，并跨行跟踪块注释状态。
     *
     * <p><b>字符串、字符字面量与文本块都必须被识别</b>：否则其中的 {@code /*} 会打开块注释状态、
     * <b>吞掉该文件后续所有行</b>——独立审查实测过两条：先是普通字符串常量让余下真实依赖免疫，
     * 修好后又发现<b>文本块</b>（{@code """}）第二行起按普通代码扫描、同样的 {@code /*} 仍能劫持整个文件
     * （项目工具链接受文本块，故不是纯理论面）。字面量内容<b>保留</b>在返回值里（反射目标名要判），
     * 只是不在其中识别注释标记。</p>
     *
     * <p>文本块的处理与简化：<b>块内要处理反斜杠转义</b>——否则 {@code \} 加三个引号会被误判成结束、
     * 后续内容按代码扫描，其中的 {@code /*} 就能打开块注释吞掉整个文件（独立审查实测的漏报路径）；
     * 不处理 {@code ""} 连续引号，遇到下一组三引号即认为结束。</p>
     *
     * @param line           待处理的行
     * @param inBlockComment 长度为 1 的状态位：进入块注释置 true，遇到结束标记置回 false（跨行）
     * @param inTextBlock    长度为 1 的状态位：进入文本块置 true，遇到下一组三引号置回 false（跨行）
     * @return 该行的代码部分
     */
    private static String codePartOf(String line, boolean[] inBlockComment, boolean[] inTextBlock) {
        StringBuilder code = new StringBuilder();
        boolean inString = false;
        boolean inChar = false;
        int index = 0;
        while (index < line.length()) {
            char current = line.charAt(index);
            if (inBlockComment[0]) {
                int end = line.indexOf("*/", index);
                if (end < 0) {
                    return code.toString();
                }
                inBlockComment[0] = false;
                index = end + 2;
                continue;
            }
            if (inTextBlock[0]) {
                code.append(current);
                // 文本块内的反斜杠转义：不处理它，块内的 \""" 会被误判成结束、后续内容按代码扫描，
                // 其中的 /* 就能打开块注释吞掉整个文件（独立审查实测的漏报路径）
                if (current == '\\' && index + 1 < line.length()) {
                    code.append(line.charAt(index + 1));
                    index += 2;
                    continue;
                }
                if (line.startsWith("\"\"\"", index)) {
                    code.append("\"\"");
                    inTextBlock[0] = false;
                    index += 3;
                    continue;
                }
                index++;
                continue;
            }
            if (inString || inChar) {
                code.append(current);
                if (current == '\\' && index + 1 < line.length()) {
                    code.append(line.charAt(index + 1));
                    index += 2;
                    continue;
                }
                if (current == (inString ? '"' : '\'')) {
                    inString = false;
                    inChar = false;
                }
                index++;
                continue;
            }
            if (line.startsWith("\"\"\"", index)) {
                inTextBlock[0] = true;
                code.append("\"\"\"");
                index += 3;
                continue;
            }
            if (current == '"') {
                inString = true;
                code.append(current);
                index++;
                continue;
            }
            if (current == '\'') {
                inChar = true;
                code.append(current);
                index++;
                continue;
            }
            if (line.startsWith("//", index)) {
                break;
            }
            if (line.startsWith("/*", index)) {
                inBlockComment[0] = true;
                index += 2;
                continue;
            }
            code.append(current);
            index++;
        }
        return code.toString();
    }

    /**
     * 解码反斜杠 u 形式的 Unicode 转义：Java 在词法阶段就把它们换成字符，因此用转义拼出的包名
     * 与直写完全等价（独立审查用 {@code javac} 证明过）——不解码就会漏报。
     */
    private static String decodeUnicodeEscapes(String code) {
        Matcher matcher = UNICODE_ESCAPE.matcher(code);
        StringBuffer decoded = new StringBuffer();
        while (matcher.find()) {
            String replacement = String.valueOf((char) Integer.parseInt(matcher.group(1), 16));
            matcher.appendReplacement(decoded, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(decoded);
        return decoded.toString();
    }

    /** 把「整文件代码文本」里的字符偏移换回 1 起的行号。 */
    private static int lineOf(String code, int offset) {
        int line = 1;
        for (int index = 0; index < offset; index++) {
            if (code.charAt(index) == '\n') {
                line++;
            }
        }
        return line;
    }
}
