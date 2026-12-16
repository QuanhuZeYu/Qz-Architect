package club.heiqi.qz_architect.core.model;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.storage.binary.ValueCodec;

/** 图与组共用编码。先限制递归和分配，再由图构造器统一裁决输出、端口、连线和组语义。 */
final class ModelArchiveGraph {
    static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_PORTS = ModelGraph.MAX_NODES * 16;
    private static final int MAX_TEXT = 65535;

    // 依赖目录按节点先序首次出现的身份排列，同一内容只附带一次。
    final Map<BlueprintIdentity, ModelCard> cards = new LinkedHashMap<>();
    private long materialBytes;
    private int remaining = ModelGraph.MAX_NODES;
    private int remainingPorts = MAX_PORTS * 4;

    private void register(ModelCard card) throws IOException {
        ModelCard old = cards.putIfAbsent(card.identity, card);
        if (old != null && (old.sizeX != card.sizeX || old.sizeY != card.sizeY || old.sizeZ != card.sizeZ)) {
            throw new IOException("同一蓝图身份的尺寸不一致");
        }
    }

    // 多层组可逐层再次公开同一批输入，端口记录的总开销需独立于节点数约束。
    private int ports(int size) throws IOException {
        count(size, Math.min(MAX_PORTS, remainingPorts));
        remainingPorts -= size;
        return size;
    }

    private static int count(int value, int limit) throws IOException {
        if (value < 0 || value > limit) {
            throw new IOException("节点或端口数量越界");
        }
        return value;
    }

    static void text(DataOutputStream out, String value) throws IOException {
        if (value.length() > MAX_TEXT) {
            throw new IOException("节点文本过长");
        }
        int start = out.size();
        ValueCodec.writeText(out, value);
        if (out.size() - start - Integer.BYTES > MAX_TEXT || out.size() > MAX_BYTES) {
            throw new IOException("节点文本或图数据过长");
        }
    }

    // 只在有界的图头字节流内读取，先检查长度再交给核心 UTF-8 解码器。
    static String text(DataInputStream in) throws IOException {
        in.mark(Integer.BYTES);
        int length = in.readInt();
        if (length < 0 || length > MAX_TEXT || length > in.available()) {
            throw new IOException("节点文本长度无效");
        }
        in.reset();
        return ValueCodec.readText(in);
    }

    void write(DataOutputStream out, ModelGraph graph) throws IOException {
        out.writeInt(graph.output);
        out.writeInt(graph.nodes.size());
        for (Node node : graph.nodes) {
            out.writeInt(node.id);
            text(out, node.op.name());
            out.writeInt(node.x);
            out.writeInt(node.y);
            text(out, node.name);
            out.writeInt(ports(node.values.size()));
            for (Map.Entry<String, String> value : node.values.entrySet()) {
                text(out, value.getKey());
                text(out, value.getValue());
            }
            out.writeInt(ports(node.inputs.size()));
            for (Map.Entry<String, Integer> edge : node.inputs.entrySet()) {
                text(out, edge.getKey());
                out.writeInt(edge.getValue());
            }
            if (node.op == ModelOp.BLUEPRINT) {
                writeCard(out, node.card);
            } else if (node.op == ModelOp.MATERIAL_PARAMETER) {
                out.writeBoolean(node.parameter != null);
                if (node.parameter != null) {
                    accountMaterial(node.parameter.state.memoryBytes());
                    text(out, node.parameter.identity);
                    ValueCodec.write(out, node.parameter.state);
                }
            } else if (node.group != null) {
                write(out, node.group);
            }
        }
        out.writeInt(ports(graph.exposed.size()));
        for (Pin pin : graph.exposed) {
            out.writeInt(pin.node);
            text(out, pin.port);
            text(out, pin.name);
        }
    }

    private void writeCard(DataOutputStream out, ModelCard card) throws IOException {
        out.writeBoolean(card != null);
        if (card == null) {
            return;
        }
        register(card);
        out.writeLong(card.identity.id.getMostSignificantBits());
        out.writeLong(card.identity.id.getLeastSignificantBits());
        out.write(card.identity.hash());
        text(out, card.name);
        out.writeInt(card.sizeX);
        out.writeInt(card.sizeY);
        out.writeInt(card.sizeZ);
    }

    ModelGraph read(DataInputStream in, int depth) throws IOException {
        if (depth > ModelGraph.MAX_DEPTH) {
            throw new IOException("节点组嵌套过深");
        }
        int output = in.readInt();
        int size = count(in.readInt(), remaining);
        remaining -= size;
        List<Node> nodes = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            nodes.add(readNode(in, depth));
        }
        int ports = ports(in.readInt());
        List<Pin> pins = new ArrayList<>(ports);
        for (int i = 0; i < ports; i++) {
            pins.add(new Pin(in.readInt(), text(in), text(in)));
        }
        return new ModelGraph(nodes, output, pins);
    }

    private Node readNode(DataInputStream in, int depth) throws IOException {
        int id = in.readInt();
        ModelOp op = ModelOp.valueOf(text(in));
        int x = in.readInt();
        int y = in.readInt();
        String name = text(in);
        Map<String, String> values = new LinkedHashMap<>();
        int constants = ports(in.readInt());
        for (int i = 0; i < constants; i++) {
            if (values.put(text(in), text(in)) != null) {
                throw new IOException("节点常量端口重复");
            }
        }
        Map<String, Integer> inputs = new LinkedHashMap<>();
        int edges = ports(in.readInt());
        for (int i = 0; i < edges; i++) {
            if (inputs.put(text(in), in.readInt()) != null) {
                throw new IOException("节点输入端口重复");
            }
        }
        ModelCard card = op == ModelOp.BLUEPRINT ? readCard(in) : null;
        ModelGraph group = op == ModelOp.GROUP ? read(in, depth + 1) : null;
        ModelRecipe.Material parameter = null;
        if (op == ModelOp.MATERIAL_PARAMETER && in.readBoolean()) {
            String identity = text(in);
            in.mark(in.available());
            accountMaterial(ValueCodec.scanMemory(in).retainedBytes);
            in.reset();
            parameter = new ModelRecipe.Material(identity, ValueCodec.read(in));
        }
        return new Node(id, op, x, y, values, inputs, card, group, name, parameter);
    }

    private void accountMaterial(long bytes) throws IOException {
        materialBytes = Math.addExact(materialBytes, bytes);
        if (materialBytes > ModelRecipe.MAX_MATERIAL_BYTES) throw new IOException("节点建材参数过大");
    }

    private ModelCard readCard(DataInputStream in) throws IOException {
        if (count(in.readUnsignedByte(), 1) == 0) {
            return null;
        }
        UUID id = new UUID(in.readLong(), in.readLong());
        byte[] hash = new byte[32];
        in.readFully(hash);
        ModelCard card = new ModelCard(new BlueprintIdentity(id, hash), text(in), in.readInt(), in.readInt(),
            in.readInt());
        register(card);
        return card;
    }
}
