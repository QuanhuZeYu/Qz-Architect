package club.heiqi.qz_architect.core.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;

/** 同一替换节点的各对端口只读一次输入。第一对沿用原键，新增端口随图中实际配置增减。 */
public final class ModelReplacements {
    private ModelReplacements() {}

    public static String from(int pair) {
        return pair == 0 ? "from" : "from" + (pair + 1);
    }

    public static String to(int pair) {
        return pair == 0 ? "material" : "material" + (pair + 1);
    }

    private static boolean defined(Node node, String key) {
        return node.values.containsKey(key) || node.inputs.containsKey(key);
    }

    static List<Socket> ports(Node node) {
        List<Socket> result = new ArrayList<>(ModelOp.REPLACE.sockets);
        for (int pair = 1; pair < ModelRecipe.MAX_SLOTS; pair++) {
            if (!defined(node, from(pair)) && !defined(node, to(pair))) break;
            result.add(new Socket(from(pair), ModelOp.Kind.MATERIAL, "0"));
            result.add(new Socket(to(pair), ModelOp.Kind.MATERIAL, "1"));
        }
        return Collections.unmodifiableList(result);
    }

    public static int count(Node node) {
        if (node.op != ModelOp.REPLACE) throw new IllegalArgumentException("该节点不能替换建材");
        return (node.sockets().size() - 1) / 2;
    }

    public static ModelGraph resize(ModelGraph graph, int id, int count) {
        Node node = graph.node(id);
        int previous = count(node);
        if (count < 1 || count > ModelRecipe.MAX_SLOTS) throw new IllegalArgumentException("替换项数量越界");
        if (count == previous) return graph;
        Map<String, String> values = new LinkedHashMap<>(node.values);
        Map<String, Integer> inputs = new LinkedHashMap<>(node.inputs);
        for (int i = previous; i < count; i++) {
            values.put(from(i), Integer.toString(Math.min(i * 2, ModelRecipe.MAX_SLOTS - 2)));
            values.put(to(i), Integer.toString(Math.min(i * 2 + 1, ModelRecipe.MAX_SLOTS - 1)));
        }
        List<Pin> exposed = new ArrayList<>(graph.exposed);
        for (int i = count; i < previous; i++) {
            String a = from(i);
            String b = to(i);
            values.remove(a);
            values.remove(b);
            inputs.remove(a);
            inputs.remove(b);
            exposed.removeIf(pin -> pin.node == id && (a.equals(pin.port) || b.equals(pin.port)));
        }
        List<Node> nodes = new ArrayList<>(graph.nodes);
        nodes.set(nodes.indexOf(node), new Node(id, node.op, node.x, node.y, values, inputs, null, null, node.name));
        return new ModelGraph(nodes, graph.output, exposed);
    }
}
