package club.heiqi.qz_architect.blueprint.adapter;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 一次快照中固定的所有权、格式范围、优先级与持久语义身份。 */
public final class ContributionDescriptor<T> {
    public enum ExecutionDomain { OWNER_THREAD, PURE_WORKER, SERIAL_IO }
    private final ContentId id;
    private final Capability<T> capability;
    private final ContentSelection selection;
    private final SchemaRange schemas;
    private final int priority;
    private final String fingerprint;
    private final ExecutionDomain executionDomain;
    private final AdapterSupport adapterSupport;
    private final ContentOwnership ownership;
    private final ContentMigration migration;

    public ContributionDescriptor(ContentId id, Capability<T> capability, ContentSelection selection,
        SchemaRange schemas, int priority, String fingerprint, ExecutionDomain executionDomain) {
        this(id, capability, selection, schemas, priority, fingerprint, executionDomain, null,
            ContentOwnership.empty(), null);
    }

    /** 带环境声明、原生字段所有权和语义迁移绑定的贡献者描述。 */
    public ContributionDescriptor(ContentId id, Capability<T> capability, ContentSelection selection,
        SchemaRange schemas, int priority, String fingerprint, ExecutionDomain executionDomain,
        AdapterSupport adapterSupport, ContentOwnership ownership, ContentMigration migration) {
        this.id = Objects.requireNonNull(id, "id");
        this.capability = Objects.requireNonNull(capability, "capability");
        this.selection = Objects.requireNonNull(selection, "selection");
        this.schemas = Objects.requireNonNull(schemas, "schemas");
        this.priority = priority;
        if (fingerprint == null || fingerprint.isEmpty()) throw new IllegalArgumentException("Missing semantic fingerprint");
        this.fingerprint = fingerprint;
        this.executionDomain = Objects.requireNonNull(executionDomain, "executionDomain");
        this.adapterSupport = adapterSupport;
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.migration = migration;
    }

    public ContentId id() { return id; }
    public Capability<T> capability() { return capability; }
    public ContentSelection selection() { return selection; }
    public SchemaRange schemas() { return schemas; }
    public int priority() { return priority; }
    public String fingerprint() { return fingerprint; }
    public ExecutionDomain executionDomain() { return executionDomain; }
    public AdapterSupport adapterSupport() { return adapterSupport; }
    public ContentOwnership ownership() { return ownership; }
    public ContentMigration migration() { return migration; }
    public boolean hasMigration() { return migration != null; }
}
