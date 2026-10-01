package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 按流体身份、单位和需求 schema 表达的安装需求，不绑定单桶。 */
public final class FluidRequirement {
    private final ContentId fluid;
    private final long units;
    private final ContentId requirementSchema;

    public FluidRequirement(ContentId fluid, long units, ContentId requirementSchema) {
        this.fluid = Objects.requireNonNull(fluid, "fluid");
        if (units <= 0) throw new IllegalArgumentException("Fluid units must be positive");
        this.units = units;
        this.requirementSchema = Objects.requireNonNull(requirementSchema, "requirementSchema");
    }

    public ContentId fluid() { return fluid; }
    public ContentId getFluid() { return fluid; }
    public long units() { return units; }
    public long getUnits() { return units; }
    public ContentId requirementSchema() { return requirementSchema; }
    public ContentId getRequirementSchema() { return requirementSchema; }

    @Override public boolean equals(Object other) {
        if (!(other instanceof FluidRequirement)) return false;
        FluidRequirement that = (FluidRequirement) other;
        return units == that.units && fluid.equals(that.fluid) && requirementSchema.equals(that.requirementSchema);
    }
    @Override public int hashCode() { return Objects.hash(fluid, units, requirementSchema); }
}
