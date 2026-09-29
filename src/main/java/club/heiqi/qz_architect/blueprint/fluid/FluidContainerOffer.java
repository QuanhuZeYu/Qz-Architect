package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 经适配器证明的单个容器供料能力。 */
public final class FluidContainerOffer {
    public enum ContainerKind { REUSABLE, CONSUMABLE, PARTIAL, UNSUPPORTED }
    private final ContentId container;
    private final ContentId fluid;
    private final long transferable;
    private final ContainerKind kind;
    private final FluidContainerReturn remainder;
    private final boolean supported;
    private final String diagnostic;

    public FluidContainerOffer(ContentId container, ContentId fluid, long transferable,
        ContainerKind kind, FluidContainerReturn remainder) {
        this(container, fluid, transferable, Objects.requireNonNull(kind, "kind"),
            Objects.requireNonNull(remainder, "remainder"), true, null);
        if (transferable <= 0) throw new IllegalArgumentException("Transferable fluid units must be positive");
        if (kind == ContainerKind.UNSUPPORTED) throw new IllegalArgumentException("Unsupported offer needs a diagnostic");
    }

    private FluidContainerOffer(ContentId container, ContentId fluid, long transferable,
        ContainerKind kind, FluidContainerReturn remainder, boolean supported, String diagnostic) {
        this.container = Objects.requireNonNull(container, "container");
        this.fluid = Objects.requireNonNull(fluid, "fluid");
        this.transferable = transferable;
        this.kind = kind;
        this.remainder = remainder;
        this.supported = supported;
        this.diagnostic = diagnostic;
    }

    public static FluidContainerOffer unsupported(ContentId container, ContentId fluid, String diagnostic) {
        if (diagnostic == null || diagnostic.isEmpty()) throw new IllegalArgumentException("Diagnostic must not be empty");
        return new FluidContainerOffer(Objects.requireNonNull(container, "container"),
            Objects.requireNonNull(fluid, "fluid"), 0L, ContainerKind.UNSUPPORTED,
            FluidContainerReturn.none(), false, diagnostic);
    }
    public static FluidContainerOffer consumable(ContentId container, ContentId fluid, long units,
        FluidContainerReturn remainder) {
        return new FluidContainerOffer(container, fluid, units, ContainerKind.CONSUMABLE, remainder);
    }

    public ContentId container() { return container; }
    public ContentId getContainer() { return container; }
    public ContentId fluid() { return fluid; }
    public ContentId getFluid() { return fluid; }
    public long transferable() { return transferable; }
    public long getTransferable() { return transferable; }
    public ContainerKind kind() { return kind; }
    public ContainerKind getKind() { return kind; }
    public FluidContainerReturn remainder() { return remainder; }
    public FluidContainerReturn getRemainder() { return remainder; }
    public boolean isSupported() { return supported; }
    public String diagnostic() { return diagnostic; }
    public String getDiagnostic() { return diagnostic; }
}
