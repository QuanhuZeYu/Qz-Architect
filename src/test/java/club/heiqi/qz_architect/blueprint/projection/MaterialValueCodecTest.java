package club.heiqi.qz_architect.blueprint.projection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/**
 * 材料身份 wire 契约（§6.4「枚举 ordinal 不作为 wire 稳定码」）：属性 kind 的码值是显式稳定码，
 * 重排 {@link StateValue.Kind} 不得改变编码字节；全 kind 往返逐值一致。断言是协议契约
 * （固定码值字节），不是源码快照。
 */
public class MaterialValueCodecTest {

    private static final SchemaRef SCHEMA = new SchemaRef(ContentId.parse("test:schema"), 0);

    /** 协议契约：kind 码（DIRECTION=0 … TOKEN=6）显式稳定，写读同一张表。 */
    @Test
    public void valueKindWireCodesAreExplicitAndStable() throws Exception {
        MaterialIdentity identity = identity(StateValue.integer(7), StateValue.token("tok"));
        byte[] encoded = MaterialValueCodec.bytes(identity);

        ByteArrayOutputStream expectedBytes = new ByteArrayOutputStream();
        DataOutputStream expected = new DataOutputStream(expectedBytes);
        expected.writeUTF("test:type");
        expected.writeUTF("test:schema");
        expected.writeInt(0);
        expected.writeInt(2);
        expected.writeUTF("test:k0");
        expected.writeByte(5); // WIRE_INTEGER：显式稳定码，不随 Kind.ordinal() 漂移
        expected.writeInt(7);
        expected.writeUTF("test:k1");
        expected.writeByte(6); // WIRE_TOKEN
        expected.writeUTF("tok");
        expected.writeInt(0);

        org.junit.Assert.assertArrayEquals("kind 码值是 wire 契约", expectedBytes.toByteArray(), encoded);
    }

    /** 全 kind 往返：写侧稳定码 + 读侧同一张表，逐值还原。 */
    @Test
    public void everyValueKindSurvivesTheRoundTrip() throws Exception {
        StateValue[] values = {
            StateValue.direction(StateValue.Direction.NORTH),
            StateValue.axis(StateValue.Axis.Y),
            StateValue.directionSet(0b100101),
            StateValue.discreteYaw(8L, 3L),
            StateValue.booleanValue(true),
            StateValue.integer(-42),
            StateValue.token("round-trip"),
        };
        MaterialIdentity original = identity(values);
        DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(MaterialValueCodec.bytes(original)));
        MaterialIdentity decoded = MaterialValueCodec.read(in);
        assertEquals("全 kind 往返必须逐值一致", original, decoded);
    }

    @Test
    public void unknownWireKindIsRejectedLoudly() throws Exception {
        byte[] encoded = MaterialValueCodec.bytes(identity(StateValue.integer(1)));
        // 篡改「test:k0」值段的 kind 字节为未知码必须被拒绝。
        // 写侧布局：UTF type、UTF schema + int 版本、int 属性数、UTF key、kind——两个 int 共 8 字节。
        int kindOffset = uTFBlockSize("test:type") + uTFBlockSize("test:schema") + 8 + uTFBlockSize("test:k0");
        encoded[kindOffset] = (byte) 0x7F;
        DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(encoded));
        assertThrows("未知 kind 码必须响亮拒绝", IOException.class, () -> MaterialValueCodec.read(in));
    }

    private static int uTFBlockSize(String text) {
        return 2 + text.length();
    }

    private static MaterialIdentity identity(StateValue... values) {
        ContentId[] keys = new ContentId[values.length];
        for (int index = 0; index < values.length; index++) {
            keys[index] = ContentId.parse("test:k" + index);
        }
        BlueprintState state = BlueprintState.content(
            SCHEMA, ContentId.parse("test:type"), keys, values);
        return new MaterialIdentity(new BlueprintContent(state, new ComponentData[0]));
    }
}
