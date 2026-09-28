package club.heiqi.qz_architect.blueprint.adapter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;

/** 所有关联能力的同一不可变规则水位；在途作业持有本值，发布新规则不改变旧解释。 */
public final class RuleSnapshot {
    public enum SelectionKind { UNCLAIMED, UNSUPPORTED_SCHEMA, UNSUPPORTED_ENVIRONMENT, SELECTED }

    public static final class Selection<T> {
        private final SelectionKind kind;
        private final ContributionDescriptor<?> descriptor;
        private final T implementation;
        private Selection(SelectionKind kind, ContributionDescriptor<?> descriptor, T implementation) {
            this.kind = kind;
            this.descriptor = descriptor;
            this.implementation = implementation;
        }
        public SelectionKind kind() { return kind; }
        public ContributionDescriptor<?> descriptor() { return descriptor; }
        public T implementation() {
            if (kind != SelectionKind.SELECTED) throw new IllegalStateException("No selected capability");
            return implementation;
        }
    }

    private final long revision;
    private final String fingerprint;
    private final Map<Capability<?>, AdapterRegistry<BoundContribution<?>>> indices;
    private final List<ContributionDescriptor<?>> descriptors;
    private final EnvironmentManifest sourceEnvironment;
    private final EnvironmentManifest targetEnvironment;
    private final String contractVersion;

    RuleSnapshot(long revision, List<BoundContribution<?>> bindings) {
        this(revision, bindings, EnvironmentManifest.unknown(), EnvironmentManifest.unknown());
    }

    RuleSnapshot(long revision, List<BoundContribution<?>> bindings, EnvironmentManifest sourceEnvironment,
        EnvironmentManifest targetEnvironment) {
        this.revision = revision;
        this.sourceEnvironment = java.util.Objects.requireNonNull(sourceEnvironment, "sourceEnvironment");
        this.targetEnvironment = java.util.Objects.requireNonNull(targetEnvironment, "targetEnvironment");
        Map<Capability<?>, AdapterRegistry<BoundContribution<?>>> built =
            new HashMap<Capability<?>, AdapterRegistry<BoundContribution<?>>>();
        List<ContributionDescriptor<?>> descriptions = new ArrayList<ContributionDescriptor<?>>();
        List<String> signatures = new ArrayList<String>();
        List<BoundContribution<?>> ordered = new ArrayList<BoundContribution<?>>(bindings);
        ordered.sort((left, right) -> {
            int capability = left.descriptor().capability().id().compareTo(right.descriptor().capability().id());
            return capability != 0 ? capability : left.descriptor().id().compareTo(right.descriptor().id());
        });
        for (BoundContribution<?> binding : ordered) {
            ContributionDescriptor<?> descriptor = binding.descriptor();
            Capability<?> capability = descriptor.capability();
            AdapterRegistry<BoundContribution<?>> index = built.get(capability);
            if (index == null) {
                index = AdapterRegistry.create(capability.id().toString(), bindingValue -> bindingValue.descriptor().id().toString());
                built.put(capability, index);
            }
            if (descriptor.selection().isFallback()) {
                index.registerFallback(binding);
            } else {
                List<String> ids = new ArrayList<String>();
                for (ContentId id : descriptor.selection().ids()) ids.add(id.toString());
                index.registerCandidate(ids, binding, descriptor.priority());
            }
            descriptions.add(descriptor);
            signatures.add(capability.id().toString());
            signatures.add(descriptor.id().toString());
            signatures.add(descriptor.selection().isFallback() ? "fallback" : "indexed");
            signatures.add(descriptor.selection().signature());
            signatures.add(descriptor.schemas().toString());
            signatures.add(Integer.toString(descriptor.priority()));
            signatures.add(descriptor.executionDomain().name());
            signatures.add(descriptor.fingerprint());
            signatures.add(descriptor.ownership().signature());
            signatures.add(descriptor.adapterSupport() == null ? "no-adapter-support"
                : descriptor.adapterSupport().schemas().toString() + "@" + descriptor.adapterSupport().contractVersion());
        }
        // 按所有版本切换边界验证最高优先级，允许较高优先级完整覆盖较低优先级的歧义。
        for (BoundContribution<?> binding : ordered) {
            ContributionDescriptor<?> descriptor = binding.descriptor();
            AdapterRegistry<BoundContribution<?>> index = built.get(descriptor.capability());
            for (ContentId id : descriptor.selection().ids()) validate(index.candidates(id.toString()), id);
        }
        for (AdapterRegistry<BoundContribution<?>> index : built.values()) index.freeze();
        this.indices = Collections.unmodifiableMap(built);
        this.descriptors = Collections.unmodifiableList(descriptions);
        this.contractVersion = contractIdentity(descriptions);
        signatures.add("source=" + environmentIdentity(sourceEnvironment));
        signatures.add("target=" + environmentIdentity(targetEnvironment));
        signatures.add("contracts=" + contractVersion);
        this.fingerprint = BudgetIdentity.fingerprint(signatures);
    }

