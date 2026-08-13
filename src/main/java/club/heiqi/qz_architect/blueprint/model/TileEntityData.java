package club.heiqi.qz_architect.blueprint.model;

import java.util.Arrays;
import java.util.Objects;

/** 与平台类型解耦的完整 TileEntity NBT 二进制。 */
public final class TileEntityData {

    private final byte[] payload;
    private final int hashCode;

    public TileEntityData(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        if (payload.length == 0) {
            throw new IllegalArgumentException("TileEntity payload must not be empty");
        }
        this.payload = payload.clone();
        hashCode = Arrays.hashCode(this.payload);
    }

    public int size() {
        return payload.length;
    }

    public byte[] getPayload() {
        return payload.clone();
    }

    @Override
    public boolean equals(Object other) {
        return this == other
            || other instanceof TileEntityData
            && Arrays.equals(payload, ((TileEntityData) other).payload);
    }

    @Override
    public int hashCode() {
        return hashCode;
    }
}
