package club.heiqi.qz_architect.blueprint.projection;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/** 材料持久化的规范值编码；宿主字段由有身份属性/组件承载，布局不认识damage或NBT。 */
final class MaterialValueCodec {
    private MaterialValueCodec() {}
    static byte[] bytes(MaterialIdentity identity) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            write(new DataOutputStream(bytes), identity);
            return bytes.toByteArray();
        } catch (IOException failure) { throw new IllegalArgumentException("Material identity cannot be encoded", failure); }
    }
    static void write(DataOutputStream out, MaterialIdentity identity) throws IOException {
        BlueprintContent content = identity.getContent();
        BlueprintState state = content.getState();
        out.writeUTF(state.getType().toString()); writeSchema(out, state.getSchema());
        out.writeInt(state.getPropertyCount());
        for (int i = 0; i < state.getPropertyCount(); i++) {
            out.writeUTF(state.getPropertyKey(i).toString()); writeValue(out, state.getPropertyValue(i));
        }
        ComponentData[] components = content.getComponents(); out.writeInt(components.length);
        for (ComponentData component : components) {
            out.writeUTF(component.getId().toString()); writeSchema(out, component.getSchema());
            out.writeBoolean(component.getSourceFormat() != null);
            if (component.getSourceFormat() != null) out.writeUTF(component.getSourceFormat());
            out.writeInt(component.size()); out.write(component.getPayload());
        }
    }
    static MaterialIdentity read(DataInputStream in) throws IOException {
        ContentId type = ContentId.parse(in.readUTF()); SchemaRef schema = readSchema(in);
        int count = bounded(in.readInt(), in.available(), "property count");
        ContentId[] keys = new ContentId[count]; StateValue[] values = new StateValue[count];
        for (int i = 0; i < count; i++) { keys[i] = ContentId.parse(in.readUTF()); values[i] = readValue(in); }
        int size = bounded(in.readInt(), in.available(), "component count");
        ComponentData[] components = new ComponentData[size];
        for (int i = 0; i < size; i++) {
            ContentId id = ContentId.parse(in.readUTF()); SchemaRef format = readSchema(in);
            int flag = in.readUnsignedByte(); if (flag > 1) throw new IOException("Invalid component source flag");
            String source = flag == 0 ? null : in.readUTF();
            byte[] bytes = new byte[bounded(in.readInt(), in.available(), "component payload")]; in.readFully(bytes);
            components[i] = new ComponentData(id, format, source, bytes);
        }
        return new MaterialIdentity(new BlueprintContent(BlueprintState.content(schema,type,keys,values),components));
    }
    private static int bounded(int count,int remaining,String field) throws IOException {
        if (count < 0 || count > remaining || count > 65535) throw new IOException("Invalid material " + field);
        return count;
    }
    private static void writeSchema(DataOutputStream out,SchemaRef schema) throws IOException {
        out.writeUTF(schema.getFormatId().toString()); out.writeInt(schema.getVersion());
    }
    private static SchemaRef readSchema(DataInputStream in) throws IOException { return new SchemaRef(ContentId.parse(in.readUTF()),in.readInt()); }
    /**
     * StateValue 种类的 wire 稳定码（材料身份持久化的规范值编码）。
     *
     * <p><b>显式映射，不读 ordinal</b>（§6.4：枚举 ordinal 不作为 wire 稳定码）：重排或插入
     * {@link StateValue.Kind} 不得改变这些码值，新增种类只能追加新码、既有码永不复用。
     * 读侧 {@link #readValue} 用同一表；码值契约由 {@code MaterialValueCodecTest} 钉住。</p>
     */
    private static final int WIRE_DIRECTION = 0;
    private static final int WIRE_AXIS = 1;
    private static final int WIRE_DIRECTION_SET = 2;
    private static final int WIRE_DISCRETE_YAW = 3;
    private static final int WIRE_BOOLEAN = 4;
    private static final int WIRE_INTEGER = 5;
    private static final int WIRE_TOKEN = 6;

    private static int valueKindCode(StateValue.Kind kind) {
        switch (kind) {
            case DIRECTION: return WIRE_DIRECTION;
            case AXIS: return WIRE_AXIS;
            case DIRECTION_SET: return WIRE_DIRECTION_SET;
            case DISCRETE_YAW: return WIRE_DISCRETE_YAW;
            case BOOLEAN: return WIRE_BOOLEAN;
            case INTEGER: return WIRE_INTEGER;
            case TOKEN: return WIRE_TOKEN;
            default: throw new IllegalStateException("Unknown material property kind: " + kind);
        }
    }

    private static void writeValue(DataOutputStream out,StateValue value) throws IOException {
        out.writeByte(valueKindCode(value.getKind()));
        switch (value.getKind()) {
            case DIRECTION: out.writeByte(value.getDirection().getCode()); break;
            case AXIS: out.writeByte(value.getAxis().getCode()); break;
            case DIRECTION_SET: out.writeByte(value.getDirectionMask()); break;
            case DISCRETE_YAW: out.writeLong(value.getDiscreteYawStepCount()); out.writeLong(value.getDiscreteYawIndex()); break;
            case BOOLEAN: out.writeBoolean(value.getBoolean()); break;
            case INTEGER: out.writeInt(value.getInteger()); break;
            case TOKEN: out.writeUTF(value.getToken()); break;
            default: throw new IOException("Unknown material property kind");
        }
    }
    private static StateValue readValue(DataInputStream in) throws IOException {
        switch (in.readUnsignedByte()) {
            case WIRE_DIRECTION: return StateValue.direction(StateValue.Direction.fromCode(in.readUnsignedByte()));
            case WIRE_AXIS: return StateValue.axis(StateValue.Axis.fromCode(in.readUnsignedByte()));
            case WIRE_DIRECTION_SET: return StateValue.directionSet(in.readUnsignedByte());
            case WIRE_DISCRETE_YAW: return StateValue.discreteYaw(in.readLong(),in.readLong());
            case WIRE_BOOLEAN: int flag = in.readUnsignedByte(); if (flag > 1) throw new IOException("Invalid material boolean"); return StateValue.booleanValue(flag != 0);
            case WIRE_INTEGER: return StateValue.integer(in.readInt());
            case WIRE_TOKEN: return StateValue.token(in.readUTF());
            default: throw new IOException("Unknown material property kind");
        }
    }
}
