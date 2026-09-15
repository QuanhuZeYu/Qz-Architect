package club.heiqi.qz_architect.integration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * 服务器安全配置：配置层未 bootstrap 时（纯 JVM 测试环境）全量回落内置默认，且不得读成 0。
 *
 * <p>配置层就绪后的 YAML 覆盖与指令写入口留待实机验证——两者的真源是
 * {@link QzArchitectConfigSchema} 与 {@link ServerConfigMutationService}。</p>
 */
public class ServerPlacementConfigTest {

    @After
    public void restoreDefaults() {
        ServerPlacementConfig.reload();
    }

    @Test
    public void defaultsMatchTheApprovedLimits() {
        assertEquals(16 * 1024 * 1024, ServerPlacementConfig.getMaxQzbpBytes());
        assertEquals(16, ServerPlacementConfig.getMaxNbtDepth());
        assertEquals(1024 * 1024, ServerPlacementConfig.getMaxTileEntityPayloadBytes());
        assertEquals(4 * 1024 * 1024, ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
        assertEquals(BlueprintDecodePolicy.strictDefaults(), ServerPlacementConfig.decodePolicy());
        assertFalse(ServerPlacementConfig.exceedsMaxQzbpBytes(16 * 1024 * 1024));
        assertTrue(ServerPlacementConfig.exceedsMaxQzbpBytes(16 * 1024 * 1024 + 1));
    }
}
