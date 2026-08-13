package club.heiqi.qz_architect.integration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/** 服务器安全配置：默认值、系统属性覆盖与 decode policy 构建。 */
public class ServerPlacementConfigTest {

    @After
    public void restoreDefaults() {
        for (String key : new String[] {
            "maxQzbpBytes", "maxNbtDepth", "maxDimension", "maxCellCount", "maxTotalStates",
            "maxTotalStringBytes", "maxStringBytes", "maxPropertiesPerState", "maxTotalProperties",
            "maxDiscreteYawSteps", "maxTileEntityPayloadBytes", "maxDecompressedTileEntityPayloadBytes",
        }) {
            System.clearProperty(ServerPlacementConfig.PROPERTY_PREFIX + key);
        }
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

    @Test
    public void systemPropertiesOverrideTheDefaultsAfterReload() {
        System.setProperty(ServerPlacementConfig.PROPERTY_PREFIX + "maxQzbpBytes", "1000");
        System.setProperty(ServerPlacementConfig.PROPERTY_PREFIX + "maxNbtDepth", "3");
        System.setProperty(ServerPlacementConfig.PROPERTY_PREFIX + "maxDimension", "40");
        ServerPlacementConfig.reload();

        assertEquals(1000, ServerPlacementConfig.getMaxQzbpBytes());
        assertEquals(3, ServerPlacementConfig.getMaxNbtDepth());
        assertEquals(40L, ServerPlacementConfig.decodePolicy().getMaxDimension());
        assertEquals(
            BlueprintDecodePolicy.STRICT_MAX_CELL_COUNT,
            ServerPlacementConfig.decodePolicy().getMaxCellCount());
        assertTrue(ServerPlacementConfig.exceedsMaxQzbpBytes(1001));
        assertFalse(ServerPlacementConfig.exceedsMaxQzbpBytes(1000));
    }

    @Test
    public void invalidPropertiesFallBackToDefaults() {
        System.setProperty(ServerPlacementConfig.PROPERTY_PREFIX + "maxQzbpBytes", "not-a-number");
        System.setProperty(ServerPlacementConfig.PROPERTY_PREFIX + "maxNbtDepth", "0");
        System.setProperty(ServerPlacementConfig.PROPERTY_PREFIX + "maxDimension", "-5");
        ServerPlacementConfig.reload();

        assertEquals(16 * 1024 * 1024, ServerPlacementConfig.getMaxQzbpBytes());
        assertEquals(16, ServerPlacementConfig.getMaxNbtDepth());
        assertEquals(
            BlueprintDecodePolicy.STRICT_MAX_DIMENSION,
            ServerPlacementConfig.decodePolicy().getMaxDimension());
    }
}
