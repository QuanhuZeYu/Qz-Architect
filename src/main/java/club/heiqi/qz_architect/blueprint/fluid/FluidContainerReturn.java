package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 容器操作的返回物；空桶和仍带余量的容器分开表达。 */
public final class FluidContainerReturn {
    public enum Kind { NONE, EMPTY, PARTIAL }
    private static final FluidContainerReturn NONE = new FluidContainerReturn(Kind.NONE, null, null, 0L);
    private final Kind kind;
    private final ContentId container;
    private final ContentId fluid;
    private final long fluidUnits;

    private FluidContainerReturn(Kind kind, ContentId container, ContentId fluid, long fluidUnits) {
        this.kind = kind;
        this.container = container;
        this.fluid = fluid;
        this.fluidUnits = fluidUnits;
    }

    public static FluidContainerReturn none() { return NONE; }
    public static FluidContainerReturn empty(ContentId container) {
        return new FluidContainerReturn(Kind.EMPTY, Objects.requireNonNull(container, "container"), null, 0L);
    }
    public static FluidContainerReturn partial(ContentId container, ContentId fluid, long units) {
        if (units <= 0) throw new IllegalArgumentException("Returned fluid units must be positive");
        return new FluidContainerReturn(Kind.PARTIAL, Objects.requireNonNull(container, "container"),
            Objects.requireNonNull(fluid, "fluid"), units);
    }

    public Kind kind() { return kind; }
    public Kind getKind() { return kind; }
    public ContentId container() { return container; }
    public ContentId getContainer() { return container; }
    public ContentId fluid() { return fluid; }
    public ContentId getFluid() { return fluid; }
    public long fluidUnits() { return fluidUnits; }
    public long getFluidUnits() { return fluidUnits; }
    public boolean isPresent() { return kind != Kind.NONE; }

    @Override public boolean equals(Object other) {
        if (!(other instanceof FluidContainerReturn)) return false;
        FluidContainerReturn that = (FluidContainerReturn) other;
        return kind == that.kind && Objects.equals(container, that.container)
            && Objects.equals(fluid, that.fluid) && fluidUnits == that.fluidUnits;
    }
    @Override public int hashCode() { return Objects.hash(kind, container, fluid, fluidUnits); }
}
