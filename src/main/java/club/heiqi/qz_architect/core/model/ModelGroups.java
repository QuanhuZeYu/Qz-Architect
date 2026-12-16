package club.heiqi.qz_architect.core.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;

/** 组节点与组内输出共用父图中的标识，所有下游引用都保持不变。 */
public final class ModelGroups {
    private ModelGroups() {}

    public static ModelGraph pack(ModelGraph graph, Set<Integer> selection, int root, String name) {
        if (!selection.contains(root)) {
            throw new IllegalArgumentException("请在选区中指定组输出节点");
        }
        Node output = graph.node(root);
        checkOutput(selection, root, graph.output);
        List<Pin> exposed = new ArrayList<>();
        Map<String, Pin> ports = new LinkedHashMap<>();
        for (Pin pin : graph.exposed) {
            if (selection.contains(pin.node)) {
                ports.put(pin.key(), pin);
                exposed.add(redirect(pin, root, pin.key()));
            } else {
                exposed.add(pin);
            }
        }

        List<Node> inner = new ArrayList<>();
        List<Node> outer = new ArrayList<>();
        Map<String, Integer> inputs = new LinkedHashMap<>();
        int position = 0;
        for (Node node : graph.nodes) {
            if (node.id == root) {
                position = outer.size();
            }
            if (selection.contains(node.id)) {
                inner.add(splitInputs(node, selection, ports, inputs));
            } else {
                for (int source : node.inputs.values()) {
                    checkOutput(selection, root, source);
                }
                outer.add(node);
            }
        }
        if (inner.size() != selection.size()) {
            throw new IllegalArgumentException("选中的节点已不存在，请重新选择");
        }
        ModelGraph group = new ModelGraph(inner, root, new ArrayList<>(ports.values()));
        outer.add(position, new Node(root, ModelOp.GROUP, output.x, output.y, Collections.emptyMap(), inputs,
            null, group, name));
        return new ModelGraph(outer, graph.output, exposed);
    }

    private static void checkOutput(Set<Integer> selection, int root, int source) {
        if (source != root && selection.contains(source)) {
            throw new IllegalArgumentException("节点 " + source + " 也向组外输出，请将它设为唯一组输出或调整选区");
        }
    }

    private static Node splitInputs(Node node, Set<Integer> selection, Map<String, Pin> ports,
        Map<String, Integer> inputs) {
        Map<String, Integer> local = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> edge : node.inputs.entrySet()) {
            String port = edge.getKey();
            if (selection.contains(edge.getValue())) {
                local.put(port, edge.getValue());
            } else {
                Pin pin = new Pin(node.id, port, port);
                ports.putIfAbsent(pin.key(), pin);
                inputs.put(pin.key(), edge.getValue());
            }
        }
        if (local.size() == node.inputs.size()) {
            return node;
        }
        return new Node(node.id, node.op, node.x, node.y, node.values, local, node.card, node.group, node.name, node.parameter);
    }

    public static ModelGraph unpack(ModelGraph graph, int id) {
        Node wrapper = graph.node(id);
        if (wrapper.group == null) {
            throw new IllegalArgumentException("请选择要展开的节点组");
        }
        Node output = wrapper.group.node(wrapper.group.output);
        Map<Integer, Integer> ids = allocateIds(graph, wrapper);
        List<Node> nodes = new ArrayList<>();
        for (Node node : graph.nodes) {
            if (node.id != id) {
                nodes.add(node);
                continue;
            }
            for (Node child : wrapper.group.nodes) {
                nodes.add(restore(child, wrapper, output, ids));
            }
        }

        Map<String, Pin> ports = new HashMap<>();
        for (Pin pin : wrapper.group.exposed) {
            ports.put(pin.key(), pin);
        }
        List<Pin> exposed = new ArrayList<>();
        for (Pin pin : graph.exposed) {
            if (pin.node == id) {
                Pin target = ports.get(pin.port);
                String label = pin.name.isEmpty() || pin.name.equals(pin.port) ? target.name : pin.name;
                exposed.add(new Pin(ids.get(target.node), target.port, label));
            } else {
                exposed.add(pin);
            }
        }
        return new ModelGraph(nodes, graph.output, exposed);
    }

    // 默认名跟随端口键变化，由界面按端口翻译；玩家指定的名称独立于键。
    private static Pin redirect(Pin pin, int node, String port) {
        return new Pin(node, port, pin.name.equals(pin.port) ? port : pin.name);
    }

    private static Map<Integer, Integer> allocateIds(ModelGraph graph, Node wrapper) {
        Set<Integer> used = new HashSet<>();
        for (Node node : graph.nodes) {
            used.add(node.id);
        }
        // 先保留所有可复用的原编号，再给重号节点分配空位，避免挤占后续节点。
        Map<Integer, Integer> ids = new HashMap<>();
        ids.put(wrapper.group.output, wrapper.id);
        for (Node child : wrapper.group.nodes) {
            if (child.id != wrapper.group.output && used.add(child.id)) {
                ids.put(child.id, child.id);
            }
        }
        int next = 1;
        for (Node child : wrapper.group.nodes) {
            if (!ids.containsKey(child.id)) {
                while (used.contains(next)) {
                    next++;
                }
                ids.put(child.id, next++);
            }
        }
        return ids;
    }

    private static Node restore(Node child, Node wrapper, Node output, Map<Integer, Integer> ids) {
        Map<String, Integer> inputs = new LinkedHashMap<>();
        child.inputs.forEach((port, source) -> inputs.put(port, ids.get(source)));
        Map<String, String> values = new LinkedHashMap<>(child.values);
        for (Socket socket : child.sockets()) {
            String key = Pin.key(child.id, socket.key);
            // 组常量覆盖原连线；组连线优先，断开后仍能恢复覆盖的常量。
            if (wrapper.values.containsKey(key)) {
                inputs.remove(socket.key);
                values.put(socket.key, wrapper.values.get(key));
            }
            if (wrapper.inputs.containsKey(key)) {
                inputs.put(socket.key, wrapper.inputs.get(key));
            }
        }
        int x = wrapper.x + (child.x - output.x);
        int y = wrapper.y + (child.y - output.y);
        return new Node(ids.get(child.id), child.op, x, y, values, inputs, child.card, child.group, child.name, child.parameter);
    }
}
