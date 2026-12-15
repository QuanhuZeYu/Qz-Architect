package club.heiqi.qz_architect.core.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;

import club.heiqi.qz_architect.core.model.ModelOp.Kind;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;

/** 每次编辑生成新的图版本。允许端口尚未连接的草稿，禁止环和类型不一致的边。 */
public final class ModelGraph {
    public static final int MAX_NODES = 512;
    public static final int MAX_DEPTH = 64;

    /** 公开的是节点的一只输入端，名字只供显示，改名不破坏连线。 */
    public static final class Pin {
        public final int node;
        public final String port, name;

        public Pin(int node, String port, String name) {
            this.node = node;
            this.port = Objects.requireNonNull(port);
            this.name = Objects.requireNonNull(name);
        }

        public String key() {
            return key(node, port);
        }

        static String key(int node, String port) {
            return "n" + node + "_" + port;
        }
    }

    public static final class Node {
        public final int id, x, y;
        public final ModelOp op;
        public final Map<String, String> values;
        public final Map<String, Integer> inputs;
        public final ModelCard card;
        public final ModelGraph group;
        public final String name;

        public Node(int id, ModelOp op, int x, int y, Map<String, String> values, Map<String, Integer> inputs,
            ModelCard card, ModelGraph group, String name) {
            if ((op == ModelOp.GROUP) != (group != null) || card != null && op != ModelOp.BLUEPRINT) {
                throw new IllegalArgumentException("节点内容类型不匹配");
            }
            if (id < 0 || id == Integer.MAX_VALUE || Math.abs((long) x) > 1000000 || Math.abs((long) y) > 1000000) {
                throw new IllegalArgumentException("节点标识或坐标越界");
            }
            this.id = id;
            this.op = Objects.requireNonNull(op);
            this.x = x;
            this.y = y;
            this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
            this.inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
            this.card = card;
            this.group = group;
            this.name = Objects.requireNonNull(name);
            for (String key : values.keySet()) {
                if (!socket(key).kind.scalar() || values.get(key) == null) throw new IllegalArgumentException("端口值类型错误");
            }
        }

        public static Node create(int id, ModelOp op, int x, int y) {
            return new Node(id, op, x, y, Collections.emptyMap(), Collections.emptyMap(), null, null, "");
        }

        public static Node group(int id, ModelGraph graph, int x, int y, String name) {
            return new Node(id, ModelOp.GROUP, x, y, Collections.emptyMap(), Collections.emptyMap(), null, graph, name);
        }

        public List<Socket> sockets() {
            return group == null ? op.sockets : group.ports;
        }

        // 公开端口可能指向断开的节点。只在组内输出需要时求值，外层覆盖优先于组自身连线。
        <T> Map<String, Supplier<T>> groupInputs(Map<String, Supplier<T>> overrides, IntFunction<T> resolve,
            Function<Socket, T> literal) {
            Map<String, Supplier<T>> links = new HashMap<>();
            for (Socket socket : sockets()) {
                Supplier<T> override = overrides.get(Pin.key(id, socket.key));
                Integer upstream = inputs.get(socket.key);
                if (override != null) links.put(socket.key, override);
                else if (upstream != null) links.put(socket.key, () -> resolve.apply(upstream));
                else if (values.containsKey(socket.key)) links.put(socket.key, () -> literal.apply(socket));
            }
            return links;
        }

        public Kind kind() {
            return group == null ? op.kind : group.kind;
        }

        public Socket socket(String key) {
            for (Socket socket : sockets()) {
                if (socket.key.equals(key)) return socket;
            }
            throw new IllegalArgumentException("未知端口：" + id + "." + key);
        }

        public String value(String key) {
            return values.containsKey(key) ? values.get(key) : socket(key).initial;
        }

        public Node value(String key, String text) {
            Map<String, String> copy = new LinkedHashMap<>(values);
            if (text == null) copy.remove(key);
            else copy.put(key, text);
            return new Node(id, op, x, y, copy, inputs, card, group, name);
        }

        public Node link(String key, int source) {
            Map<String, Integer> copy = new LinkedHashMap<>(inputs);
            if (source < 0) copy.remove(key);
            else copy.put(key, source);
            return new Node(id, op, x, y, values, copy, card, group, name);
        }

        public Node at(int left, int top) {
            return new Node(id, op, left, top, values, inputs, card, group, name);
        }

        public Node card(ModelCard card) {
            return new Node(id, op, x, y, values, inputs, card, group, name);
        }

        public Node name(String name) {
            return new Node(id, op, x, y, values, inputs, card, group, name);
        }
    }

    public final List<Node> nodes;
    public final int output;
    public final List<Pin> exposed;
    public final Kind kind;
    private final Map<Integer, Node> index = new LinkedHashMap<>();
    private final List<Socket> ports;
    private final int total, depth;
    private final ModelSite site;

