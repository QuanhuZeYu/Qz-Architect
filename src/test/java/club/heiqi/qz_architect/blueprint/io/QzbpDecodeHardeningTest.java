package club.heiqi.qz_architect.blueprint.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

/** 多人服务器安全设计 N3/N4 解码器加固的单元测试。 */
public class QzbpDecodeHardeningTest {

    /**
     * 默认解码策略：各项取<b>配置层值域上限</b>，即默认不额外设卡。
     *
     * <p>用户 2026-09-19 裁定「默认下可创建大小 == 可放置大小，且都是几乎无上限水平」——此前这里断言的是
     * 一组保守值（512 / 4096 / …），后果是本地能创建、放到服务端却被拒（实机日志里的
     * {@code blueprint_too_large}）。这条用例因此从「默认必须严格」翻转为「默认必须与创建侧一致」。</p>
     */
    @Test
    public void decodePolicyDefaultsToTheValueRangeCeilings() {
        BlueprintDecodePolicy policy = PlacementBlueprints.decodePolicy();

        assertEquals(Long.MAX_VALUE, policy.getMaxDimension());
        assertEquals(Long.MAX_VALUE, policy.getMaxCellCount());
        assertEquals(Long.MAX_VALUE, policy.getMaxStringBytes());
        assertEquals(Long.MAX_VALUE, policy.getMaxTotalStringBytes());
        assertEquals(Long.MAX_VALUE, policy.getMaxTotalStates());
        assertEquals(Long.MAX_VALUE, policy.getMaxPropertiesPerState());
        assertEquals(Long.MAX_VALUE, policy.getMaxTotalProperties());
        assertEquals(Long.MAX_VALUE, policy.getMaxDiscreteYawSteps());
        assertEquals((long) Integer.MAX_VALUE, policy.getMaxTileEntityPayloadBytes());
        assertEquals((long) Integer.MAX_VALUE, policy.getMaxDecompressedTileEntityPayloadBytes());
        assertEquals(BlueprintDecodePolicy.defaultPolicy(), policy);
    }

    /**
     * 显式收紧两项的策略。
     *
     * <p>下面两条用例验的是「<b>策略生效</b>」而不是「默认值是多少」，所以必须自带限额——默认已改为不设卡，
     * 继续拿它当「严格策略」用会让断言静默失去意义（这正是本批把默认值翻转后暴露出来的测试写法问题）。</p>
     */
    private static BlueprintDecodePolicy limitedBy(long maxDimension, long maxStringBytes) {
        return BlueprintDecodePolicy.builder()
            .maxDimension(maxDimension)
            .maxCellCount(Long.MAX_VALUE)
            .maxStringBytes(maxStringBytes)
            .maxTotalStringBytes(Long.MAX_VALUE)
            .maxTotalStates(Long.MAX_VALUE)
            .maxPropertiesPerState(Long.MAX_VALUE)
            .maxTotalProperties(Long.MAX_VALUE)
            .maxDiscreteYawSteps(Long.MAX_VALUE)
            .maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(Long.MAX_VALUE)
            .maxDecompressedTileEntityPayloadBytes(Long.MAX_VALUE)
            .maxManifestEntries(Long.MAX_VALUE)
            .build();
    }

    @Test
    public void truncatedVarIntAndPayloadAreRejectedAsFormatErrors() throws Exception {
        byte[] encoded = encode(blueprint(1, 1, 1, "test:ok", "Ok", new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, new byte[8])));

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
            () -> QzbpCodec.read(new ByteArrayInputStream(encoded),
                limitedBy(Long.MAX_VALUE, 65536L)));
    }

    @Test
    public void dimensionBeyondPolicyIsBlueprintTooLarge() throws Exception {
        byte[] encoded = encode(blueprint(513, 1, 1, "test:wide", "Wide", null));

        assertThrows(
            BlueprintTooLargeException.class,
            () -> QzbpCodec.read(new ByteArrayInputStream(encoded),
                limitedBy(512L, Long.MAX_VALUE)));
    }

    /**
     * wire 上的 TE payload 上限属 decode policy 十项之一：超限要报「可调大限额解决」（TOO_LARGE），
     * 不是「畸形输入」。第 76 路审查实证过两者对玩家的指引方向相反：报畸形时文案让玩家调小
     * maxQzbpBytes/maxNbtDepth，而真正该调的是 maxTileEntityPayloadBytes。
     */
    @Test
    public void tileEntityPayloadBeyondPolicyIsTooLarge() throws Exception {
        byte[] encoded = encode(blueprint(1, 1, 1, "test:te", "Te", new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, new byte[8])));
        BlueprintDecodePolicy tiny = BlueprintDecodePolicy.builder()
            .maxDimension(16)
            .maxCellCount(8)
            .maxStringBytes(1024)
            .maxTotalStringBytes(4096)
            .maxTotalStates(64)
            .maxPropertiesPerState(8)
            .maxTotalProperties(64)
            .maxDiscreteYawSteps(16)
            .maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(4)
            .maxDecompressedTileEntityPayloadBytes(64)
            .maxManifestEntries(Long.MAX_VALUE)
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

    private static Blueprint blueprint(long sizeX, long sizeY, long sizeZ, String id, String name, ComponentData data) {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse(id), name, sizeX, sizeY, sizeZ);
        Blueprint.Builder builder = Blueprint.builder(header);
        // 尺寸是世界方块数，派生 cell 数按 CubicCell.EDGE=16 向上取整；Builder 要求每个派生 cell 都已就位，
        // 因此超限尺寸（sizeX=513 -> 33 个 cell）也要先构造出完整的合法蓝图，才能验证解码侧策略门。
        for (long cellIndex = 0; cellIndex < header.getCellCount(); cellIndex++) {
            builder.append(cell(data));
        }
        return builder.build();
    }

    private static CubicCell cell(ComponentData data) {
        BlueprintState state = BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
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
                new ComponentData[][] { { data } });
    }

    private static String repeat(char value, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, value);
        return new String(chars);
    }
}
