package club.heiqi.qz_architect.network;

/** 连接代：同一连接的单调序号，用于丢弃旧连接或旧回合的回包。 */
public final class ConnectionEpoch implements Comparable<ConnectionEpoch> {
    private final long value;

    private ConnectionEpoch(long value) { this.value = value; }

    public static ConnectionEpoch of(long value) { return new ConnectionEpoch(value); }

    public long value() { return value; }

    public ConnectionEpoch next() {
        if (value == Long.MAX_VALUE) throw new IllegalStateException("Connection epoch overflow");
        return new ConnectionEpoch(value + 1L);
    }

    /** 只有不旧于当前代的回包才可被接受：旧连接或旧回合的回包不得覆盖新观察。 */
    public boolean accepts(ConnectionEpoch other) { return other != null && other.value >= value; }

    @Override public int compareTo(ConnectionEpoch other) { return Long.compare(value, other.value); }

    @Override public boolean equals(Object other) {
        return other instanceof ConnectionEpoch && ((ConnectionEpoch) other).value == value;
    }

    @Override public int hashCode() { return Long.valueOf(value).hashCode(); }

    @Override public String toString() { return "ConnectionEpoch(" + value + ")"; }
}
