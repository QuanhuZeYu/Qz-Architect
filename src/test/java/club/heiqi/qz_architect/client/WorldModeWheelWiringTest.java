package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

/**
 * 滚轮接线的字节码契约。
 *
 * <p><b>为什么需要它</b>：第 52 路审查用影子 classpath 实测——删 {@code setCanceled}、回退到消费型
 * {@code Mouse.getDWheel()}、去掉累积、把判据实参写死，这四条变异在全部 57 类 401 用例下<b>零失败</b>，
 * 而它们造成的回归（世界内滚轮又去切快捷栏）只有实机才看得见。原因很实在：{@code MouseEvent} 与 LWJGL
 * 都不在 CI 的 test runtime 上（实例化即 {@code NoClassDefFoundError}），事件处理器在仓内无法被驱动。</p>
 *
 * <p>所以这里断言<b>接线本身</b>不可回退的四条契约（读编译产物的常量池明文，不需要加载类）：
 * 订阅 Forge 事件、取消事件、不得回退消费型 API、累积与取走必须走手势累积器。
 * 同族先例：Qz-Miner 的 {@code KeyListenerMouseEventStructureTest} 用同样手法钉住滚轮接线。</p>
 *
 * <p>边界如实声明：本类钉不住"判据实参怎么算"（那需要真实 Minecraft 实例）——实参侧由
 * {@code WorldModeWheelPolicyTest} 覆盖纯逻辑，接线侧由本类覆盖"有没有接、接的是哪条通道"。</p>
 */
public class WorldModeWheelWiringTest {

    private static String controllerBytecode() throws IOException {
        try (InputStream in = ClientBlueprintPlacementController.class.getResourceAsStream(
                "/club/heiqi/qz_architect/client/ClientBlueprintPlacementController.class")) {
            assertNotNull("主类字节码必须在 test runtime classpath 上（build/classes/java/main）", in);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
            // 常量池里的类名/方法名是明文；ISO-8859-1 逐字节映射，避免 UTF-8 解码丢字节
            return new String(buffer.toByteArray(), StandardCharsets.ISO_8859_1);
        }
    }

    @Test
    public void wheelIsTakenOverThroughForgeEventAndCancelled() throws IOException {
        String code = controllerBytecode();
        assertTrue("必须订阅 Forge 的 MouseEvent（事件通道，不是自读 LWJGL 全局量）",
            code.contains("net/minecraftforge/client/event/MouseEvent"));
        assertTrue("必须取消事件：取消才让原版 changeCurrentItem 被跳过，否则世界内滚轮仍切快捷栏",
            code.contains("setCanceled"));
        assertFalse("不得回退到消费型 Mouse.getDWheel（第 51 路 BLOCK-1 的根因）",
            code.contains("getDWheel"));
        assertTrue("累积与取走必须走 WorldModeWheelGesture（取走即清零的唯一入口）",
            code.contains("WorldModeWheelGesture") && code.contains("takeStep"));
    }
}
