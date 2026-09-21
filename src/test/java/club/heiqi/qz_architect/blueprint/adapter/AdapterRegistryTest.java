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

    /** 内容映射相同可跨重启命中；注册次数不能充当签名，优先级、顺序和配置变化则必须失效。 */
    @Test
    public void semanticFingerprintTracksRulesAndMappingsRatherThanRegistrationCounts() {
        SignedRule first = new SignedRule("rule-a:v1:price=2");
        SignedRule second = new SignedRule("rule-b:v1:price=3");
        AdapterRegistry<SignedRule> one = AdapterRegistry.create("cost");
        AdapterRegistry<SignedRule> restarted = AdapterRegistry.create("cost");
        one.register(Arrays.asList("mod:a", "mod:b"), first, 2);
        restarted.register(Collections.singletonList("mod:b"), first, 2);
        restarted.register(Collections.singletonList("mod:a"), first, 2);
        assertTrue(one.revision() != restarted.revision());
        String original = one.semanticFingerprint();
        assertEquals(original, restarted.semanticFingerprint());
        int queries = first.signatureQueries;
        assertEquals(original, one.semanticFingerprint());
        assertEquals("暖查询不得重复读取贡献者签名", queries, first.signatureQueries);
        first.signature = "rule-a:v1:price=7";
        long before = one.revision();
        one.invalidate();
        assertTrue(one.revision() > before);
        assertFalse(original.equals(one.semanticFingerprint()));
        one.register(Collections.singletonList("mod:a"), second, 3);
        assertSame(second, one.lookup("mod:a"));
        assertFalse(restarted.semanticFingerprint().equals(one.semanticFingerprint()));

        AdapterRegistry<SignedRule> forward = AdapterRegistry.create("fallback");
        AdapterRegistry<SignedRule> reverse = AdapterRegistry.create("fallback");
        forward.registerFallback(first);
        forward.registerFallback(second);
        reverse.registerFallback(second);
        reverse.registerFallback(first);
        assertFalse(forward.semanticFingerprint().equals(reverse.semanticFingerprint()));
        AdapterRegistry<SignedRule> priority = AdapterRegistry.create("cost");
        priority.register(Arrays.asList("mod:a", "mod:b"), first, 3);
        restarted.invalidate();
        assertFalse(priority.semanticFingerprint().equals(restarted.semanticFingerprint()));
    }

    /** 同名、同类甚至可查询的插件也不能在没有显式语义签名时伪造跨会话证明。 */
    @Test
    public void unsignedContributorsNeverProduceAStableFingerprint() {
        AdapterRegistry<Object> registry = AdapterRegistry.create("state");
        assertTrue(registry.semanticFingerprint() != null);
        registry.register(Collections.singletonList("mod:a"), new Object());
        assertNull(registry.semanticFingerprint());
        registry.invalidate();
        assertNull(registry.semanticFingerprint());
        AdapterRegistry<SignedRule> fallback = AdapterRegistry.create("state");
        fallback.registerFallback(new SignedRule(null));
        assertNull(fallback.semanticFingerprint());
    }

    private static final class SignedRule implements BudgetSemanticContributor {
        private String signature;
        private int signatureQueries;

        private SignedRule(String signature) {
            this.signature = signature;
        }

        @Override
        public String budgetSemanticSignature() {
            signatureQueries++;
            return signature;
        }
    }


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

        long afterRegister = registry.revision();
        registry.invalidate();
        assertTrue("失效同样推进版本号（javadoc 承诺；此前只清索引不推进）",
            registry.revision() > afterRegister);
        assertSame("失效后重建仍能查到", "plugin", registry.lookup("mod:a"));
    }

    /**
     * 回归防线：多 ID 注册中途冲突时<b>不能留下半注册条目</b>。
     *
     * <p>曾经的形态：边校验边写，第 N 个 ID 冲突抛异常后，前 N-1 个已写进 {@code byType}，但
     * {@code index = null} 那行在循环之后、被异常跳过——于是这些条目"describe 看得见、lookup 看不见"
     * （索引仍是旧快照），表现为"注册了却没生效"。这正是本类要消灭的"时好时坏"换了个触发路径
     * （第三方用容错循环一次注册多个 ID 时）。</p>
     */
    @Test
    public void failedMultiIdRegistrationLeavesNoHalfRegisteredEntries() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        registry.register(Collections.singletonList("mod:existing"), "first");
        // 先构建一次索引，让"索引是旧快照"这条路径真的可达
        assertSame("first", registry.lookup("mod:existing"));

        assertThrows(IllegalStateException.class,
            () -> registry.register(Arrays.asList("mod:fresh", "mod:existing"), "mixed"));

        assertNull("冲突后新 ID 不得留下任何痕迹（半注册）", registry.lookup("mod:fresh"));
        assertFalse("诊断快照同样不该出现它：" + registry.describe(),
            registry.describe().containsKey("mod:fresh"));
        assertSame("既有贡献者不受影响", "first", registry.lookup("mod:existing"));
    }

    /** 同一次注册里重复列同一个 ID：批内自冲突，必须是清晰的入参错误而不是"已有同优先级贡献者"。 */
    @Test
    public void duplicateTypeWithinOneRegistrationIsRejected() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> registry.register(Arrays.asList("mod:a", "mod:a"), "plugin"));

        assertTrue("报错要说清是批内重复：" + failure.getMessage(),
            failure.getMessage().contains("listed twice"));
        assertNull("被拒的注册不得留下任何条目", registry.lookup("mod:a"));
    }

    @Test
    public void nullAcceptedTypesIsRejectedAsIllegalArgument() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        assertThrows("null 列表必须是 IllegalArgumentException（此前抛 NPE）",
            IllegalArgumentException.class, () -> registry.register(null, "plugin"));
    }

    /**
     * 多条兜底：{@code lookup} 只用<b>第一个</b>，而诊断快照要把<b>全部</b>按序列出。
     *
     * <p>曾经 {@code describe()} 用 {@code put("<fallback>", ...)} 逐条覆盖，结果只留下最后一条
     * ——排查者盯着一个根本不会被使用的对象。需要"第一个兜底拒绝后继续问下一个"的调用方应改用
     * {@link AdapterRegistry#fallbacks()}。</p>
     */
    @Test
    public void multipleFallbacksAreAllListedAndOnlyTheFirstIsUsed() {
        AdapterRegistry<String> registry = AdapterRegistry.create("test");
        registry.registerFallback("first-fallback");
        registry.registerFallback("second-fallback");

        assertSame("lookup 只用第一个兜底", "first-fallback", registry.lookup("mod:unknown"));
        assertEquals("fallbacks() 给出全序表", Arrays.asList("first-fallback", "second-fallback"),
            registry.fallbacks());
        String described = registry.describe().get("<fallback>");
        assertTrue("诊断快照必须同时看得见两个兜底：" + described,
            described.contains("first-fallback") && described.contains("second-fallback"));
        assertTrue("顺序要能看出谁是生效的那个：" + described,
            described.indexOf("first-fallback") < described.indexOf("second-fallback"));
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
        assertEquals("兜底也要带优先级（与索引项同一列法）", "vanilla (priority 0)", described.get("<fallback>"));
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
