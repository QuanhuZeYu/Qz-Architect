package club.heiqi.qz_architect.blueprint;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * <b>核心零平台依赖守卫</b>——用户 2026-09-17 裁定「确保核心可以与 MC 无关，与 MC 无关是非常重要的事项」，
 * 落在本仓 {@code AGENTS.md} §设计取向的第一条（那条同时写明：本测试属 S10 批次，在它存在之前不要把它读成
 * 已具备的能力）。
 *
 * <p><b>它断言的是「依赖方向」，不是某段实现文本</b>：{@code blueprint/**}（模型 / IO / 变换 / 游标 /
 * 扩展点契约）不得出现 {@code net.minecraft} 或 {@code net.minecraftforge} 依赖；平台差异一律经端口契约
 * 下沉到 {@code integration/minecraft/**}。本仓此前删除过「读源码文本」的假防线（见 {@code AGENTS.md}
 * 测试从简口径），所以这里刻意只判 import 行，不判任何实现细节。</p>
 *
 * <p><b>两条防恒真的门</b>：① 源根必须存在，否则直接失败（本测试依赖测试工作目录 ＝ 仓库根，
 * Gradle 的 {@code Test} 任务默认如此）；② 扫描到的文件数不得少于 {@link #MIN_EXPECTED_FILES}
 * ——否则「扫到空目录」会静默变成「零命中 ＝ 通过」，这正是依赖方向守卫最容易退化的方式。
 * 违规时打印「相对路径:行号: 原文」，便于直接定位。</p>
 *
 * <p><b>可用系统属性指向临时副本</b>（{@code -Dqz.architect.core.source.root=<dir>}）：这是给独立审查的
 * 变异实验用的——往副本里注入一条平台 import 后，本测试必须失败；不设该属性时走仓库默认路径。</p>
 */
public class BlueprintPlatformIndependenceTest {

    /** 指向核心源根的覆盖开关（仅用于变异实验；生产与常规测试都不设它）。 */
    private static final String ROOT_PROPERTY = "qz.architect.core.source.root";

    /** 仓库默认的核心源根，相对测试工作目录（Gradle 默认＝仓库根）。 */
    private static final String DEFAULT_ROOT = "src/main/java/club/heiqi/qz_architect/blueprint";

    /**
     * 文件数下界：只用来识别「扫错目录 / 目录为空」，因此取一个明显低于现状（43）又不至于随正常重构失效的值。
     * 调低它等于关掉第 ② 道门，别为了让测试变绿而调。
     */
    private static final int MIN_EXPECTED_FILES = 25;

    private static final Pattern PLATFORM_IMPORT = Pattern.compile(
        "^\\s*import\\s+(?:static\\s+)?(net\\.minecraft|net\\.minecraftforge)\\.",
        Pattern.MULTILINE);

    @Test
    public void blueprintDoesNotDependOnThePlatform() throws IOException {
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
            List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);
            for (int index = 0; index < lines.size(); index++) {
                Matcher matcher = PLATFORM_IMPORT.matcher(lines.get(index));
                if (matcher.find()) {
                    violations.add(root.relativize(source) + ":" + (index + 1) + ": " + lines.get(index).trim());
                }
            }
        }
        assertEquals("核心包不得依赖平台类型（用户口径：与 MC 无关非常重要）——"
                + "若这里是一条新端口，请把实现放到 integration/minecraft 侧，契约留在核心：" + violations,
            new ArrayList<String>(), violations);
    }
}
