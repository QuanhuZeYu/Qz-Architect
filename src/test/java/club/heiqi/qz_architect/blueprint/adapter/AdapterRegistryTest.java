package club.heiqi.qz_architect.blueprint.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import org.junit.Test;

/** 扩展点注册表的契约：索引命中、兜底顺序、重复注册 fail-fast、冻结窗口与诊断快照。 */
public class AdapterRegistryTest {

    @Test
    public void indexedAdaptersWinOverFallbackAndUnknownTypesStayUnadapted() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        registry.registerFallback("vanilla");
        registry.register(Arrays.asList("mod:a", "mod:b"), "mod-plugin");

        assertSame("索引命中优先于兜底", "mod-plugin", registry.lookup("mod:a"));
        assertSame("mod:b", "mod-plugin", registry.lookup("mod:b"));
        assertSame("未索引的 ID 落到兜底", "vanilla", registry.lookup("other:c"));
        assertNull("没有兜底时未知 ID 返回 null（调用方按未适配如实回报）",
            AdapterRegistry.<String>create("test").lookup("other:c"));
        assertNull("null 查询不抛异常", registry.lookup(null));
    }

    @Test
    public void duplicateContributorFailsFastInsteadOfSilentlyOverwriting() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        registry.register(Collections.singletonList("mod:a"), "first");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> registry.register(Collections.singletonList("mod:a"), "second"));

        assertTrue("报错必须点出两个贡献者：" + failure.getMessage(),
            failure.getMessage().contains("first") && failure.getMessage().contains("second"));
        assertSame("失败后原有贡献者不变", "first", registry.lookup("mod:a"));
    }

    @Test
    public void freezeClosesTheRegistrationWindowAndIsIdempotent() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        registry.registerFallback("vanilla");
        assertFalse(registry.isFrozen());

        registry.freeze();
        registry.freeze();

        assertTrue(registry.isFrozen());
        assertThrows(IllegalStateException.class,
            () -> registry.register(Collections.singletonList("mod:a"), "late"));
        assertThrows(IllegalStateException.class, () -> registry.registerFallback("late"));
        assertSame("冻结后既有注册仍可用", "vanilla", registry.lookup("anything"));
    }

    @Test
    public void invalidateRebuildsTheIndexAndRevisionTracksChanges() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        long before = registry.revision();
        registry.register(Collections.singletonList("mod:a"), "plugin");
        assertTrue("注册必须自增版本号", registry.revision() > before);

        registry.invalidate();
        assertSame("失效后重建仍能查到", "plugin", registry.lookup("mod:a"));
    }

    @Test
    public void describeListsEveryContributorIncludingFallback() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        registry.register(Collections.singletonList("mod:a"), "plugin");
        registry.registerFallback("vanilla");

        Map<String, String> described = registry.describe();

        assertEquals(2, described.size());
        assertEquals("plugin", described.get("mod:a"));
        assertEquals("vanilla", described.get("<fallback>"));
        assertThrows(UnsupportedOperationException.class, () -> described.put("x", "y"));
    }

    @Test
    public void registerRejectsEmptyAndNullInputs() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        assertThrows(IllegalArgumentException.class, () -> registry.register(Collections.<String>emptyList(), "a"));
        assertThrows(IllegalArgumentException.class, () -> registry.register(Collections.singletonList("mod:a"), null));
        assertThrows(IllegalArgumentException.class, () -> registry.register(Arrays.asList("mod:a", null), "a"));
        assertThrows(IllegalArgumentException.class, () -> registry.registerFallback(null));
        assertThrows(IllegalArgumentException.class, () -> AdapterRegistry.create(""));
    }
}
