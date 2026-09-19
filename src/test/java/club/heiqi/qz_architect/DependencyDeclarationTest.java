package club.heiqi.qz_architect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * 依赖声明的两处同源防线（第 73 路 R73-O9）。
 *
 * <p>AGENTS.md 的项目边界要求「依赖件与 {@code @Mod} 区间两处改版必须同改」，此前只有人肉纪律：
 * 换了 libs 件而忘了抬区间（或反之）会在实机被 FML 依赖检查拒绝，而全仓测试照样绿。这条用例把三处
 * （{@code @Mod} 区间、{@code libs/} 下的件、{@code dependencies.gradle} 的引用）互相钉住。</p>
 */
public class DependencyDeclarationTest {

    @Test
    public void theModRangeAndTheBundledDevJarStayInSync() throws Exception {
        Path repo = Paths.get("").toAbsolutePath();
        String source = new String(
            Files.readAllBytes(repo.resolve("src/main/java/club/heiqi/qz_architect/QzArchitect.java")),
            StandardCharsets.UTF_8);
        Matcher range = Pattern.compile("required-after:qz_uilib@\\[([^,]+),([^)]+)\\)").matcher(source);
        assertTrue("@Mod 声明里必须能读到 qz_uilib 依赖区间", range.find());
        String lower = range.group(1);

        List<String> jars;
        try (Stream<Path> files = Files.list(repo.resolve("libs"))) {
            jars = files.map(path -> path.getFileName().toString())
                .filter(name -> name.startsWith("qz_uilib-"))
                .collect(Collectors.toList());
        }
        assertEquals("libs 下应当恰好一份 qz_uilib 依赖件（旧件必须同刀删除）", 1, jars.size());
        String jar = jars.get(0);
        assertTrue("@Mod 下界必须与依赖件同版本（声明 " + lower + "，件 " + jar + "）",
            jar.startsWith("qz_uilib-" + lower + "-"));

        String gradle = new String(
            Files.readAllBytes(repo.resolve("dependencies.gradle")), StandardCharsets.UTF_8);
        assertTrue("dependencies.gradle 必须引用 libs 下这一份依赖件", gradle.contains("libs/" + jar));
        assertTrue("依赖件必须同时声明在编译期与测试期",
            gradle.indexOf("libs/" + jar) != gradle.lastIndexOf("libs/" + jar));
    }
}
