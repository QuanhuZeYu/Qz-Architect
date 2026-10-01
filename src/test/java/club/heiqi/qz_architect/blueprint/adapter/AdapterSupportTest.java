package club.heiqi.qz_architect.blueprint.adapter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/** 证明适配范围使用原始版本比较，并在字段绑定处拒绝歧义。 */
public class AdapterSupportTest {
    private static final ContentId FORMAT = ContentId.parse("test:format");
    private static final ContentId COMPONENT = ContentId.parse("test:component");
    private static final ContentId ARCHIVE = ContentId.parse("test:archive");
    private static final Capability<String> VALUE = new Capability<String>(
        ContentId.parse("test:value"), String.class);

    @Test public void rawVersionsUseDeclaredMatcherWithoutSemverAssumptions() {
        assertTrue(AdapterSupport.exact("2.9.0-beta-3").matches("2.9.0-beta-3"));
        assertFalse(AdapterSupport.exact("2.9.0-beta-3").matches("2.9.0-beta-4"));
        assertTrue(AdapterSupport.range("r2", "r9", Comparator.naturalOrder()).matches("r5"));
        assertFalse(AdapterSupport.range("r2", "r9", Comparator.naturalOrder()).matches("r10"));
    }

    @Test public void sourceAndTargetMatchersAlsoCheckSchemaRange() {
        EnvironmentManifest source = environment("2.9.0-beta-3");
        EnvironmentManifest target = environment("2.9.0-beta-3");
        AdapterSupport support = new AdapterSupport(
            environment -> environment.isModVersionKnown("test")
                && "2.9.0-beta-3".equals(environment.modVersions().get("test")),
            environment -> environment.isModVersionKnown("test"),
            new SchemaRange(FORMAT, 2, 3), "contract-1");

        assertTrue(support.acceptsSource(source, new SchemaRef(FORMAT, 2)));
        assertFalse(support.acceptsSource(source, new SchemaRef(FORMAT, 4)));
        assertTrue(support.acceptsTarget(target));
        assertEquals("contract-1", support.contractVersion());
    }

    @Test public void duplicateNativeFieldClaimsAreRejectedAndArchiveOnlyCannotExecute() {
        Map<ContentId, Set<String>> fields = new LinkedHashMap<ContentId, Set<String>>();
        fields.put(COMPONENT, set("Items[0].id", "Config.mode"));
        fields.put(ARCHIVE, set("Items[0].id"));
        assertThrows(IllegalArgumentException.class,
            () -> new ContentOwnership(fields, Collections.<ContentId>emptySet()));

        Map<ContentId, Set<String>> executable = new LinkedHashMap<ContentId, Set<String>>();
        executable.put(COMPONENT, set("Items[0].id"));
        ContentOwnership ownership = new ContentOwnership(executable,
            Collections.singleton(ARCHIVE));
        assertTrue(ownership.isExecutable(COMPONENT));
        assertFalse(ownership.isExecutable(ARCHIVE));
        assertTrue(ownership.isArchiveOnly(ARCHIVE));
    }


    @Test public void environmentAndContractAreFrozenIntoSnapshotIdentity() {
        ContributionRegistry registry = new ContributionRegistry();
        AdapterSupport support = new AdapterSupport(
            source -> source.isModVersionKnown("test"),
            target -> target.isModVersionKnown("test"),
            SchemaRange.exactly(new SchemaRef(FORMAT, 2)), "contract-1");
        ContributionDescriptor<String> descriptor = new ContributionDescriptor<String>(COMPONENT, VALUE,
            ContentSelection.indexed(Collections.singletonList(COMPONENT)),
            SchemaRange.exactly(new SchemaRef(FORMAT, 2)), 0, "binding-1",
            ContributionDescriptor.ExecutionDomain.OWNER_THREAD, support, ContentOwnership.empty(),
            (source, origin, target) -> club.heiqi.qz_architect.blueprint.model.ConversionResult.unclaimed());
        registry.register(COMPONENT, VALUE, () -> new BoundContribution<String>(descriptor, "value"));

        EnvironmentManifest source = environment("2.9.0-beta-3");
        EnvironmentManifest target = environment("2.9.0-beta-3");
        registry.freeze(source, target);
        RuleSnapshot first = registry.snapshot();
        assertEquals(source, first.sourceEnvironment());
        assertEquals(target, first.targetEnvironment());
        assertEquals("contract-1", first.contractVersion());
        RuleSnapshot.Selection<String> selected = first.select(VALUE, COMPONENT,
            new SchemaRef(FORMAT, 2), source, target);
        assertEquals(RuleSnapshot.SelectionKind.SELECTED, selected.kind());

        EnvironmentManifest changed = environment("2.9.0-beta-4");
        registry.invalidate(changed, target);
        RuleSnapshot second = registry.snapshot();
        assertEquals(source, first.sourceEnvironment());
        assertEquals(changed, second.sourceEnvironment());
        assertNotEquals(first.semanticFingerprint(), second.semanticFingerprint());
        assertEquals(RuleSnapshot.SelectionKind.UNSUPPORTED_ENVIRONMENT,
            second.select(VALUE, COMPONENT, new SchemaRef(FORMAT, 2),
                EnvironmentManifest.unknown(), target).kind());
    }

    private static EnvironmentManifest environment(String version) {
        Map<String, String> mods = new LinkedHashMap<String, String>();
        mods.put("test", version);
        return EnvironmentManifest.known("1.7.10", "Forge", "10.13.4.1614", mods);
    }
    private static Set<String> set(String... values) {
        return new LinkedHashSet<String>(Arrays.asList(values));
    }
}
