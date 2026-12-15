package club.heiqi.qz_architect.core.model;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintKind;
import club.heiqi.qz_architect.storage.binary.ValueCodec;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 可重新求值的蓝图源。只记锚点相对坐标、材料语义与图库内容身份，不含宿主对象和本机路径。 */
public final class ModelRecipe {
    // 旧版仅有路径时默认现场绘制。沿用正文布局，只为非默认模式写显式标识。
    private static final int MAGIC = 0x515a4701;
    private static final int FIXED_PATH_MAGIC = 0x515a4702;
    private static final int DYNAMIC_MAGIC = 0x515a4703;
    private static final int MAX_SLOTS = 256;
    private static final int MAX_MATERIAL_BYTES = 1024 * 1024;

    public static final class Material {
        public final String identity;
        public final SemanticValue state;

        private Material(String identity, SemanticValue state) {
            this.identity = identity;
            this.state = state;
        }
    }

    public final ModelGraph graph;
    public final boolean dynamic;
    public final int cornerX, cornerZ;
    public final ModelSurface surface;
    public final List<Material> materials;
    private final List<long[]> path;

    public ModelRecipe(ModelGraph graph, List<long[]> path, int cornerX, int cornerZ, ModelSurface surface,
        Interpretation[] palette) {
        this(graph, path, cornerX, cornerZ, surface, palette, graph.site().path);
    }

    public ModelRecipe(ModelGraph graph, List<long[]> path, int cornerX, int cornerZ, ModelSurface surface,
        Interpretation[] palette, boolean dynamic) {
        this(graph, path, cornerX, cornerZ, surface, bindings(palette), dynamic);
    }

    private ModelRecipe(ModelGraph graph, List<long[]> path, int cornerX, int cornerZ, ModelSurface surface,
        List<Material> materials, boolean dynamic) {
        this.graph = Objects.requireNonNull(graph);
        this.dynamic = dynamic && graph.site().supported();
        this.cornerX = cornerX;
        this.cornerZ = cornerZ;
        this.surface = surface;
        this.materials = Collections.unmodifiableList(materials);
        if (path.size() > RoadFootprint.MAX_POINTS) throw new IllegalArgumentException("路径点数过多");
        this.path = new ArrayList<>(path.size());
        for (long[] point : path) {
            if (point.length != 3) throw new IllegalArgumentException("路径点需要三个坐标");
            this.path.add(point.clone());
        }
    }

    private static List<Material> bindings(Interpretation[] palette) {
        if (palette.length > MAX_SLOTS) throw new IllegalArgumentException("材料槽过多");
        List<Material> result = new ArrayList<>(palette.length);
        for (Interpretation value : palette) {
            result.add(value == null ? null : new Material(value.identity, value.localState));
        }
        return result;
    }

    public List<long[]> pathAt(long[] origin) {
        List<long[]> points = new ArrayList<>(path.size());
        for (long[] point : path) {
            points.add(new long[] { Math.addExact(point[0], origin[0]), Math.addExact(point[1], origin[1]),
                Math.addExact(point[2], origin[2]) });
        }
        return Collections.unmodifiableList(points);
    }

    public boolean pathBased() {
        ModelSite site = graph.site();
        return site.path || site.axis || site.points;
    }

    /** 仅供卡头尚未区分路径的旧源图回退。 */
    public static boolean pathBased(PngCardReader card) throws IOException {
        byte[] bytes = card.model();
        return bytes != null && decode(bytes).pathBased();
    }

    public static ModelRecipe open(Path file, BlueprintIdentity expected, BooleanSupplier active) throws IOException {
        try (PngCardReader card = PngCardReader.openStreaming(file, active)) {
            if (!expected.equals(card.identity())) throw new IOException("蓝图已变化，请刷新蓝图库");
            if (!BlueprintKind.editable(card.world())) throw new IOException("此蓝图没有几何节点源图");
            byte[] bytes = card.model();
            if (bytes == null) throw new IOException("几何节点蓝图缺少源图");
            return decode(bytes);
        }
    }

    byte[] encode() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        int magic = MAGIC;
        if (dynamic != graph.site().path) magic = dynamic ? DYNAMIC_MAGIC : FIXED_PATH_MAGIC;
        out.writeInt(magic);
        new ModelArchiveGraph().write(out, graph);
        if (out.size() > ModelArchiveGraph.MAX_BYTES) throw new IOException("节点图超过大小限制");
        out.writeInt(cornerX);
        out.writeInt(cornerZ);
        out.writeInt(path.size());
        for (long[] point : path) {
            for (long coordinate : point) out.writeInt(Math.toIntExact(coordinate));
        }
        out.writeBoolean(surface != null);
        if (surface != null) surface.write(out);
        out.writeInt(materials.size());
        int start = out.size();
        long retained = 0;
        for (Material material : materials) {
            out.writeBoolean(material != null);
            if (material == null) continue;
            retained += material.state.memoryBytes();
            if (retained > MAX_MATERIAL_BYTES) throw new IOException("材料状态过大");
            ModelArchiveGraph.text(out, material.identity);
            ValueCodec.write(out, material.state);
            if (out.size() - start > MAX_MATERIAL_BYTES) throw new IOException("材料表过大");
        }
        return bytes.toByteArray();
    }

    private static ModelRecipe decode(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        try {
            int magic = in.readInt();
            if (magic != MAGIC && magic != FIXED_PATH_MAGIC && magic != DYNAMIC_MAGIC) {
                throw new IOException("未知的节点源图版本");
            }
            ModelGraph graph = new ModelArchiveGraph().read(in, 1);
            if (bytes.length - in.available() > ModelArchiveGraph.MAX_BYTES) throw new IOException("节点图过大");
            int dx = in.readInt();
            int dz = in.readInt();
            int count = in.readInt();
            if (count < 0 || count > RoadFootprint.MAX_POINTS) throw new IOException("路径点数越界");
            List<long[]> path = new ArrayList<>(count);
            for (int i = 0; i < count; i++) path.add(new long[] { in.readInt(), in.readInt(), in.readInt() });
            ModelSurface surface = in.readBoolean() ? ModelSurface.read(in) : null;
            List<Material> palette = readMaterials(in);
            if (in.available() != 0) throw new IOException("节点源图含多余数据");
            boolean dynamic = magic == DYNAMIC_MAGIC || magic == MAGIC && graph.site().path;
            return new ModelRecipe(graph, path, dx, dz, surface, palette, dynamic);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new IOException("节点源图无效：" + invalid.getMessage(), invalid);
        }
    }

    private static List<Material> readMaterials(DataInputStream in) throws IOException {
        int slots = in.readInt();
        if (slots < 0 || slots > MAX_SLOTS || in.available() > MAX_MATERIAL_BYTES) {
            throw new IOException("材料表大小无效");
        }
        long retained = 0;
        List<Material> palette = new ArrayList<>(slots);
        for (int i = 0; i < slots; i++) {
            if (!in.readBoolean()) {
                palette.add(null);
                continue;
            }
            String identity = ModelArchiveGraph.text(in);
            in.mark(in.available());
            retained += ValueCodec.scanMemory(in).retainedBytes;
            if (retained > MAX_MATERIAL_BYTES) throw new IOException("材料状态过大");
            in.reset();
            palette.add(new Material(identity, ValueCodec.read(in)));
        }
        return palette;
    }
}
