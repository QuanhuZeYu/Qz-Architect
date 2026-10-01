package club.heiqi.qz_architect.integration.minecraft;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;

/** 测试隔离进程级规则装配；反射只在测试源使用，不给生产新增重置入口。 */
public final class ContentRulesTestSupport implements AutoCloseable {
    private final List<Runnable> restore = new ArrayList<Runnable>();
    public ContentRulesTestSupport() throws Exception {
        ContributionRegistry isolated = null;
        for (Field field : MinecraftContributions.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            if (field.getType() == ContributionRegistry.class) { isolated = (ContributionRegistry) field.get(null); snapshot(isolated, true); }
            else if (!Modifier.isFinal(field.getModifiers())) {
                Object previous = field.get(null);
                restore.add(() -> set(field, null, previous));
                reset(field, null);
            }
        }
        HostContentContributor.register(isolated);
        Field installed = MinecraftContributions.class.getDeclaredField("installed");
        installed.setAccessible(true);
        installed.setBoolean(null, true);
    }
    private void snapshot(Object object, boolean clear) throws Exception {
        for (Field field : object.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            Object value = field.get(object);
            if (value instanceof AdapterRegistry) { snapshot(value, clear); continue; }
            if (value instanceof Map) {
                Map live = (Map) value;
                Map copy = new LinkedHashMap(live);
                restore.add(() -> { live.clear(); live.putAll(copy); });
                if (clear) live.clear();
            } else if (value instanceof List) {
                List live = (List) value;
                List copy = new ArrayList(live);
                restore.add(() -> { live.clear(); live.addAll(copy); });
                if (clear) live.clear();
            } else if (!Modifier.isFinal(field.getModifiers())) {
                restore.add(() -> set(field, object, value));
                if (clear) reset(field, object);
            }
        }
    }
    public void publish() { MinecraftContributions.freeze(); }
    @Override public void close() {
        for (int i = restore.size() - 1; i >= 0; i--) restore.get(i).run();
    }
    private static void reset(Field field, Object owner) throws IllegalAccessException {
        if (field.getType() == boolean.class) field.setBoolean(owner, false);
        else if (field.getType() == int.class) field.setInt(owner, 0);
        else if (field.getType() == long.class) field.setLong(owner, 0L);
        else field.set(owner, null);
    }
    private static void set(Field field, Object owner, Object value) {
        try { field.set(owner, value); } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }
    public static MinecraftContentRules rules() {
        ContributionRegistry registry = new ContributionRegistry();
        HostContentContributor.register(registry);
        registry.freeze();
        return new MinecraftContentRules(registry.snapshot());
    }
    private ContentRulesTestSupport(boolean unused) {}
}
