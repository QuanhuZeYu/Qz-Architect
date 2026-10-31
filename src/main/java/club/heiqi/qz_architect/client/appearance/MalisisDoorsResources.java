package club.heiqi.qz_architect.client.appearance;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.IIcon;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.common.MinecraftForge;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;

/**
 * 图集重载时只注册 sprite；有界后台请求解析 CPU 模型，由客户端机会发布当前代次。
 * Forge 在独立类加载器中生成事件调用类，监听器所属类和订阅方法都必须公开。
 */
public final class MalisisDoorsResources {

    private static final MalisisDoorsResources EVENTS = new MalisisDoorsResources();
    private static final Map<String, IIcon> ICONS = new HashMap<>();
    private static Map<String, Map<String, float[]>> models = Collections.emptyMap();
    private static Map<String, String> problems = Collections.emptyMap();
    private static final AtomicReference<Completed> completed = new AtomicReference<>();
    private static final java.util.concurrent.ExecutorService loader = new java.util.concurrent.ThreadPoolExecutor(
        1,
        1,
        0,
        java.util.concurrent.TimeUnit.MILLISECONDS,
        new java.util.concurrent.ArrayBlockingQueue<>(1),
        task -> {
            Thread thread = new Thread(task, "architect-model-resources");
            thread.setDaemon(true);
            return thread;
        },
        new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    private static volatile long generation;
    private static long revision;
    private static final String[] MODEL_NAMES = { "big_door", "rustyhatch", "saloon_door" };
    private static Request pending;
    private static boolean loading;
    private static final String[] TEXTURES = { "player_sensor", "block_mixer", "block_mixer_side", "door_factory",
        "door_factory_side", "vanishing_block_wood", "vanishing_block_iron", "vanishing_block_gold",
        "vanishing_block_diamond", "rusty_hatch", "rusty_hatch_handle", "carriage_door", "medieval_door",
        "forcefield/forcefield00" };
    private static boolean installed;

    private MalisisDoorsResources() {}

    static synchronized void install() {
        if (!installed) {
            MinecraftForge.EVENT_BUS.register(EVENTS);
            installed = true;
        }
    }

    @SubscribeEvent
    public void reload(TextureStitchEvent.Pre event) {
        if (event.map.getTextureType() != 0) return;
        ICONS.clear();
        models = Collections.emptyMap();
        problems = Collections.emptyMap();
        generation++;
        revision++;
        for (String name : TEXTURES) ICONS.put(name, event.map.registerIcon("malisisdoors:" + name));
        Request latest = snapshot(
            generation,
            Minecraft.getMinecraft()
                .getResourceManager());
        synchronized (MalisisDoorsResources.class) {
            if (pending != null) pending.close();
            pending = latest;
            if (!loading) {
                loading = true;
                loader.execute(MalisisDoorsResources::loadPending);
            }
        }
    }

    /** 已完成资源通过单槽回执交回客户端；过期代次在解析中止并释放输入流。 */
    public static boolean publish() {
        Completed value = completed.getAndSet(null);
        if (value == null || value.generation != generation) return false;
        models = value.models;
        problems = value.problems;
        revision++;
        return true;
    }

    public static long revision() {
        return revision;
    }

    /** 宿主回调只固定资源句柄；后台不再访问会被下一轮 reload 修改的资源管理器。 */
    private static Request snapshot(long generation, IResourceManager manager) {
        Map<String, InputStream> inputs = new LinkedHashMap<>();
        Map<String, String> failures = new LinkedHashMap<>();
        try {
            for (String name : MODEL_NAMES) {
                String path = "malisisdoors:models/" + name + ".obj";
                try {
                    inputs.put(
                        path,
                        manager.getResource(new ResourceLocation(path))
                            .getInputStream());
                } catch (IOException missing) {
                    failures.put(path, "外观模型资源不可用：" + path + " · " + missing.getMessage());
                }
            }
            return new Request(generation, inputs, failures);
        } catch (RuntimeException | Error failure) {
            new Request(generation, inputs, failures).close();
            throw failure;
        }
    }

    private static void loadPending() {
        while (true) {
            Request request;
            synchronized (MalisisDoorsResources.class) {
                request = pending;
                pending = null;
                if (request == null) {
                    loading = false;
                    return;
                }
            }
            Map<String, Map<String, float[]>> values = new LinkedHashMap<>();
            Map<String, String> failures = new LinkedHashMap<>(request.failures);
            BooleanSupplier active = () -> generation == request.generation;
            try {
                for (String name : MODEL_NAMES) {
                    if (!active.getAsBoolean()) throw new CancellationException();
                    String path = "malisisdoors:models/" + name + ".obj";
                    InputStream input = request.inputs.remove(path);
                    if (input == null) continue;
                    try (InputStream reading = input) {
                        values.put(path, Collections.unmodifiableMap(read(input, active)));
                    } catch (IOException | IllegalArgumentException error) {
                        failures.put(path, "外观模型资源不可用：" + path + " · " + error.getMessage());
                        org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                            .warn("MalisisDoors 外观资源无法解释：" + path, error);
                    }
                }
                if (active.getAsBoolean()) completed.set(new Completed(request.generation, values, failures));
            } catch (CancellationException superseded) {/* 新资源代次替换旧请求，输入流由所属 try 关闭。 */} catch (RuntimeException
                | Error failure) {
                if (active.getAsBoolean()) {
                    for (String name : MODEL_NAMES) failures.put(
                        "malisisdoors:models/" + name + ".obj",
                        "外观资源后台准备失败：" + failure.getClass()
                            .getSimpleName());
                    completed.set(new Completed(request.generation, Collections.emptyMap(), failures));
                }
                synchronized (MalisisDoorsResources.class) {
                    loading = pending != null;
                    if (loading) loader.execute(MalisisDoorsResources::loadPending);
                }
                throw new IllegalStateException("后台外观资源准备失败 generation=" + request.generation, failure);
            } finally {
                request.close();
            }
        }
    }

    private static final class Request {

        final long generation;
        final Map<String, InputStream> inputs;
        final Map<String, String> failures;

        Request(long generation, Map<String, InputStream> inputs, Map<String, String> failures) {
            this.generation = generation;
            this.inputs = inputs;
            this.failures = failures;
        }

        void close() {
            for (Map.Entry<String, InputStream> input : inputs.entrySet()) try {
                input.getValue()
                    .close();
            } catch (IOException failure) {
                org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                    .error("关闭外观资源失败：" + input.getKey(), failure);
            }
            inputs.clear();
        }
    }

    private static final class Completed {

        final long generation;
        final Map<String, Map<String, float[]>> models;
        final Map<String, String> problems;

        Completed(long generation, Map<String, Map<String, float[]>> models, Map<String, String> problems) {
            this.generation = generation;
            this.models = Collections.unmodifiableMap(models);
            this.problems = Collections.unmodifiableMap(problems);
        }
    }

    static IIcon icon(String name) {
        String key = name.startsWith("malisisdoors:") ? name.substring("malisisdoors:".length()) : name;
        if ("forcefield".equals(key)) key = "forcefield/forcefield00";
        IIcon icon = ICONS.get(key);
        if (icon == null) throw new MalisisDoorsModelContext.ModelUnavailable();
        return icon;
    }

    static AppearanceMesh obj(String resource, String group, IIcon icon) {
        Map<String, float[]> model = models.get(resource);
        float[] vertices = model == null ? null : model.get(group.toLowerCase(Locale.ROOT));
        if (vertices == null || icon == null) throw new MalisisDoorsModelContext.ModelUnavailable(
            problems.getOrDefault(
                resource,
                model == null ? "外观模型资源正在后台准备：" + resource : "外观模型缺少组：" + resource + "#" + group));
        AppearanceMesh.Builder output = AppearanceMesh.builder();
        for (int index = 0; index < vertices.length; index += 5) {
            output.vertex(
                vertices[index],
                vertices[index + 1],
                vertices[index + 2],
                icon.getInterpolatedU(vertices[index + 3] * 16),
                icon.getInterpolatedV(vertices[index + 4] * 16),
                1,
                1,
                1,
                1);
        }
        return output.build();
    }

    private static Map<String, float[]> read(InputStream input, BooleanSupplier active) throws IOException {
        List<float[]> positions = new ArrayList<>(), texture = new ArrayList<>();
        Map<String, List<float[]>> groups = new LinkedHashMap<>();
        String group = "default";
        int total = 0, vertexCount = 0;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                if (!active.getAsBoolean()) throw new CancellationException();
                total = Math.addExact(total, line.length());
                if (total > 8 * 1024 * 1024) throw new IOException("OBJ 资源超过单模型内存预算");
                String text = line.trim();
                if (text.isEmpty() || text.startsWith("#")) continue;
                String[] words = text.split("\\s+");
                switch (words[0]) {
                    case "v":
                        positions.add(vector(words, 3));
                        break;
                    case "vt":
                        texture.add(vector(words, 2));
                        break;
                    case "o":
                    case "g":
                        if (words.length < 2) throw new IOException("OBJ 组名缺失");
                        group = words[1].split("_", 2)[0].toLowerCase(Locale.ROOT);
                        break;
                    case "f": {
                        if (words.length < 4 || words.length > 129) throw new IOException("OBJ 面顶点数超出可解释范围");
                        List<float[]> faces = groups.computeIfAbsent(group, key -> new ArrayList<>());
                        float[][] polygon = new float[words.length - 1][];
                        for (int index = 1; index < words.length; index++) {
                            String[] reference = words[index].split("/", -1);
                            float[] point = positions.get(index(reference[0], positions.size()));
                            float[] uv = reference.length > 1 && !reference[1].isEmpty()
                                ? texture.get(index(reference[1], texture.size()))
                                : new float[] { 0, 0 };
                            polygon[index - 1] = new float[] { point[0], point[1], point[2], uv[0], 1 - uv[1] };
                        }
                        if (polygon.length == 4) {
                            for (float[] vertex : polygon) faces.add(vertex);
                            vertexCount += 4;
                        } else {
                            // 自有 backend 消费四边形；耳切保持简单凹面的形状，三角形重复末点。
                            List<float[]> triangles = triangles(polygon, active);
                            faces.addAll(triangles);
                            vertexCount += triangles.size();
                        }
                        if (vertexCount > 262144) throw new IOException("OBJ 顶点超过单模型内存预算");
                        break;
                    }
                    default:
                        break;
                }
            }
        } catch (IndexOutOfBoundsException | NumberFormatException error) {
            throw new IOException("OBJ 顶点引用无效", error);
        }
        Map<String, float[]> result = new HashMap<>();
        for (Map.Entry<String, List<float[]>> entry : groups.entrySet()) {
            float[] values = new float[Math.multiplyExact(
                entry.getValue()
                    .size(),
                5)];
            int cursor = 0;
            for (float[] vertex : entry.getValue()) for (float component : vertex) values[cursor++] = component;
            result.put(entry.getKey(), values);
        }
        return result;
    }

    private static List<float[]> triangles(float[][] polygon, BooleanSupplier active) throws IOException {
        double[] normal = new double[3];
        for (int i = 0; i < polygon.length; i++) {
            float[] a = polygon[i], b = polygon[(i + 1) % polygon.length];
            normal[0] += (a[1] - b[1]) * (a[2] + b[2]);
            normal[1] += (a[2] - b[2]) * (a[0] + b[0]);
            normal[2] += (a[0] - b[0]) * (a[1] + b[1]);
        }
        int drop = Math.abs(normal[0]) > Math.abs(normal[1]) ? 0 : 1;
        if (Math.abs(normal[2]) > Math.abs(normal[drop])) drop = 2;
        int u = (drop + 1) % 3, v = (drop + 2) % 3;
        double sign = Math.signum(normal[drop]);
        if (sign == 0) throw new IOException("OBJ 多边形没有可解释的平面");
        List<Integer> ring = new ArrayList<>();
        for (int i = 0; i < polygon.length; i++) ring.add(i);
        List<float[]> result = new ArrayList<>();
        while (ring.size() > 3) {
            if (!active.getAsBoolean()) throw new CancellationException();
            boolean clipped = false;
            for (int i = 0; i < ring.size(); i++) {
                int a = ring.get((i + ring.size() - 1) % ring.size()), b = ring.get(i),
                    c = ring.get((i + 1) % ring.size());
                if (sign * cross(polygon[a], polygon[b], polygon[c], u, v) <= 0) continue;
                boolean contains = false;
                for (int p : ring) if (p != a && p != b
                    && p != c
                    && sign * cross(polygon[a], polygon[b], polygon[p], u, v) >= 0
                    && sign * cross(polygon[b], polygon[c], polygon[p], u, v) >= 0
                    && sign * cross(polygon[c], polygon[a], polygon[p], u, v) >= 0) {
                        contains = true;
                        break;
                    }
                if (contains) continue;
                result.add(polygon[a]);
                result.add(polygon[b]);
                result.add(polygon[c]);
                result.add(polygon[c]);
                ring.remove(i);
                clipped = true;
                break;
            }
            if (!clipped) throw new IOException("OBJ 多边形自交或退化，无法解释");
        }
        result.add(polygon[ring.get(0)]);
        result.add(polygon[ring.get(1)]);
        result.add(polygon[ring.get(2)]);
        result.add(polygon[ring.get(2)]);
        return result;
    }

    private static double cross(float[] a, float[] b, float[] c, int u, int v) {
        return ((double) b[u] - a[u]) * ((double) c[v] - a[v]) - ((double) b[v] - a[v]) * ((double) c[u] - a[u]);
    }

    private static int index(String reference, int size) {
        int value = Integer.parseInt(reference);
        int result = value > 0 ? value - 1 : size + value;
        if (value == 0 || result < 0 || result >= size) throw new IllegalArgumentException("OBJ 引用越界");
        return result;
    }

    private static float[] vector(String[] words, int size) throws IOException {
        if (words.length <= size) throw new IOException("OBJ 向量缺少分量");
        float[] value = new float[size];
        for (int index = 0; index < size; index++) {
            value[index] = Float.parseFloat(words[index + 1]);
            if (!Float.isFinite(value[index])) throw new IOException("OBJ 向量含非有限数值");
        }
        return value;
    }
}
