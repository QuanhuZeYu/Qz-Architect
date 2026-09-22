package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

/** 单次宿主效果回执；进入宿主后的拒绝或异常均不能证明世界未变，也不能据此自动重放。 */
public final class EffectOutcome {
    public enum Acceptance { ACCEPTED, NO_CHANGE, REJECTED }
    public enum SideEffect { NOT_ENTERED, MAY_HAVE_CHANGED }
    private final Acceptance acceptance;
    private final SideEffect sideEffect;
    private final Throwable cause;

    private EffectOutcome(Acceptance acceptance, SideEffect sideEffect, Throwable cause) {
        this.acceptance = acceptance;
        this.sideEffect = Objects.requireNonNull(sideEffect, "sideEffect");
        this.cause = cause;
    }
    public static EffectOutcome accepted() {
        return new EffectOutcome(Acceptance.ACCEPTED, SideEffect.MAY_HAVE_CHANGED, null);
    }
    public static EffectOutcome noChange(SideEffect sideEffect) {
        return new EffectOutcome(Acceptance.NO_CHANGE, sideEffect, null);
    }
    public static EffectOutcome rejected(SideEffect sideEffect) {
        return new EffectOutcome(Acceptance.REJECTED, sideEffect, null);
    }
    public static EffectOutcome failed(SideEffect sideEffect, Throwable cause) {
        return new EffectOutcome(Acceptance.REJECTED, sideEffect, Objects.requireNonNull(cause, "cause"));
    }
    public Acceptance acceptance() { return acceptance; }
    public SideEffect sideEffect() { return sideEffect; }
    public Throwable cause() { return cause; }
}