    public ModelGraph(List<Node> nodes, int output, List<Pin> exposed) {
        if (nodes.isEmpty() || nodes.size() > MAX_NODES) throw new IllegalArgumentException("节点数量越界");
        this.nodes = Collections.unmodifiableList(new ArrayList<>(nodes));
        this.output = output;
        this.exposed = Collections.unmodifiableList(new ArrayList<>(exposed));
        int size = nodes.size();
        for (Node node : nodes) {
            if (index.put(node.id, node) != null) throw new IllegalArgumentException("重复节点：" + node.id);
            if (node.group != null) size += node.group.total;
        }
        if (size > MAX_NODES) throw new IllegalArgumentException("节点组展开后超出节点上限");
        total = size;
        kind = node(output).kind();
        Map<Integer, Integer> visited = new HashMap<>();
        int longest = 0;
        for (Node node : nodes) longest = Math.max(longest, visit(node, visited, 1));
        depth = longest;
        List<Socket> sockets = new ArrayList<>();
        Set<String> unique = new HashSet<>();
        for (Pin pin : exposed) {
            if (!unique.add(pin.key())) throw new IllegalArgumentException("重复公开端口");
            Node target = node(pin.node);
            Kind type = target.socket(pin.port).kind;
            String initial = target.inputs.containsKey(pin.port) ? null : target.value(pin.port);
            sockets.add(new Socket(pin.key(), type, initial));
        }
        ports = Collections.unmodifiableList(sockets);
        EnumMap<ModelSite.Input, Node> inputs = new EnumMap<>(ModelSite.Input.class);
        collect(output, new HashSet<>(), Collections.emptyMap(), inputs);
        site = new ModelSite(inputs);
    }

    private int visit(Node target, Map<Integer, Integer> visited, int level) {
        if (level > MAX_DEPTH) throw new IllegalArgumentException("节点链路过深");
        Integer cached = visited.get(target.id);
        if (cached != null) {
            if (cached == 0) throw new IllegalArgumentException("连线会形成循环");
            return cached;
        }
        visited.put(target.id, 0);
        int upstream = 0;
        for (Map.Entry<String, Integer> edge : target.inputs.entrySet()) {
            Node source = node(edge.getValue());
            if (source.kind() != target.socket(edge.getKey()).kind) throw new IllegalArgumentException("端口类型不匹配");
            upstream = Math.max(upstream, visit(source, visited, level + 1));
        }
        int length = upstream + 1 + (target.group == null ? 0 : target.group.depth);
        if (length > MAX_DEPTH) throw new IllegalArgumentException("节点链路过深");
        visited.put(target.id, length);
        return length;
    }

    public Node node(int id) {
        Node node = index.get(id);
        if (node == null) throw new IllegalArgumentException("找不到节点：" + id);
        return node;
    }

    public ModelSite site() {
        return site;
    }

    public Node pathNode() {
        return site.firstPath;
    }

    // 按编译顺序访问输入，组实例各自去重。显式字面量也会截断组内连线。
    private Void collect(int id, Set<Integer> visited, Map<String, Supplier<Void>> overrides,
        EnumMap<ModelSite.Input, Node> inputs) {
        if (!visited.add(id)) return null;
        Node node = node(id);
        if (node.op.site != null) inputs.putIfAbsent(node.op.site, node);
        if (node.group != null) {
            Map<String, Supplier<Void>> links = node.groupInputs(overrides,
                source -> collect(source, visited, overrides, inputs), socket -> null);
            return node.group.collect(node.group.output, new HashSet<>(), links, inputs);
        }
        for (Socket socket : node.sockets()) {
            Supplier<Void> override = overrides.get(Pin.key(id, socket.key));
            Integer upstream = node.inputs.get(socket.key);
            if (override != null) override.get();
            else if (upstream != null) collect(upstream, visited, overrides, inputs);
        }
        return null;
    }

    public int nextId() {
        int next = 1;
        for (Node node : nodes) next = Math.max(next, node.id + 1);
        return next;
    }

    public ModelGraph with(Node node) {
        List<Node> copy = new ArrayList<>(nodes);
        Node old = index.get(node.id);
        if (old == null) copy.add(node);
        else copy.set(copy.indexOf(old), node);
        return new ModelGraph(copy, output, exposed);
    }

    public ModelGraph output(int root) {
        return new ModelGraph(nodes, root, exposed);
    }

    public boolean exposed(int id, String key) {
        for (Pin pin : exposed) {
            if (pin.node == id && pin.port.equals(key)) return true;
        }
        return false;
    }

    public ModelGraph toggle(Pin pin) {
        List<Pin> pins = new ArrayList<>(exposed);
        if (!pins.removeIf(p -> p.node == pin.node && p.port.equals(pin.port))) pins.add(pin);
        return new ModelGraph(nodes, output, pins);
    }

    public ModelGraph without(int id) {
        if (id == output) throw new IllegalArgumentException("请先选择其他输出");
        List<Node> copy = new ArrayList<>();
        for (Node old : nodes) {
            if (old.id == id) continue;
            Node clean = old;
            for (Map.Entry<String, Integer> edge : old.inputs.entrySet()) {
                if (edge.getValue() == id) clean = clean.link(edge.getKey(), -1);
            }
            copy.add(clean);
        }
        List<Pin> pins = new ArrayList<>(exposed);
        pins.removeIf(pin -> pin.node == id);
        return new ModelGraph(copy, output, pins);
    }
}
