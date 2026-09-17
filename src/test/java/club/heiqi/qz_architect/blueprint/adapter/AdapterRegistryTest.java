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

    /**
     * 回归防线：同一个内容 ID 必须能被<b>更高优先级</b>的插件显式接管。
     *
     * <p>这条挡住的是一类需求：整合包要给某个<b>已被内置实现占用的原版方块</b>换行为。若"同 ID 即冲突"，
     * 这条通道就只对内置实现没碰过的 ID 开放——正是用户裁定"原版的也做成插件、尽可能多的动态化"要避免的。</p>
     */
    @Test
    public void higherPriorityExplicitlyOverridesTheSameContentId() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        registry.register(Collections.singletonList("minecraft:chest"), "builtin");
        registry.register(Collections.singletonList("minecraft:chest"), "plugin", 100);

        assertSame("高优先级必须接管", "plugin", registry.lookup("minecraft:chest"));
        assertTrue("诊断快照要同时看得见被覆盖者与其优先级：" + registry.describe(),
            registry.describe().get("minecraft:chest").contains("builtin"));
        assertTrue("也要看得见接管者：", registry.describe().get("minecraft:chest").contains("plugin"));
    }

    /** 同 ID 同优先级仍然 fail-fast：静默覆盖在同一整合包里表现为"时好时坏"。 */
    @Test
    public void samePriorityOnTheSameIdStillFailsFast() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        registry.register(Collections.singletonList("mod:a"), "first", 5);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> registry.register(Collections.singletonList("mod:a"), "second", 5));

        assertTrue(failure.getMessage().contains("first") && failure.getMessage().contains("second"));
        assertSame("冲突后原贡献者不变", "first", registry.lookup("mod:a"));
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
        assertTrue("诊断快照带优先级：" + described.get("mod:a"),
            described.get("mod:a").startsWith("plugin (priority 0)"));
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
