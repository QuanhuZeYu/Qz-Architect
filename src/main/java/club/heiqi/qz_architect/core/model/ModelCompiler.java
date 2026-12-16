package club.heiqi.qz_architect.core.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;

/** 一份编辑会话的编译器。只求输出可达的节点，复用上一次输入未变的子图，不缓存展开后的格位。 */
public final class ModelCompiler {
    /** 按可达的实例节点计数，筛选在前，几何裁剪和覆盖在后。 */
    public static final class Evaluation {
        public final Geometry geometry;
        /** 首个可达路径的实际曲线；任一路径使用三点圆弧时，控制点数受限。 */
        public final ModelCurve path;
        public final boolean arc;
        public final int candidates, instances;

        private Evaluation(Geometry geometry, Run run) {
            this.geometry = geometry;
            this.path = run.firstPath;
            this.arc = run.arc;
            this.candidates = run.placements;
            this.instances = run.instances;
        }
    }

    public static final class Problem extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        public final int node;

        private Problem(int node, RuntimeException cause) {
            super("#" + node + " · " + (cause instanceof ArithmeticException ? "尺寸或坐标溢出" : cause.getMessage()), cause);
            this.node = node;
        }
    }

    private static final class Result {
        final Node node;
        final Map<String, Result> links;
        final Object value;
        final int cost;

        Result(Node node, Map<String, Result> links, Object value, int cost) {
            this.node = node;
            this.links = links;
            this.value = value;
            this.cost = cost;
        }

        boolean reusable(Node next, Map<String, Result> dependencies) {
            return node.op == next.op && node.card == next.card && node.values.equals(next.values)
                && links.equals(dependencies);
        }
    }

    private Map<String, Result> previous = Collections.emptyMap();
    private List<long[]> lastPath = Collections.emptyList();
    private int lastX, lastZ;
    private ModelSurface lastSurface;

    public Geometry compile(ModelGraph graph, List<long[]> path, int cornerX, int cornerZ) {
        return compile(graph, path, cornerX, cornerZ, null);
    }

    public Geometry compile(ModelGraph graph, List<long[]> path, int cornerX, int cornerZ,
        ModelSurface surface) {
        return evaluate(graph, path, cornerX, cornerZ, surface).geometry;
    }

    public synchronized Evaluation evaluate(ModelGraph graph, List<long[]> path, int cornerX, int cornerZ,
        ModelSurface surface) {
        if (graph.kind != ModelOp.Kind.GEOMETRY) throw new IllegalArgumentException("输出应为几何");
        Run run = new Run(graph.materialParameters, path, cornerX, cornerZ, surface);
        Result output = run.resolve(graph, graph.output, "", Collections.emptyMap());
        Geometry geometry = (Geometry) output.value;
        if (geometry.bounds.isEmpty()) throw new IllegalArgumentException("当前选择没有几何输出");
        previous = run.cache;
        lastPath = run.path;
        lastX = cornerX;
        lastZ = cornerZ;
        lastSurface = surface;
        return new Evaluation(geometry, run);
    }

    private final class Run {
        final Map<String, Result> cache = new HashMap<>();
        final Map<Node, Integer> parameters;
        final List<long[]> path;
        final boolean pathChanged;
        ModelCurve firstPath;
        boolean arc;
        final int cornerX, cornerZ;
        final ModelSurface surface;
        int points, placements, instances;
        long roadArea;

        Run(Map<Node, Integer> parameters, List<long[]> source, int cornerX, int cornerZ, ModelSurface surface) {
            this.parameters = parameters;
            this.surface = surface;
            this.cornerX = cornerX;
            this.cornerZ = cornerZ;
            if (source.size() > RoadFootprint.MAX_POINTS) throw new IllegalArgumentException("路径点数过多");
            path = new ArrayList<>(source.size());
            boolean changed = source.size() != lastPath.size();
            for (long[] p : source) {
                if (p.length != 3) throw new IllegalArgumentException("路径点需要三个坐标");
                if (!changed && !Arrays.equals(p, lastPath.get(path.size()))) changed = true;
                path.add(p.clone());
            }
            pathChanged = changed;
        }

        Result resolve(ModelGraph graph, int id, String prefix, Map<String, Supplier<Result>> overrides) {
            String key = prefix + id;
            Result cached = cache.get(key);
            if (cached != null) return cached;
            Node node = graph.node(id);
            Map<String, Result> links = new HashMap<>();
            if (node.group == null) {
                for (Socket socket : node.sockets()) {
                    Supplier<Result> override = overrides.get(Pin.key(node.id, socket.key));
                    Integer upstream = node.inputs.get(socket.key);
                    if (override != null) links.put(socket.key, override.get());
                    else if (upstream != null) links.put(socket.key, resolve(graph, upstream, prefix, overrides));
                }
            }
            try {
                Result result = node.group == null ? evaluate(key, node, links)
                    : resolve(node.group, node.group.output, key + "/", node.groupInputs(overrides,
                        source -> resolve(graph, source, prefix, overrides), socket -> new Result(node,
                            Collections.emptyMap(), ModelFields.literal(socket.kind, node.value(socket.key)), 1)));
                cache.put(key, result);
                return result;
            } catch (IllegalArgumentException | ArithmeticException failure) {
                throw new Problem(id, failure);
            }
        }

        private boolean changed(ModelSite.Input input) {
            if (input == null) return false;
            switch (input) {
                case PATH:
                case POINTS:
                    return pathChanged;
                case SURFACE:
                    return surface != lastSurface;
                case CORNER:
                case AXIS:
                case RADIUS:
                    return lastX != cornerX || lastZ != cornerZ;
                default:
                    throw new AssertionError(input);
            }
        }

        private ModelSurface requireSurface() {
            if (surface == null) throw new IllegalArgumentException("请在选区与路径中采样地表");
            return surface;
        }

        private Result evaluate(String key, Node node, Map<String, Result> links) {
            Result old = previous.get(key);
            boolean reuse = old != null && old.reusable(node, links) && !changed(node.op.site);
            if (node.op.storesBlock()) {
                if (node.parameter == null) throw new IllegalArgumentException("请选择方块 " + node.name);
                int slot = parameters.get(node);
                if (reuse && ((ModelFields.Constant) old.value).number == slot) return old;
                return new Result(node, links, new ModelFields.Constant(slot), 1);
            }
            int cost = 1;
            for (Result input : links.values()) cost += input.cost;
            if (cost > 4096) throw new IllegalArgumentException("单次字段运算分支过多");
            if (node.op == ModelOp.INSTANCE) {
                Result input = links.get("points");
                if (input != null) placements += ((ModelPoints) input.value).size();
                if (placements > ModelPoints.MAX_POINTS) throw new IllegalArgumentException("总实例候选数过多");
            }
            Result result = reuse ? old : new Result(node, links, new Inputs(node, links).execute(this), cost);
            if (node.op == ModelOp.PATH) {
                ModelCurve curve = (ModelCurve) result.value;
                if (firstPath == null) firstPath = curve;
                arc |= curve.isArc();
            }
            if (node.op == ModelOp.INSTANCE) instances += ((Geometry) result.value).selectedInstances();
            if (result.value instanceof ModelPoints) {
                points += ((ModelPoints) result.value).size();
                if (points > ModelPoints.MAX_POINTS * 4) throw new IllegalArgumentException("图中点集总量过大");
            }
            if (node.op == ModelOp.ROAD) {
                Bounds bounds = ((Geometry) result.value).bounds;
                roadArea += (long) bounds.sizeX() * bounds.sizeZ();
                if (roadArea > (1L << 27)) throw new IllegalArgumentException("道路截面总量过大");
            }
            return result;
        }
    }

    private static final class Inputs {
        final Node node;
        final Map<String, Object> inputs = new HashMap<>();

        Inputs(Node node, Map<String, Result> links) {
            this.node = node;
            for (Socket socket : node.sockets()) {
                Result link = links.get(socket.key);
                if (link != null) inputs.put(socket.key, link.value);
                else if (socket.initial != null) {
                    inputs.put(socket.key, ModelFields.literal(socket.kind, node.value(socket.key)));
                } else throw new IllegalArgumentException("尚未连接输入：" + socket.key);
            }
        }

        private ModelField field(String key) {
            return (ModelField) inputs.get(key);
        }

        private int integer(String key) {
            ModelField field = field(key);
            if (!(field instanceof ModelFields.Constant)) throw new IllegalArgumentException("此处需要固定数值：" + key);
            double value = ((ModelFields.Constant) field).number;
            if (Math.rint(value) != value || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("此处需要整数：" + key);
            }
            return (int) value;
        }

        private int dimension(String key) {
            int n = integer(key);
            if (n < 1 || n > RoadFootprint.MAX_SPAN) throw new IllegalArgumentException("尺寸越界：" + key);
            return n;
        }

        private Geometry source() {
            return (Geometry) inputs.get("geometry");
        }

        private ModelPoints points() {
            return (ModelPoints) inputs.get("points");
        }

        private ModelCurve path() {
            return (ModelCurve) inputs.get("path");
        }

        Object execute(Run run) {
            if (node.op == ModelOp.SURFACE) return run.requireSurface();
            if (node.op == ModelOp.INTEGER_PARAMETER) return new ModelFields.Constant(integer("value"));
            if (node.op == ModelOp.BOOLEAN_PARAMETER) return field("value");
            if (node.op.readsVariable()) return field("variable");
            if (node.kind().scalar()) {
                ModelField[] args = new ModelField[node.sockets().size()];
                int i = 0;
                for (Socket socket : node.sockets()) args[i++] = field(socket.key);
                return ModelFields.apply(node.op, args, run.cornerX, run.cornerZ);
            }
            switch (node.op) {
                case PATH:
                    return ModelCurve.route(run.path, integer("curve"), integer("closed") != 0);
                case SITE_AXIS:
                    return ModelCurve.polyline(Arrays.asList(new long[3],
                        new long[] { run.cornerX, 0, run.cornerZ }), false);
                case SITE_POINTS:
                    return ModelPoints.site(run.path);
                case DRAPE:
                    return Geometry.drape(source(), run.requireSurface());
                case REGION:
                    return region(run.cornerX, run.cornerZ);
                case LINE:
                    return ModelCurve.polyline(Arrays.asList(new long[3],
                        new long[] { integer("x"), integer("y"), integer("z") }), false);
                case SMOOTH:
                    return path().smooth(integer("steps"));
                case SAMPLE:
                    return ModelPoints.path(path(), integer("spacing"), integer("side"), integer("period"));
                case GRID:
                    return ModelPoints.grid(integer("columns"), integer("rows"), integer("step_x"), integer("step_z"));
                case RING:
                    return ModelPoints.ring(integer("radius"), integer("count"));
                case SCATTER:
                    return ModelPoints.scatter(integer("width"), integer("depth"), integer("count"), integer("seed"));
                case OFFSET_POINTS:
                    return points().offset(field("x"), field("y"), field("z"));
                case FILTER_POINTS:
                    return points().filter(field("selection"));
                case BLUEPRINT:
                    if (node.card == null) throw new IllegalArgumentException("请选择图库蓝图");
                    return Geometry.card(node.card);
                case BOX:
                    return Geometry.box(dimension("width"), dimension("height"), dimension("depth"), field("material"));
                case SPHERE:
                    return Geometry.sphere(dimension("radius"), field("material"));
                case INSTANCE:
                    return Geometry.instances(points(), source(), field("selection"), field("turns"), field("follow"));
                case TRANSFORM:
                    return Geometry.transform(source(), integer("x"), integer("y"), integer("z"), integer("turns"),
                        integer("mirror") != 0);
                case PLACE:
                    return place();
                case PAINT:
                    return Geometry.paint(source(), field("selection"), field("material"));
                case FILTER:
                    return Geometry.filter(source(), field("selection"));
                case MATCH:
                    return Geometry.select(source(), field("from"), null);
                case REPLACE:
                    int count = ModelReplacements.count(node);
                    ModelField[] from = new ModelField[count];
                    ModelField[] to = new ModelField[count];
                    for (int i = 0; i < count; i++) {
                        from[i] = field(ModelReplacements.from(i));
                        to[i] = field(ModelReplacements.to(i));
                    }
                    return Geometry.replace(source(), from, to);
                case SHELL:
                    return Geometry.shell(source());
                case SCALE:
                    return Geometry.scale(source(), dimension("x"), dimension("y"), dimension("z"));
                case JOIN:
                case INTERSECT:
                case SUBTRACT:
                    return Geometry.combine((Geometry) inputs.get("a"), (Geometry) inputs.get("b"), node.op);
                case OUTPUT:
                    return source();
                default:
                    return form();
            }
        }

        private Geometry region(int dx, int dz) {
            if (Math.abs((long) dx) >= RoadFootprint.MAX_SPAN || Math.abs((long) dz) >= RoadFootprint.MAX_SPAN) {
                throw new IllegalArgumentException("请重新选择对角");
            }
            Geometry box = Geometry.box(Math.abs(dx) + 1, dimension("height"), Math.abs(dz) + 1, field("material"));
            return Geometry.transform(box, Math.min(dx, 0), 0, Math.min(dz, 0), 0, false);
        }

        private Geometry place() {
            int anchor = integer("anchor");
            if (anchor < 0 || anchor > 4) throw new IllegalArgumentException("起角编号无效");
            Bounds bounds = source().bounds;
            int x = anchor == 0 ? -bounds.sizeX() / 2 : anchor <= 2 ? 0 : 1 - bounds.sizeX();
            int z = anchor == 0 ? -bounds.sizeZ() / 2 : anchor % 2 == 1 ? 0 : 1 - bounds.sizeZ();
            return Geometry.transform(source(), Math.subtractExact(x, bounds.minX),
                Math.subtractExact(integer("rise"), bounds.minY), Math.subtractExact(z, bounds.minZ), 0, false);
        }

        private Geometry form() {
            ModelField main = field("material");
            if (node.op == ModelOp.CYLINDER) {
                int radius = dimension("radius");
                ModelShape cylinder = ModelShape.cylinder(radius, dimension("height"), integer("shell"));
                return ModelForms.shape(cylinder, -radius, 0, -radius, main, main);
            }
            int height = dimension("thickness");
            if (node.op == ModelOp.ROAD) {
                return RoadProfile.pave(path(), integer("width"), integer("border"), height, main, field("trim"));
            }
            int pattern = integer("pattern");
            PavingPattern[] patterns = PavingPattern.values();
            if (pattern < 0 || pattern >= patterns.length) throw new IllegalArgumentException("花纹编号无效");
            ModelShape floor = ModelShape.floor(dimension("width"), dimension("depth"), height, patterns[pattern],
                dimension("scale"));
            return ModelForms.shape(floor, 0, 0, 0, main, field("trim"));
        }
    }
}
