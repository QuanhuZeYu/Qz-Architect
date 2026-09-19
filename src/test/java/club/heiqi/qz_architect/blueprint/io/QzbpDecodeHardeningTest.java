package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

/** 多人服务器安全设计 N3/N4 解码器加固的单元测试。 */
public class QzbpDecodeHardeningTest {

    @Test
    public void decodePolicyUsesStrictDefaultsInsteadOfPermissive() {
        BlueprintDecodePolicy policy = PlacementBlueprints.decodePolicy();

        assertNotEquals(BlueprintDecodePolicy.permissive(), policy);
        assertEquals(512L, policy.getMaxDimension());
        assertEquals(4096L, policy.getMaxCellCount());
        assertEquals(65536L, policy.getMaxStringBytes());
        assertEquals(4L * 1024 * 1024, policy.getMaxTotalStringBytes());
        assertEquals(65536L, policy.getMaxTotalStates());
        assertEquals(64L, policy.getMaxPropertiesPerState());
        assertEquals(262144L, policy.getMaxTotalProperties());
        assertEquals(64L, policy.getMaxDiscreteYawSteps());
        assertEquals(1024L * 1024, policy.getMaxTileEntityPayloadBytes());
        assertEquals(4L * 1024 * 1024, policy.getMaxDecompressedTileEntityPayloadBytes());
        assertEquals(BlueprintDecodePolicy.strictDefaults(), policy);
    }

    @Test
    public void truncatedVarIntAndPayloadAreRejectedAsFormatErrors() throws Exception {
        byte[] encoded = encode(blueprint(1, 1, 1, "test:ok", "Ok", new TileEntityData(new byte[8])));

        byte[] truncatedCellVarInt = Arrays.copyOf(encoded, encoded.length - 9);
        assertThrows(
            BlueprintFormatException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(truncatedCellVarInt), PlacementBlueprints.decodePolicy()));

        byte[] truncatedHeaderVarInt = Arrays.copyOf(encoded, 7);
        assertThrows(
            BlueprintFormatException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(truncatedHeaderVarInt), PlacementBlueprints.decodePolicy()));
    }

    @Test
    public void stringLengthBeyondPolicyIsBlueprintTooLarge() throws Exception {
        byte[] encoded = encode(blueprint(1, 1, 1, "test:long", repeat('a', 70000), null));

        assertThrows(
            BlueprintTooLargeException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(encoded), PlacementBlueprints.decodePolicy()));
    }

    @Test
    public void dimensionBeyondPolicyIsBlueprintTooLarge() throws Exception {
        byte[] encoded = encode(blueprint(513, 1, 1, "test:wide", "Wide", null));

        assertThrows(
            BlueprintTooLargeException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(encoded), PlacementBlueprints.decodePolicy()));
    }

    /**
     * wire 上的 TE payload 上限属 decode policy 十项之一：超限要报「可调大限额解决」（TOO_LARGE），
     * 不是「畸形输入」。第 76 路审查实证过两者对玩家的指引方向相反：报畸形时文案让玩家调小
     * maxQzbpBytes/maxNbtDepth，而真正该调的是 maxTileEntityPayloadBytes。
     */
    @Test
    public void tileEntityPayloadBeyondPolicyIsTooLarge() throws Exception {
        byte[] encoded = encode(blueprint(1, 1, 1, "test:te", "Te", new TileEntityData(new byte[8])));
        BlueprintDecodePolicy tiny = BlueprintDecodePolicy.builder()
            .maxDimension(16)
            .maxCellCount(8)
            .maxStringBytes(1024)
            .maxTotalStringBytes(4096)
            .maxTotalStates(64)
            .maxPropertiesPerState(8)
            .maxTotalProperties(64)
            .maxDiscreteYawSteps(16)
            .maxTileEntityPayloadBytes(4)
            .maxDecompressedTileEntityPayloadBytes(64)
            .build();

        assertThrows(
            BlueprintTooLargeException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(encoded), tiny));
    }

    @Test
    public void policyViolationsRemainFormatErrorsForCompatibility() {
        assertTrue(BlueprintFormatException.class.isAssignableFrom(BlueprintTooLargeException.class));
        assertTrue(BlueprintFormatException.class.isAssignableFrom(MalformedBlueprintException.class));
    }

    private static byte[] encode(Blueprint blueprint) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        QzbpCodec.write(blueprint, output);
        return output.toByteArray();
    }

    private static Blueprint blueprint(long sizeX, long sizeY, long sizeZ, String id, String name, TileEntityData data) {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse(id), name, sizeX, sizeY, sizeZ);
        Blueprint.Builder builder = Blueprint.builder(header);
        // 尺寸是世界方块数，派生 cell 数按 CubicCell.EDGE=16 向上取整；Builder 要求每个派生 cell 都已就位，
        // 因此超限尺寸（sizeX=513 -> 33 个 cell）也要先构造出完整的合法蓝图，才能验证解码侧策略门。
        for (long cellIndex = 0; cellIndex < header.getCellCount(); cellIndex++) {
            builder.append(cell(data));
        }
        return builder.build();
    }

    private static CubicCell cell(TileEntityData data) {
        BlueprintState state = BlueprintState.content(
            ContentId.parse("test:block"),
            new ContentId[0],
            new StateValue[0]);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == 0 ? 1 : 0);
        }
        return data == null
            ? new CubicCell(new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze())
            : new CubicCell(
                new BlueprintState[] { BlueprintState.empty(), state },
                ids.freeze(),
                new int[] { 0 },
                new TileEntityData[] { data });
    }

    private static String repeat(char value, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, value);
        return new String(chars);
    }
}
