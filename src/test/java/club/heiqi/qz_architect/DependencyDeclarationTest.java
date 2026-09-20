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

        String jar = bundledDevJar(repo);
        assertTrue("@Mod 下界必须与依赖件同版本（声明 " + lower + "，件 " + jar + "）",
            jar.startsWith("qz_uilib-" + lower + "-"));

        String gradle = new String(
            Files.readAllBytes(repo.resolve("dependencies.gradle")), StandardCharsets.UTF_8);
        assertTrue("dependencies.gradle 必须引用 libs 下这一份依赖件", gradle.contains("libs/" + jar));
        assertTrue("依赖件必须同时声明在编译期与测试期",
            gradle.indexOf("libs/" + jar) != gradle.lastIndexOf("libs/" + jar));
    }

    /**
     * <b>入口文档里的依赖件名也必须与 libs 下那一份一致</b>。
     *
     * <p>第 91 路独立审查的账：「现行接入是哪个件」这句话散在 README.md、docs/README.md、
     * docs/使用文档/功能现状.md 与 docs/历史报告/README.md 四处，而上面那条用例只钉 @Mod / libs /
     * dependencies.gradle 三处，换件时靠人工 grep——实际已连续两轮漏（{@code 703cd88} 漏三处、
     * {@code 5f87e08} 漏一处）。本用例只扫<b>声称现行口径</b>的两份入口文档：它们提到任一
     * {@code qz_uilib-*.jar} 时，那个名字必须就是 libs 下这一份。归档与历史文件不纳入：按归档约定
     * 它们保留原样，写旧件名是它们的正当内容。</p>
     */
    @Test
    public void everyDevJarNameInTheEntryDocumentsMatchesTheBundledOne() throws Exception {
        Path repo = Paths.get("").toAbsolutePath();
        String jar = bundledDevJar(repo);
        Pattern mentions = Pattern.compile("qz_uilib-[0-9A-Za-z.+-]*\\.jar");
        for (String relative : new String[] { "README.md", "docs/README.md" }) {
            Path file = repo.resolve(relative);
            if (!Files.isRegularFile(file)) {
                continue;
            }
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            Matcher matcher = mentions.matcher(text);
            while (matcher.find()) {
                assertEquals("入口文档写的依赖件名必须与 libs 下那一份一致：" + relative, jar, matcher.group());
            }
        }
    }

    /** @return libs/ 下那一份 qz_uilib 依赖件的文件名（多于一份即失败：旧件必须同刀删除） */
    private static String bundledDevJar(Path repo) throws Exception {
        List<String> jars;
        try (Stream<Path> files = Files.list(repo.resolve("libs"))) {
            jars = files.map(path -> path.getFileName().toString())
                .filter(name -> name.startsWith("qz_uilib-"))
                .collect(Collectors.toList());
        }
        assertEquals("libs 下应当恰好一份 qz_uilib 依赖件（旧件必须同刀删除）", 1, jars.size());
        return jars.get(0);
    }
}
