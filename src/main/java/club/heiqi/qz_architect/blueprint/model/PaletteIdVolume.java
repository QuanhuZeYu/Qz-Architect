package club.heiqi.qz_architect.blueprint.model;

import java.util.Arrays;

/** Immutable unsigned palette IDs backed directly by either bytes or shorts. */
public final class PaletteIdVolume {

    public static final int MAX_PALETTE_COUNT = 4097;

    private final int length;
    private final int paletteCount;
    private final byte[] byteIds;
    private final short[] shortIds;
    private final int hashCode;

    private PaletteIdVolume(int length, int paletteCount, byte[] byteIds, short[] shortIds) {
        this.length = length;
        this.paletteCount = paletteCount;
        this.byteIds = byteIds;
        this.shortIds = shortIds;
        int result = 31 * length + paletteCount;
        result = 31 * result + (byteIds == null ? 0 : Arrays.hashCode(byteIds));
        result = 31 * result + (shortIds == null ? 0 : Arrays.hashCode(shortIds));
        hashCode = result;
    }

    public int length() {
        return length;
    }

    public int getPaletteCount() {
        return paletteCount;
    }

    public boolean usesShortBacking() {
        return shortIds != null;
    }

    public int get(int index) {
        if (index < 0 || index >= length) {
            throw new IndexOutOfBoundsException("Palette ID index: " + index);
        }
        return byteIds != null ? byteIds[index] & 0xFF : shortIds[index] & 0xFFFF;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PaletteIdVolume)) {
            return false;
        }
        PaletteIdVolume that = (PaletteIdVolume) other;
        return length == that.length
            && paletteCount == that.paletteCount
            && Arrays.equals(byteIds, that.byteIds)
            && Arrays.equals(shortIds, that.shortIds);
    }

    @Override
    public int hashCode() {
        return hashCode;
    }

    public static final class Builder {

        private final int length;
        private final int paletteCount;
        private final byte[] byteIds;
        private final short[] shortIds;
        private int size;
        private boolean frozen;

        public Builder(int length, int paletteCount) {
            if (length < 0) {
                throw new IllegalArgumentException("Length must be non-negative");
            }
            if (paletteCount < 1 || paletteCount > MAX_PALETTE_COUNT) {
                throw new IllegalArgumentException("Palette count must be between 1 and " + MAX_PALETTE_COUNT);
            }
            this.length = length;
            this.paletteCount = paletteCount;
            if (paletteCount <= 256) {
                byteIds = new byte[length];
                shortIds = null;
            } else {
                byteIds = null;
                shortIds = new short[length];
            }
        }

        public Builder append(int id) {
            requireMutable();
            if (size == length) {
                throw new IllegalStateException("Palette ID volume is already full");
            }
            if (id < 0 || id >= paletteCount) {
                throw new IllegalArgumentException("Palette ID is outside the local palette: " + id);
            }
            if (byteIds != null) {
                byteIds[size] = (byte) id;
            } else {
                shortIds[size] = (short) id;
            }
            size++;
            return this;
        }

        public PaletteIdVolume freeze() {
            requireMutable();
            if (size != length) {
                throw new IllegalStateException("Palette ID volume must be completely filled before freeze");
            }
            frozen = true;
            return new PaletteIdVolume(length, paletteCount, byteIds, shortIds);
        }

        public int size() {
            return size;
        }

        private void requireMutable() {
            if (frozen) {
                throw new IllegalStateException("Palette ID volume builder is frozen");
            }
        }
    }
}
