package club.heiqi.qz_architect.core.library;

import java.util.Arrays;
import java.util.UUID;

public final class BlueprintIdentity {

    public final UUID id;
    private final byte[] hash;

    public BlueprintIdentity(UUID id, byte[] hash) {
        if (hash.length != 32) throw new IllegalArgumentException("SHA-256 长度错误");
        this.id = id;
        this.hash = hash.clone();
    }

    public byte[] hash() {
        return hash.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof BlueprintIdentity && id.equals(((BlueprintIdentity) other).id)
            && Arrays.equals(hash, ((BlueprintIdentity) other).hash);
    }

    @Override
    public int hashCode() {
        return 31 * id.hashCode() + Arrays.hashCode(hash);
    }

    @Override
    public String toString() {
        StringBuilder text = new StringBuilder(id.toString()).append('/');
        for (byte value : hash) {
            text.append(Character.forDigit((value & 255) >>> 4, 16));
            text.append(Character.forDigit(value & 15, 16));
        }
        return text.toString();
    }
}
