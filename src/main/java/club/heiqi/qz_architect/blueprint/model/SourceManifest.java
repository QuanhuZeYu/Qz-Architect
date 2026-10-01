package club.heiqi.qz_architect.blueprint.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 捕获来源的不可变快照；执行过程只能消费它，不能回写来源。 */
public final class SourceManifest {
    public enum CaptureOrigin { INTEGRATED_SERVER, DEDICATED_SERVER, CLIENT, UNKNOWN }

    public static final class AdapterUse {
        private final ContentId adapterId;
        private final String contractVersion;
        private final List<SchemaRef> schemas;

        public AdapterUse(ContentId adapterId, String contractVersion, List<SchemaRef> schemas) {
            this.adapterId = Objects.requireNonNull(adapterId, "adapterId");
            if (contractVersion == null || contractVersion.isEmpty()) {
                throw new IllegalArgumentException("contractVersion must not be empty");
            }
            this.contractVersion = contractVersion;
            ArrayList<SchemaRef> copy = new ArrayList<SchemaRef>(Objects.requireNonNull(schemas, "schemas"));
            for (SchemaRef schema : copy) Objects.requireNonNull(schema, "schema");
            this.schemas = Collections.unmodifiableList(copy);
        }

        public ContentId adapterId() { return adapterId; }
        public String contractVersion() { return contractVersion; }
        public List<SchemaRef> schemas() { return schemas; }
        public ContentId getAdapterId() { return adapterId; }
        public String getContractVersion() { return contractVersion; }
        public List<SchemaRef> getSchemas() { return schemas; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof AdapterUse)) return false;
            AdapterUse that = (AdapterUse) other;
            return adapterId.equals(that.adapterId) && contractVersion.equals(that.contractVersion)
                && schemas.equals(that.schemas);
        }
        @Override public int hashCode() { return Objects.hash(adapterId, contractVersion, schemas); }
    }

    private final CaptureOrigin origin;
    private final EnvironmentManifest environment;
    private final List<AdapterUse> uses;
    private final long captureGeneration;

    public SourceManifest(CaptureOrigin origin, EnvironmentManifest environment, List<AdapterUse> uses) {
        this(origin, environment, uses, 0L);
    }

    public static SourceManifest unknown() {
        return new SourceManifest(CaptureOrigin.UNKNOWN, EnvironmentManifest.unknown(),
            Collections.<AdapterUse>emptyList(), 0L);
    }

    public SourceManifest(CaptureOrigin origin, EnvironmentManifest environment, List<AdapterUse> uses,
        long captureGeneration) {
        this.origin = Objects.requireNonNull(origin, "origin");
        this.environment = Objects.requireNonNull(environment, "environment");
        if (captureGeneration < 0L) throw new IllegalArgumentException("captureGeneration must not be negative");
        ArrayList<AdapterUse> copy = new ArrayList<AdapterUse>(Objects.requireNonNull(uses, "uses"));
        for (AdapterUse use : copy) Objects.requireNonNull(use, "use");
        this.uses = Collections.unmodifiableList(copy);
        this.captureGeneration = captureGeneration;
    }

    public CaptureOrigin origin() { return origin; }
    public EnvironmentManifest environment() { return environment; }
    public List<AdapterUse> uses() { return uses; }
    public long captureGeneration() { return captureGeneration; }
    public long capturedAtGeneration() { return captureGeneration; }
    public CaptureOrigin getOrigin() { return origin; }
    public EnvironmentManifest getEnvironment() { return environment; }
    public List<AdapterUse> getUses() { return uses; }
    public long getCaptureGeneration() { return captureGeneration; }

    public SourceManifest withCaptureGeneration(long generation) {
        return new SourceManifest(origin, environment, uses, generation);
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof SourceManifest)) return false;
        SourceManifest that = (SourceManifest) other;
        return captureGeneration == that.captureGeneration && origin == that.origin
            && environment.equals(that.environment) && uses.equals(that.uses);
    }
    @Override public int hashCode() { return Objects.hash(origin, environment, uses, captureGeneration); }
}
