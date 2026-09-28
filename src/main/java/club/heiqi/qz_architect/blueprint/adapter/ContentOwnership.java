package club.heiqi.qz_architect.blueprint.adapter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 适配器内部原生字段的执行所有权；归档组件不会获得执行资格。 */
public final class ContentOwnership {
    private final Map<ContentId, Set<String>> executableFields;
    private final Set<ContentId> archiveOnly;

    public static ContentOwnership empty() {
        return new ContentOwnership(Collections.<ContentId, Set<String>>emptyMap(),
            Collections.<ContentId>emptySet());
    }

    public ContentOwnership(Map<ContentId, Set<String>> executableFields, Set<ContentId> archiveOnly) {
        Objects.requireNonNull(executableFields, "executableFields");
        Objects.requireNonNull(archiveOnly, "archiveOnly");
        LinkedHashMap<ContentId, Set<String>> copy = new LinkedHashMap<ContentId, Set<String>>();
        Map<String, ContentId> owners = new LinkedHashMap<String, ContentId>();
        for (Map.Entry<ContentId, Set<String>> entry : executableFields.entrySet()) {
            ContentId component = Objects.requireNonNull(entry.getKey(), "component");
            Set<String> fields = Objects.requireNonNull(entry.getValue(), "fields");
            LinkedHashSet<String> fieldCopy = new LinkedHashSet<String>();
            for (String field : fields) {
                if (field == null || field.isEmpty()) throw new IllegalArgumentException("Field path must not be empty");
                ContentId previous = owners.put(field, component);
                if (previous != null && !previous.equals(component)) {
                    throw new IllegalArgumentException("Native field claimed by multiple components: " + field);
                }
                fieldCopy.add(field);
            }
            copy.put(component, Collections.unmodifiableSet(fieldCopy));
        }
        LinkedHashSet<ContentId> archiveCopy = new LinkedHashSet<ContentId>();
        for (ContentId component : archiveOnly) archiveCopy.add(Objects.requireNonNull(component, "archive component"));
        this.executableFields = Collections.unmodifiableMap(copy);
        this.archiveOnly = Collections.unmodifiableSet(archiveCopy);
    }

    public boolean isArchiveOnly(ContentId component) {
        return archiveOnly.contains(Objects.requireNonNull(component, "component"));
    }

    public boolean isExecutable(ContentId component) {
        ContentId id = Objects.requireNonNull(component, "component");
        return !archiveOnly.contains(id) && executableFields.containsKey(id) && !executableFields.get(id).isEmpty();
    }

    public Set<String> executableFields(ContentId component) {
        ContentId id = Objects.requireNonNull(component, "component");
        Set<String> fields = executableFields.get(id);
        return fields == null || archiveOnly.contains(id) ? Collections.<String>emptySet() : fields;
    }

    public Map<ContentId, Set<String>> allExecutableFields() { return executableFields; }
    public Set<ContentId> archiveOnly() { return archiveOnly; }

    /** 用稳定排序后的字段声明参与 RuleSnapshot 身份。 */
    public String signature() {
        Map<String, Set<String>> ordered = new java.util.TreeMap<String, Set<String>>();
        for (Map.Entry<ContentId, Set<String>> entry : executableFields.entrySet()) {
            ordered.put(entry.getKey().toString(), new java.util.TreeSet<String>(entry.getValue()));
        }
        Set<String> archives = new java.util.TreeSet<String>();
        for (ContentId component : archiveOnly) archives.add(component.toString());
        return ordered.toString() + "|archiveOnly=" + archives;
    }
}
