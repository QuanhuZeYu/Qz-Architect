package club.heiqi.qz_architect.blueprint.adapter;

import java.util.Comparator;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/** 声明适配器能解释的来源、目标环境和 schema 闭区间。 */
public final class AdapterSupport {
    @FunctionalInterface
    public interface VersionMatcher {
        boolean matches(String rawVersion);
    }

    @FunctionalInterface
    public interface EnvironmentMatcher {
        boolean matches(EnvironmentManifest environment);
    }

    private final EnvironmentMatcher sourceMatcher;
    private final EnvironmentMatcher targetMatcher;
    private final SchemaRange schemas;
    private final String contractVersion;

    public AdapterSupport(EnvironmentMatcher sourceMatcher, EnvironmentMatcher targetMatcher,
        SchemaRange schemas, String contractVersion) {
        this.sourceMatcher = Objects.requireNonNull(sourceMatcher, "sourceMatcher");
        this.targetMatcher = Objects.requireNonNull(targetMatcher, "targetMatcher");
        this.schemas = Objects.requireNonNull(schemas, "schemas");
        if (contractVersion == null || contractVersion.isEmpty()) {
            throw new IllegalArgumentException("Missing adapter contract version");
        }
        this.contractVersion = contractVersion;
    }

    public boolean acceptsSource(EnvironmentManifest source, SchemaRef schema) {
        return source != null && schema != null && sourceMatcher.matches(source) && schemas.contains(schema);
    }

    public boolean acceptsTarget(EnvironmentManifest target) {
        return target != null && targetMatcher.matches(target);
    }

    public SchemaRange schemas() { return schemas; }
    public String contractVersion() { return contractVersion; }

    public static VersionMatcher exact(String version) {
        final String expected = required(version, "version");
        return rawVersion -> expected.equals(rawVersion);
    }

    public static VersionMatcher range(String minimum, String maximum, Comparator<String> comparator) {
        final String lower = required(minimum, "minimum");
        final String upper = required(maximum, "maximum");
        final Comparator<String> order = Objects.requireNonNull(comparator, "comparator");
        if (order.compare(lower, upper) > 0) throw new IllegalArgumentException("Invalid version range");
        return rawVersion -> rawVersion != null
            && order.compare(lower, rawVersion) <= 0
            && order.compare(rawVersion, upper) <= 0;
    }

    private static String required(String value, String name) {
        if (value == null || value.isEmpty()) throw new IllegalArgumentException(name + " must not be empty");
        return value;
    }
}
