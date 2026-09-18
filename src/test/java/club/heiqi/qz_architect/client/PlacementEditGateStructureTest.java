package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

/**
 * 编辑屏障的结构契约。
 *
 * <p><b>契约</b>（用户 2026-09-18 裁定）：业务层自己管理可编辑性，屏障要提升到"任意位置都能阻止非法操作"，
 * 而不是只在面板层；提交即移交，玩家不再拥有编辑权。所有会改会话状态的入口都必须先过
 * {@code requireEditableSession()}。</p>
 *
 * <p><b>为什么用源码结构断言</b>：这条契约的失败形态是"某个入口漏了查询"——第 52 路审查 F-1 正是这样
 * 漏出来的（世界内模式的滚轮绕过 UI 落进会话异常，异常被 FML 事件总线重抛成崩溃报告）。要覆盖它需要
 * 真实 Minecraft 实例逐个驱动入口（仓内 CI 没有 LWJGL、没有客户端），而"漏一个入口"既最容易发生、
 * 后果又最重，所以用"入口方法体内必须出现屏障调用"钉住。同族先例：Qz-Miner 的 {@code JavaSourceSlices}
 * 与 {@code KeyListenerMouseEventStructureTest}。</p>
 *
 * <p><b>边界如实声明</b>：本类只钉"入口有没有过屏障"，不钉屏障自身的判据（那是
 * {@code ClientPlacementSession.isEditable()} 的职责，由会话用例覆盖）。</p>
 */
public class PlacementEditGateStructureTest {

    /** 会改会话状态的入口：新增入口若忘记过屏障，这里就该加一行并让它失败。 */
    private static final String[] GATED_ENTRY_POINTS = {
        "toggleWorldMode", "movePlayerSpace", "adjustYaw", "adjustPitch", "setForce",
        "applyTransform", "resetTransform", "undoTransform", "setLayerSingle", "clearLayer",
        "setSkipUnplaceable", "stepLayerQuietly",
    };

    @Test
    public void everySessionWriteEntryPointPassesTheEditGate() throws IOException {
        String text = controllerSource();
        for (String entry : GATED_ENTRY_POINTS) {
            String marker = "void " + entry + "(";
            int start = text.indexOf(marker);
            assertTrue("找不到入口方法（可能被改名/删除）：" + entry, start >= 0);
            int bodyStart = text.indexOf('\n', start);
            // 取整段方法体（下一个行首四空格的右括号为止）：窗口法对长方法会漏（toggleWorldMode
            // 的退出分支就有几十行，屏障在进入分支里）
            int bodyEnd = text.indexOf("\n    }\n", bodyStart);
            String body = text.substring(bodyStart, bodyEnd > bodyStart ? bodyEnd : text.length());
            assertTrue("入口 " + entry + " 必须先过编辑屏障 requireEditableSession()"
                    + "（业务语义：提交即移交，玩家不再拥有编辑权）",
                body.contains("requireEditableSession()"));
        }
    }

    private static String controllerSource() throws IOException {
        Path[] candidates = {
            Paths.get("src", "main", "java", "club", "heiqi", "qz_architect", "client",
                "ClientBlueprintPlacementController.java"),
            Paths.get("..", "src", "main", "java", "club", "heiqi", "qz_architect", "client",
                "ClientBlueprintPlacementController.java"),
        };
        for (Path candidate : candidates) {
            if (Files.exists(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("找不到控制器源码（测试工作目录应为仓库根）："
            + candidates[0].toAbsolutePath());
    }
}