    public long revision() { return revision; }
    public String semanticFingerprint() { return fingerprint; }
    public List<ContributionDescriptor<?>> descriptors() { return descriptors; }
    public EnvironmentManifest sourceEnvironment() { return sourceEnvironment; }
    public EnvironmentManifest targetEnvironment() { return targetEnvironment; }
    public String contractVersion() { return contractVersion; }

    /** 在既有内容选择后复核声明的来源/目标环境；不把环境声明当成内容迁移结果。 */
    public <T> Selection<T> select(Capability<T> capability, ContentId content, SchemaRef schema,
        EnvironmentManifest source, EnvironmentManifest target) {
        Selection<T> selected = select(capability, content, schema);
        if (selected.kind() != SelectionKind.SELECTED || selected.descriptor().adapterSupport() == null) return selected;
        AdapterSupport support = selected.descriptor().adapterSupport();
        if (!support.acceptsSource(source, schema) || !support.acceptsTarget(target)) {
            return new Selection<T>(SelectionKind.UNSUPPORTED_ENVIRONMENT, selected.descriptor(), null);
        }
        return selected;
    }

    public <T> Selection<T> select(Capability<T> capability, ContentId content, SchemaRef schema) {
        java.util.Objects.requireNonNull(content, "content");
        java.util.Objects.requireNonNull(schema, "schema");
        AdapterRegistry<BoundContribution<?>> index = indices.get(capability);
        if (index == null) return new Selection<T>(SelectionKind.UNCLAIMED, null, null);
        List<BoundContribution<?>> candidates = index.candidates(content.toString());
        boolean claimed = !candidates.isEmpty();
        if (!claimed) {
            candidates = new ArrayList<BoundContribution<?>>();
            for (BoundContribution<?> candidate : index.fallbacks()) {
                if (candidate.descriptor().selection().matches(content)) candidates.add(candidate);
            }
            claimed = !candidates.isEmpty();
        }
        BoundContribution<?> winner = winner(candidates, content, schema);
        if (winner == null) return new Selection<T>(claimed ? SelectionKind.UNSUPPORTED_SCHEMA : SelectionKind.UNCLAIMED,
            null, null);
        return new Selection<T>(SelectionKind.SELECTED, winner.descriptor(), capability.type().cast(winner.implementation()));
    }

    private static String contractIdentity(List<ContributionDescriptor<?>> descriptions) {
        Set<String> contracts = new TreeSet<String>();
        for (ContributionDescriptor<?> descriptor : descriptions) {
            if (descriptor.adapterSupport() != null) contracts.add(descriptor.adapterSupport().contractVersion());
        }
        if (contracts.isEmpty()) return "none";
        StringBuilder result = new StringBuilder();
        for (String contract : contracts) {
            if (result.length() > 0) result.append(',');
            result.append(contract);
        }
        return result.toString();
    }

    private static String environmentIdentity(EnvironmentManifest environment) {
        StringBuilder result = new StringBuilder();
        result.append(environment.isKnown()).append('|')
            .append(environment.minecraftVersion()).append('|')
            .append(environment.loader()).append('|')
            .append(environment.loaderVersion());
        for (Map.Entry<String, String> entry : new java.util.TreeMap<String, String>(environment.modVersions()).entrySet()) {
            result.append('|').append(entry.getKey()).append('=').append(entry.getValue());
        }
        return result.toString();
    }

    private static BoundContribution<?> winner(List<BoundContribution<?>> candidates, ContentId content, SchemaRef schema) {
        BoundContribution<?> selected = null;
        List<ContentId> tied = new ArrayList<ContentId>();
        for (BoundContribution<?> candidate : candidates) {
            ContributionDescriptor<?> descriptor = candidate.descriptor();
            if (!descriptor.schemas().contains(schema)) continue;
            if (selected == null || descriptor.priority() > selected.descriptor().priority()) {
                selected = candidate;
                tied.clear();
                tied.add(descriptor.id());
            } else if (descriptor.priority() == selected.descriptor().priority()) {
                tied.add(descriptor.id());
            }
        }
        if (tied.size() > 1) throw new IllegalStateException("Ambiguous content ownership: " + content + " / " + schema
            + " / contributors=" + tied);
        return selected;
    }

    private static void validate(List<BoundContribution<?>> candidates, ContentId content) {
        Map<ContentId, Set<Integer>> boundaries = new LinkedHashMap<ContentId, Set<Integer>>();
        for (BoundContribution<?> candidate : candidates) {
            SchemaRange range = candidate.descriptor().schemas();
            Set<Integer> versions = boundaries.get(range.format());
            if (versions == null) { versions = new TreeSet<Integer>(); boundaries.put(range.format(), versions); }
            versions.add(Integer.valueOf(range.first()));
            if (range.last() < Integer.MAX_VALUE) versions.add(Integer.valueOf(range.last() + 1));
        }
        for (Map.Entry<ContentId, Set<Integer>> entry : boundaries.entrySet()) {
            for (Integer version : entry.getValue()) winner(candidates, content, new SchemaRef(entry.getKey(), version.intValue()));
        }
    }
}
