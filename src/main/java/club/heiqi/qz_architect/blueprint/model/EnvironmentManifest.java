package club.heiqi.qz_architect.blueprint.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 捕获时冻结的运行环境事实；未知环境不作为任意版本的通配符。 */
public final class EnvironmentManifest {
    private static final EnvironmentManifest UNKNOWN = new EnvironmentManifest(false, null, null, null,
        Collections.<String, String>emptyMap());

    private final boolean known;
    private final String minecraftVersion;
    private final String loader;
    private final String loaderVersion;
    private final Map<String, String> modVersions;

    private EnvironmentManifest(boolean known, String minecraftVersion, String loader, String loaderVersion,
        Map<String, String> modVersions) {
        this.known = known;
        this.minecraftVersion = minecraftVersion;
        this.loader = loader;
        this.loaderVersion = loaderVersion;
        this.modVersions = Collections.unmodifiableMap(new LinkedHashMap<String, String>(modVersions));
    }

    public static EnvironmentManifest known(String minecraftVersion, String loader, String loaderVersion,
        Map<String, String> modVersions) {
        return new EnvironmentManifest(true, required(minecraftVersion, "minecraftVersion"),
            required(loader, "loader"), required(loaderVersion, "loaderVersion"), copyModVersions(modVersions));
    }

    public static EnvironmentManifest unknown() {
        return UNKNOWN;
    }

    public boolean isKnown() { return known; }
    public String minecraftVersion() { return minecraftVersion; }
    public String loader() { return loader; }
    public String loaderVersion() { return loaderVersion; }
    public Map<String, String> modVersions() { return modVersions; }
    public boolean isModVersionKnown(String modId) { return known && modVersions.containsKey(modId); }

    public boolean getKnown() { return known; }
    public String getMinecraftVersion() { return minecraftVersion; }
    public String getLoader() { return loader; }
    public String getLoaderVersion() { return loaderVersion; }
    public Map<String, String> getModVersions() { return modVersions; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof EnvironmentManifest)) return false;
        EnvironmentManifest that = (EnvironmentManifest) other;
        return known == that.known && Objects.equals(minecraftVersion, that.minecraftVersion)
            && Objects.equals(loader, that.loader) && Objects.equals(loaderVersion, that.loaderVersion)
            && modVersions.equals(that.modVersions);
    }

    @Override public int hashCode() {
        return Objects.hash(known, minecraftVersion, loader, loaderVersion, modVersions);
    }

    private static String required(String value, String name) {
        if (value == null || value.isEmpty()) throw new IllegalArgumentException(name + " must not be empty");
        return value;
    }

    private static Map<String, String> copyModVersions(Map<String, String> values) {
        Objects.requireNonNull(values, "modVersions");
        LinkedHashMap<String, String> copy = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            copy.put(required(entry.getKey(), "mod id"), required(entry.getValue(), "mod version"));
        }
        return copy;
    }
}
