package club.heiqi.qz_architect.blueprint.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/** inventory v0 的平台无关编码；未知组件按原始 schema/payload 保留，不猜读其内容。 */
public final class InventoryComponentCodec {
    public static final int VERSION = 0;
    private static final int MAX_SLOTS = 4096;
    private static final int MAX_COMPONENTS = 256;
    private static final int MAX_PAYLOAD = 1024 * 1024;
    private static final int WIRE_DIRECTION = 0;
    private static final int WIRE_AXIS = 1;
    private static final int WIRE_DIRECTION_SET = 2;
    private static final int WIRE_DISCRETE_YAW = 3;
    private static final int WIRE_BOOLEAN = 4;
    private static final int WIRE_INTEGER = 5;
    private static final int WIRE_TOKEN = 6;

    private InventoryComponentCodec() {}

    public static byte[] encode(InventoryContents value) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            write(value, bytes);
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw new IllegalArgumentException("Inventory contents cannot be encoded", failure);
        }
    }

    public static void write(InventoryContents value, OutputStream output) throws IOException {
        if (value == null) throw new NullPointerException("value");
        if (output == null) throw new NullPointerException("output");
        DataOutputStream out = new DataOutputStream(output);
        out.writeInt(VERSION);
        out.writeInt(value.slots().size());
        for (InventoryContents.Slot slot : value.slots()) {
            out.writeUTF(slot.slot().toString());
            switch (slot.kind()) {
                case EMPTY:
                    out.writeByte(0);
                    break;
                case PRESENT:
                    out.writeByte(1);
                    out.writeLong(slot.count());
                    writeItem(out, slot.item());
                    break;
                case UNOBSERVED:
                    out.writeByte(2);
                    break;
                default:
                    throw new IOException("Unknown inventory slot kind");
            }
        }
        out.flush();
    }

    public static InventoryContents decode(byte[] encoded) throws IOException {
        if (encoded == null) throw new NullPointerException("encoded");
        return read(new ByteArrayInputStream(encoded));
    }

    public static InventoryContents read(InputStream input) throws IOException {
        if (input == null) throw new NullPointerException("input");
        DataInputStream in = new DataInputStream(input);
        if (in.readInt() != VERSION) throw new IOException("Unsupported inventory component version");
        int size = bounded(in.readInt(), MAX_SLOTS, "slot count");
        ArrayList<InventoryContents.Slot> slots = new ArrayList<InventoryContents.Slot>(size);
        for (int i = 0; i < size; i++) {
            ContentId slot = ContentId.parse(in.readUTF());
            int kind = in.readUnsignedByte();
            switch (kind) {
                case 0:
                    slots.add(InventoryContents.Slot.empty(slot));
                    break;
                case 1:
                    long count = in.readLong();
                    slots.add(InventoryContents.Slot.present(slot, readItem(in), count));
                    break;
                case 2:
                    slots.add(InventoryContents.Slot.unobserved(slot));
                    break;
                default:
                    throw new IOException("Unknown inventory slot kind: " + kind);
            }
        }
        if (in.available() != 0) throw new IOException("Trailing inventory component bytes");
        return new InventoryContents(slots);
    }

    private static void writeItem(DataOutputStream out, BlueprintContent item) throws IOException {
        if (item.isUnknown()) throw new IOException("Unknown inventory item schema must remain outside codec");
        BlueprintState state = item.getState();
        if (state.isEmpty()) throw new IOException("Inventory item cannot be empty");
        out.writeUTF(state.getType().toString());
        writeSchema(out, state.getSchema());
        out.writeInt(state.getPropertyCount());
        for (int i = 0; i < state.getPropertyCount(); i++) {
            out.writeUTF(state.getPropertyKey(i).toString());
            writeValue(out, state.getPropertyValue(i));
        }
        ComponentData[] components = item.getComponents();
        if (components.length > MAX_COMPONENTS) throw new IOException("Too many inventory item components");
        out.writeInt(components.length);
        for (ComponentData component : components) {
            out.writeUTF(component.getId().toString());
            writeSchema(out, component.getSchema());
            out.writeBoolean(component.getSourceFormat() != null);
            if (component.getSourceFormat() != null) out.writeUTF(component.getSourceFormat());
            if (component.size() > MAX_PAYLOAD) throw new IOException("Inventory component payload exceeds limit");
            out.writeInt(component.size());
            out.write(component.getPayload());
        }
    }

    private static BlueprintContent readItem(DataInputStream in) throws IOException {
        ContentId type = ContentId.parse(in.readUTF());
        SchemaRef schema = readSchema(in);
        int properties = bounded(in.readInt(), 1024, "property count");
        ContentId[] keys = new ContentId[properties];
        StateValue[] values = new StateValue[properties];
        for (int i = 0; i < properties; i++) {
            keys[i] = ContentId.parse(in.readUTF());
            values[i] = readValue(in);
        }
        int componentCount = bounded(in.readInt(), MAX_COMPONENTS, "component count");
        ComponentData[] components = new ComponentData[componentCount];
        for (int i = 0; i < componentCount; i++) {
            ContentId id = ContentId.parse(in.readUTF());
            SchemaRef componentSchema = readSchema(in);
            boolean hasSource = in.readBoolean();
            String source = hasSource ? in.readUTF() : null;
            int payloadLength = bounded(in.readInt(), MAX_PAYLOAD, "component payload");
            byte[] payload = new byte[payloadLength];
            in.readFully(payload);
            components[i] = new ComponentData(id, componentSchema, source, payload);
        }
        return new BlueprintContent(BlueprintState.content(schema, type, keys, values), components);
    }

    private static void writeSchema(DataOutputStream out, SchemaRef schema) throws IOException {
        out.writeUTF(schema.getFormatId().toString());
        out.writeInt(schema.getVersion());
    }
    private static SchemaRef readSchema(DataInputStream in) throws IOException {
        return new SchemaRef(ContentId.parse(in.readUTF()), in.readInt());
    }
    private static void writeValue(DataOutputStream out, StateValue value) throws IOException {
        switch (value.getKind()) {
            case DIRECTION: out.writeByte(WIRE_DIRECTION); out.writeByte(value.getDirection().getCode()); break;
            case AXIS: out.writeByte(WIRE_AXIS); out.writeByte(value.getAxis().getCode()); break;
            case DIRECTION_SET: out.writeByte(WIRE_DIRECTION_SET); out.writeByte(value.getDirectionMask()); break;
            case DISCRETE_YAW: out.writeByte(WIRE_DISCRETE_YAW); out.writeLong(value.getDiscreteYawStepCount()); out.writeLong(value.getDiscreteYawIndex()); break;
            case BOOLEAN: out.writeByte(WIRE_BOOLEAN); out.writeBoolean(value.getBoolean()); break;
            case INTEGER: out.writeByte(WIRE_INTEGER); out.writeInt(value.getInteger()); break;
            case TOKEN: out.writeByte(WIRE_TOKEN); out.writeUTF(value.getToken()); break;
            default: throw new IOException("Unknown inventory property kind");
        }
    }
    private static StateValue readValue(DataInputStream in) throws IOException {
        switch (in.readUnsignedByte()) {
            case WIRE_DIRECTION: return StateValue.direction(StateValue.Direction.fromCode(in.readUnsignedByte()));
            case WIRE_AXIS: return StateValue.axis(StateValue.Axis.fromCode(in.readUnsignedByte()));
            case WIRE_DIRECTION_SET: return StateValue.directionSet(in.readUnsignedByte());
            case WIRE_DISCRETE_YAW: return StateValue.discreteYaw(in.readLong(), in.readLong());
            case WIRE_BOOLEAN: return StateValue.booleanValue(in.readBoolean());
            case WIRE_INTEGER: return StateValue.integer(in.readInt());
            case WIRE_TOKEN: return StateValue.token(in.readUTF());
            default: throw new IOException("Unknown inventory property kind");
        }
    }
    private static int bounded(int value, int maximum, String field) throws IOException {
        if (value < 0 || value > maximum) throw new IOException("Invalid inventory " + field);
        return value;
    }
}
