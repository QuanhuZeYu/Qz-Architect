package club.heiqi.qz_architect.blueprint.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import java.util.Collections;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/** 覆盖规则更新、所有权歧义与旧快照稳定性；不依赖 Minecraft 注册表。 */
public class ContributionRegistryTest {
    private interface Value { int read(); }
    private static final Capability<Value> CAPABILITY = new Capability<Value>(ContentId.parse("test:value"), Value.class);
    private static final ContentId CONTENT = ContentId.parse("test:content");
    private static final ContentId FORMAT = ContentId.parse("test:format");

    @Test
    public void updatesFreezeConfigurationAndFailedBindingRetainsPublishedRules() {
        ContributionRegistry registry = new ContributionRegistry();
        int[] config = { 1 };
        ContentId id = ContentId.parse("test:provider");
        registry.register(id, CAPABILITY, () -> {
            int frozen = config[0];
            if (frozen < 0) throw new IllegalArgumentException("Invalid configuration");
            return bound(id, 0, 0, 1, false, frozen);
        });
        registry.freeze();
        RuleSnapshot old = registry.snapshot();
        config[0] = 2;
        registry.invalidate();
        RuleSnapshot current = registry.snapshot();
        assertEquals(1, old.select(CAPABILITY, CONTENT, schema(0)).implementation().read());
        assertEquals(2, current.select(CAPABILITY, CONTENT, schema(0)).implementation().read());
        assertNotEquals(old.semanticFingerprint(), current.semanticFingerprint());
        config[0] = -1;
        assertThrows(IllegalArgumentException.class, registry::invalidate);
        assertSame(current, registry.snapshot());
        assertThrows(IllegalStateException.class, () -> registry.register(ContentId.parse("test:late"), CAPABILITY,
            () -> bound(ContentId.parse("test:late"), 0, 0, 0, false, 0)));
    }

    @Test
    public void schemaIntervalsSelectDeterministicallyAndRejectHighestPriorityAmbiguity() {
        ContributionRegistry registry = new ContributionRegistry();
        register(registry, "first", 0, 0, 1, false, 10);
        register(registry, "second", 0, 2, 3, false, 20);
        registry.freeze();
        assertEquals(10, registry.snapshot().select(CAPABILITY, CONTENT, schema(1)).implementation().read());
        assertEquals(20, registry.snapshot().select(CAPABILITY, CONTENT, schema(2)).implementation().read());
        assertEquals(RuleSnapshot.SelectionKind.UNSUPPORTED_SCHEMA,
            registry.snapshot().select(CAPABILITY, CONTENT, schema(4)).kind());

        ContributionRegistry ambiguous = new ContributionRegistry();
        register(ambiguous, "first", 0, 0, 2, false, 10);
        register(ambiguous, "second", 0, 2, 3, false, 20);
        assertThrows(IllegalStateException.class, ambiguous::freeze);
        register(ambiguous, "override", 1, 2, 2, false, 30);
        ambiguous.freeze();
        assertEquals(30, ambiguous.snapshot().select(CAPABILITY, CONTENT, schema(2)).implementation().read());
    }

    @Test
    public void fallbackAmbiguityIsReportedAndIndexedClaimsDoNotFallThrough() {
        ContributionRegistry registry = new ContributionRegistry();
        register(registry, "first", 0, 0, 1, true, 10);
        register(registry, "second", 0, 0, 1, true, 20);
        register(registry, "explicit", 0, 2, 2, false, 30);
        registry.freeze();
        assertEquals(RuleSnapshot.SelectionKind.UNSUPPORTED_SCHEMA,
            registry.snapshot().select(CAPABILITY, CONTENT, schema(0)).kind());
        assertThrows(IllegalStateException.class,
            () -> registry.snapshot().select(CAPABILITY, ContentId.parse("test:other"), schema(0)));
    }

    private interface Outcome { ConversionResult<String> read(); }
    @Test public void rejectionKeepsOwnershipAndCapabilitiesBindTheirOwnClosures() {
        Capability<Outcome> outcome = new Capability<>(ContentId.parse("test:outcome"), Outcome.class);
        ContributionRegistry registry = new ContributionRegistry();
        ContentId owner = ContentId.parse("test:owner");
        int[] config = { 4 };
        registry.register(owner, java.util.Arrays.<Capability<?>>asList(CAPABILITY, outcome), () -> {
            int frozen = config[0];
            BoundContribution<Outcome> refusal = new BoundContribution<>(new ContributionDescriptor<>(owner, outcome,
                ContentSelection.indexed(Collections.singletonList(CONTENT)), SchemaRange.exactly(schema(0)), 0,
                "refusal=" + frozen, ContributionDescriptor.ExecutionDomain.OWNER_THREAD),
                () -> ConversionResult.unsupported("不能恢复该现场"));
            return java.util.Arrays.asList(bound(owner, 0, 0, 0, false, frozen), refusal);
        });
        ContentId fallback = ContentId.parse("test:fallback");
        registry.register(fallback, outcome, () -> new BoundContribution<>(new ContributionDescriptor<>(fallback, outcome,
            ContentSelection.fallback("all", ignored -> true), SchemaRange.exactly(schema(0)), -1, "fallback",
            ContributionDescriptor.ExecutionDomain.OWNER_THREAD), () -> {
                throw new AssertionError("明确拒绝不得触发兜底");
            }));
        registry.freeze();
        RuleSnapshot old = registry.snapshot();
        assertEquals(ConversionResult.Kind.UNSUPPORTED, old.select(outcome, CONTENT, schema(0)).implementation().read().kind());
        config[0] = 9;
        registry.invalidate();
        assertEquals(4, old.select(CAPABILITY, CONTENT, schema(0)).implementation().read());
        assertEquals(9, registry.snapshot().select(CAPABILITY, CONTENT, schema(0)).implementation().read());
        assertEquals(ConversionResult.Kind.UNSUPPORTED,
            registry.snapshot().select(outcome, CONTENT, schema(0)).implementation().read().kind());
    }

    private static SchemaRef schema(int version) { return new SchemaRef(FORMAT, version); }
    private static void register(ContributionRegistry registry, String name, int priority, int first, int last,
        boolean fallback, int value) {
        ContentId id = ContentId.parse("test:" + name);
        registry.register(id, CAPABILITY, () -> bound(id, priority, first, last, fallback, value));
    }
    private static BoundContribution<Value> bound(ContentId id, int priority, int first, int last,
        boolean fallback, int value) {
        ContentSelection selection = fallback ? ContentSelection.fallback("all", ignored -> true)
            : ContentSelection.indexed(Collections.singletonList(CONTENT));
        ContributionDescriptor<Value> descriptor = new ContributionDescriptor<Value>(id, CAPABILITY,
            selection, new SchemaRange(FORMAT, first, last), priority, "value=" + value,
            ContributionDescriptor.ExecutionDomain.OWNER_THREAD);
        return new BoundContribution<Value>(descriptor, () -> value);
    }
}
