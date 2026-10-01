package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Arrays;
import java.util.Objects;

/** 未能解释的流体原始载荷；只保存，不把它猜成可执行状态。 */
public final class RawContent {
    private final byte[] bytes;

    private RawContent(byte[] bytes) {
        this.bytes = bytes;
    }

    public static RawContent bytes(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        return new RawContent(bytes.clone());
    }

    public byte[] bytes() { return bytes.clone(); }
    public byte[] getBytes() { return bytes(); }

    @Override public boolean equals(Object other) {
        return other instanceof RawContent && Arrays.equals(bytes, ((RawContent) other).bytes);
    }
    @Override public int hashCode() { return Arrays.hashCode(bytes); }
}
