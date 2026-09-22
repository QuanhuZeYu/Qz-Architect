package club.heiqi.qz_architect.blueprint.job;

import java.util.Objects;
import java.util.UUID;

/** 一次运行的身份；重试创建新身份，不复活已经终结的运行。 */
public final class JobId {
    private final UUID value;
    public JobId(UUID value) { this.value = Objects.requireNonNull(value, "value"); }
    public static JobId create() { return new JobId(UUID.randomUUID()); }
    public UUID value() { return value; }
    @Override public boolean equals(Object other) { return other instanceof JobId && value.equals(((JobId) other).value); }
    @Override public int hashCode() { return value.hashCode(); }
    @Override public String toString() { return value.toString(); }
}
