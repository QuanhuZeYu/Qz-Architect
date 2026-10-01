package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/** 一次流体观察；flowing、下落和未知状态永远不等价于可供料源。 */
public final class FluidSourceObservation {
    public enum Kind { SOURCE, FLOWING, FALLING, UNKNOWN }

    private final ContentId fluid;
    private final StateValue[] state;
    private final Kind kind;
    private final String cause;
    private final RawContent raw;

    private FluidSourceObservation(ContentId fluid, StateValue[] state, Kind kind, String cause, RawContent raw) {
        this.fluid = Objects.requireNonNull(fluid, "fluid");
        this.state = copyState(state);
        this.kind = Objects.requireNonNull(kind, "kind");
        this.cause = cause;
        this.raw = raw;
        if (kind == Kind.UNKNOWN) {
            if (cause == null || cause.isEmpty() || raw == null) {
                throw new IllegalArgumentException("Unknown fluid observation must retain cause and raw content");
            }
        } else if (cause != null || raw != null) {
            throw new IllegalArgumentException("Known fluid observation cannot carry unknown diagnostics");
        }
    }

    public static FluidSourceObservation source(ContentId fluid, StateValue[] state) {
        return new FluidSourceObservation(fluid, state, Kind.SOURCE, null, null);
    }
    public static FluidSourceObservation flowing(ContentId fluid, StateValue[] state) {
        return new FluidSourceObservation(fluid, state, Kind.FLOWING, null, null);
    }
    public static FluidSourceObservation falling(ContentId fluid, StateValue[] state) {
        return new FluidSourceObservation(fluid, state, Kind.FALLING, null, null);
    }
    public static FluidSourceObservation unknown(ContentId fluid, String cause, RawContent raw) {
        return new FluidSourceObservation(fluid, new StateValue[0], Kind.UNKNOWN, cause, raw);
    }

    public ContentId fluid() { return fluid; }
    public ContentId getFluid() { return fluid; }
    public StateValue[] state() { return state.clone(); }
    public StateValue[] getState() { return state(); }
    public Kind kind() { return kind; }
    public Kind getKind() { return kind; }
    public String cause() { return cause; }
    public String getCause() { return cause; }
    public RawContent raw() { return raw; }
    public RawContent getRaw() { return raw; }
    public boolean isReliableSource() { return kind == Kind.SOURCE; }
    public boolean isSource() { return isReliableSource(); }

    private static StateValue[] copyState(StateValue[] values) {
        Objects.requireNonNull(values, "state");
        StateValue[] copy = values.clone();
        for (StateValue value : copy) Objects.requireNonNull(value, "state value");
        return copy;
    }
}
