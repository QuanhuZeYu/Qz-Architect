package club.heiqi.qz_architect.blueprint.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.capture.CaptureCompleteness;
import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;

/** 一次观察的完整不可变值；未知、空和未完成状态保持不同语义。 */
public final class BlueprintContent {
    public enum Kind { EMPTY, CONTENT, UNKNOWN }

    private final Kind kind;
    private final BlueprintState state;
    private final Map<ContentId, ComponentData> components;
    private final SourceManifest source;
    private final CaptureIgnoreReason reason;
    private final CaptureCompleteness completeness;

    /** 兼容既有调用方；旧值明确属于未知来源的单次完整观察。 */
    public BlueprintContent(BlueprintState state, ComponentData[] components) {
        this(state, toMap(components), SourceManifest.unknown(), null, CaptureCompleteness.complete(1L),
            state.isEmpty() ? Kind.EMPTY : Kind.CONTENT);
    }

    private BlueprintContent(BlueprintState state, Map<ContentId, ComponentData> components,
        SourceManifest source, CaptureIgnoreReason reason, CaptureCompleteness completeness, Kind kind) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.state = state;
        this.components = canonicalComponentMap(components);
        this.source = Objects.requireNonNull(source, "source");
        this.reason = reason;
        this.completeness = Objects.requireNonNull(completeness, "completeness");
        if (kind == Kind.UNKNOWN) {
            if (state != null || !this.components.isEmpty() || reason == null) {
                throw new IllegalArgumentException("Unknown content must retain only its ignore reason");
            }
        } else {
            if (state == null) throw new NullPointerException("state");
            if (reason != null) throw new IllegalArgumentException("Known content cannot carry an ignore reason");
            if (state.isEmpty() && !this.components.isEmpty()) {
                throw new IllegalArgumentException("Empty state cannot carry components");
            }
            if (kind == Kind.EMPTY && !state.isEmpty()) throw new IllegalArgumentException("Only empty state is EMPTY");
            if (kind == Kind.CONTENT && state.isEmpty()) throw new IllegalArgumentException("Empty state is not CONTENT");
        }
    }

    public static BlueprintContent state(BlueprintState state, Map<ContentId, ComponentData> components,
        SourceManifest source, CaptureCompleteness completeness) {
        Objects.requireNonNull(state, "state");
        return new BlueprintContent(state, components, source, null, completeness,
            state.isEmpty() ? Kind.EMPTY : Kind.CONTENT);
    }

    public static BlueprintContent unknown(SourceManifest source, CaptureIgnoreReason reason,
        CaptureCompleteness completeness) {
        return new BlueprintContent(null, Collections.<ContentId, ComponentData>emptyMap(), source, reason,
            completeness, Kind.UNKNOWN);
    }

    public static ComponentData[] canonicalComponents(ComponentData[] components) {
        ComponentData[] result = Objects.requireNonNull(components, "components").clone();
        for (ComponentData component : result) Objects.requireNonNull(component, "component");
        java.util.Arrays.sort(result, Comparator.comparing(ComponentData::getId));
        for (int i = 1; i < result.length; i++) {
            if (result[i - 1].getId().equals(result[i].getId())) {
                throw new IllegalArgumentException("Duplicate component identity: " + result[i].getId());
            }
        }
        return result;
    }

    public Kind kind() { return kind; }
    public Kind getKind() { return kind; }
    public boolean isUnknown() { return kind == Kind.UNKNOWN; }
    public boolean isEmpty() { return kind == Kind.EMPTY; }
    public boolean isObserved() { return kind != Kind.UNKNOWN; }
    public BlueprintState state() {
        if (state == null) throw new IllegalStateException("Unknown content has no state");
        return state;
    }
    public BlueprintState getState() { return state(); }
    public SchemaRef schema() { return state().getSchema(); }
    public SchemaRef getSchema() { return schema(); }
    public Map<ContentId, ComponentData> components() { return components; }
    public Map<ContentId, ComponentData> getComponentMap() { return components; }
    public ComponentData[] getComponents() { return canonicalComponents(components.values().toArray(new ComponentData[components.size()])); }
    public int getComponentCount() { return components.size(); }
    public ComponentData getComponentAt(int index) { return getComponents()[index]; }
    public ComponentData getComponent(ContentId id) { return components.get(Objects.requireNonNull(id, "id")); }
    public SourceManifest source() { return source; }
    public SourceManifest getSource() { return source; }
    public CaptureIgnoreReason reason() { return reason; }
    public CaptureIgnoreReason getReason() { return reason; }
    public CaptureCompleteness completeness() { return completeness; }
    public CaptureCompleteness getCompleteness() { return completeness; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof BlueprintContent)) return false;
        BlueprintContent that = (BlueprintContent) other;
        return kind == that.kind && Objects.equals(state, that.state) && components.equals(that.components)
            && source.equals(that.source) && Objects.equals(reason, that.reason) && completeness.equals(that.completeness);
    }
    @Override public int hashCode() {
        return Objects.hash(kind, state, components, source, reason, completeness);
    }

    private static Map<ContentId, ComponentData> toMap(ComponentData[] values) {
        LinkedHashMap<ContentId, ComponentData> result = new LinkedHashMap<ContentId, ComponentData>();
        for (ComponentData value : canonicalComponents(values)) {
            if (result.put(value.getId(), value) != null) throw new IllegalArgumentException("Duplicate component identity: " + value.getId());
        }
        return result;
    }

    private static Map<ContentId, ComponentData> canonicalComponentMap(Map<ContentId, ComponentData> values) {
        Objects.requireNonNull(values, "components");
        List<ComponentData> ordered = new ArrayList<ComponentData>(values.size());
        for (Map.Entry<ContentId, ComponentData> entry : values.entrySet()) {
            ContentId id = Objects.requireNonNull(entry.getKey(), "component id");
            ComponentData component = Objects.requireNonNull(entry.getValue(), "component");
            if (!id.equals(component.getId())) throw new IllegalArgumentException("Component map key does not match component identity");
            ordered.add(component);
        }
        ComponentData[] canonical = canonicalComponents(ordered.toArray(new ComponentData[ordered.size()]));
        LinkedHashMap<ContentId, ComponentData> result = new LinkedHashMap<ContentId, ComponentData>();
        for (ComponentData component : canonical) result.put(component.getId(), component);
        return Collections.unmodifiableMap(result);
    }
}
