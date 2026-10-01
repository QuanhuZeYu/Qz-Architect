package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;

/** 一次库存责任转移的不透明、可持久化身份。 */
public final class TransferKey implements Comparable<TransferKey> {
    private final String value;

    public TransferKey(String value) {
        this.value = Objects.requireNonNull(value, "value");
        if (value.isEmpty()) throw new IllegalArgumentException("Transfer key must not be empty");
    }
    public static TransferKey of(String value) { return new TransferKey(value); }
    public String value() { return value; }
    public String getValue() { return value; }
    @Override public int compareTo(TransferKey other) { return value.compareTo(Objects.requireNonNull(other, "other").value); }
    @Override public boolean equals(Object other) { return this == other || other instanceof TransferKey && value.equals(((TransferKey) other).value); }
    @Override public int hashCode() { return value.hashCode(); }
    @Override public String toString() { return value; }
}
