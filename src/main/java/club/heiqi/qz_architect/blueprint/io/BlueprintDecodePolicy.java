package club.heiqi.qz_architect.blueprint.io;

/** Immutable inclusive resource limits required by every QZBP read operation. */
public final class BlueprintDecodePolicy {

    /** 服务器安全设计拍板与保守校准值：九项限额的严格默认值（可经服务器配置放宽）。 */
    public static final long STRICT_MAX_DIMENSION = 512;
    public static final long STRICT_MAX_CELL_COUNT = 4096;
    public static final long STRICT_MAX_STRING_BYTES = 65536;
    public static final long STRICT_MAX_TOTAL_STRING_BYTES = 4L * 1024 * 1024;
    public static final long STRICT_MAX_TOTAL_STATES = 65536;
    public static final long STRICT_MAX_PROPERTIES_PER_STATE = 64;
    public static final long STRICT_MAX_TOTAL_PROPERTIES = 262144;
    public static final long STRICT_MAX_DISCRETE_YAW_STEPS = 64;
    public static final long STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES = 1024L * 1024;
    public static final long STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES = 4L * 1024 * 1024;

    private final long maxDimension;
    private final long maxCellCount;
    private final long maxStringBytes;
    private final long maxTotalStringBytes;
    private final long maxTotalStates;
    private final long maxPropertiesPerState;
    private final long maxTotalProperties;
    private final long maxDiscreteYawSteps;
    private final long maxTileEntityPayloadBytes;
    private final long maxDecompressedTileEntityPayloadBytes;

    private BlueprintDecodePolicy(Builder builder) {
        maxDimension = builder.maxDimension;
        maxCellCount = builder.maxCellCount;
        maxStringBytes = builder.maxStringBytes;
        maxTotalStringBytes = builder.maxTotalStringBytes;
        maxTotalStates = builder.maxTotalStates;
        maxPropertiesPerState = builder.maxPropertiesPerState;
        maxTotalProperties = builder.maxTotalProperties;
        maxDiscreteYawSteps = builder.maxDiscreteYawSteps;
        maxTileEntityPayloadBytes = builder.maxTileEntityPayloadBytes;
        maxDecompressedTileEntityPayloadBytes = builder.maxDecompressedTileEntityPayloadBytes;
    }

    public static BlueprintDecodePolicy permissive() {
        return builder()
            .maxDimension(Long.MAX_VALUE)
            .maxCellCount(Long.MAX_VALUE)
            .maxStringBytes(Long.MAX_VALUE)
            .maxTotalStringBytes(Long.MAX_VALUE)
            .maxTotalStates(Long.MAX_VALUE)
            .maxPropertiesPerState(Long.MAX_VALUE)
            .maxTotalProperties(Long.MAX_VALUE)
            .maxDiscreteYawSteps(Long.MAX_VALUE)
            .maxTileEntityPayloadBytes(Long.MAX_VALUE)
            .maxDecompressedTileEntityPayloadBytes(Long.MAX_VALUE)
            .build();
    }

    /** 多人服务器安全设计的严格默认限额；PlacementBlueprints 与服务器配置以此为基准。 */
    public static BlueprintDecodePolicy strictDefaults() {
        return builder()
            .maxDimension(STRICT_MAX_DIMENSION)
            .maxCellCount(STRICT_MAX_CELL_COUNT)
            .maxStringBytes(STRICT_MAX_STRING_BYTES)
            .maxTotalStringBytes(STRICT_MAX_TOTAL_STRING_BYTES)
            .maxTotalStates(STRICT_MAX_TOTAL_STATES)
            .maxPropertiesPerState(STRICT_MAX_PROPERTIES_PER_STATE)
            .maxTotalProperties(STRICT_MAX_TOTAL_PROPERTIES)
            .maxDiscreteYawSteps(STRICT_MAX_DISCRETE_YAW_STEPS)
            .maxTileEntityPayloadBytes(STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES)
            .maxDecompressedTileEntityPayloadBytes(STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES)
            .build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public long getMaxDimension() {
        return maxDimension;
    }

    public long getMaxCellCount() {
        return maxCellCount;
    }

    public long getMaxStringBytes() {
        return maxStringBytes;
    }

    public long getMaxTotalStringBytes() {
        return maxTotalStringBytes;
    }

    public long getMaxTotalStates() {
        return maxTotalStates;
    }

    public long getMaxPropertiesPerState() {
        return maxPropertiesPerState;
    }

    public long getMaxTotalProperties() {
        return maxTotalProperties;
    }

    public long getMaxDiscreteYawSteps() {
        return maxDiscreteYawSteps;
    }

    public long getMaxTileEntityPayloadBytes() {
        return maxTileEntityPayloadBytes;
    }

    public long getMaxDecompressedTileEntityPayloadBytes() {
        return maxDecompressedTileEntityPayloadBytes;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof BlueprintDecodePolicy)) {
            return false;
        }
        BlueprintDecodePolicy that = (BlueprintDecodePolicy) other;
        return maxDimension == that.maxDimension
            && maxCellCount == that.maxCellCount
            && maxStringBytes == that.maxStringBytes
            && maxTotalStringBytes == that.maxTotalStringBytes
            && maxTotalStates == that.maxTotalStates
            && maxPropertiesPerState == that.maxPropertiesPerState
            && maxTotalProperties == that.maxTotalProperties
            && maxDiscreteYawSteps == that.maxDiscreteYawSteps
            && maxTileEntityPayloadBytes == that.maxTileEntityPayloadBytes
            && maxDecompressedTileEntityPayloadBytes == that.maxDecompressedTileEntityPayloadBytes;
    }

    @Override
    public int hashCode() {
        int result = hashLong(maxDimension);
        result = 31 * result + hashLong(maxCellCount);
        result = 31 * result + hashLong(maxStringBytes);
        result = 31 * result + hashLong(maxTotalStringBytes);
        result = 31 * result + hashLong(maxTotalStates);
        result = 31 * result + hashLong(maxPropertiesPerState);
        result = 31 * result + hashLong(maxTotalProperties);
        result = 31 * result + hashLong(maxDiscreteYawSteps);
        result = 31 * result + hashLong(maxTileEntityPayloadBytes);
        result = 31 * result + hashLong(maxDecompressedTileEntityPayloadBytes);
        return result;
    }

    private static int hashLong(long value) {
        return (int) (value ^ value >>> 32);
    }

    public static final class Builder {

        private long maxDimension;
        private long maxCellCount;
        private long maxStringBytes;
        private long maxTotalStringBytes;
        private long maxTotalStates;
        private long maxPropertiesPerState;
        private long maxTotalProperties;
        private long maxDiscreteYawSteps;
        private long maxTileEntityPayloadBytes;
        private long maxDecompressedTileEntityPayloadBytes;
        private boolean hasMaxDimension;
        private boolean hasMaxCellCount;
        private boolean hasMaxStringBytes;
        private boolean hasMaxTotalStringBytes;
        private boolean hasMaxTotalStates;
        private boolean hasMaxPropertiesPerState;
        private boolean hasMaxTotalProperties;
        private boolean hasMaxDiscreteYawSteps;
        private boolean hasMaxTileEntityPayloadBytes;
        private boolean hasMaxDecompressedTileEntityPayloadBytes;

        private Builder() {}

        public Builder maxDimension(long value) {
            requireUnset(hasMaxDimension, "maxDimension");
            maxDimension = requireNonNegative(value, "maxDimension");
            hasMaxDimension = true;
            return this;
        }

        public Builder maxCellCount(long value) {
            requireUnset(hasMaxCellCount, "maxCellCount");
            maxCellCount = requireNonNegative(value, "maxCellCount");
            hasMaxCellCount = true;
            return this;
        }

        public Builder maxStringBytes(long value) {
            requireUnset(hasMaxStringBytes, "maxStringBytes");
            maxStringBytes = requireNonNegative(value, "maxStringBytes");
            hasMaxStringBytes = true;
            return this;
        }

        public Builder maxTotalStringBytes(long value) {
            requireUnset(hasMaxTotalStringBytes, "maxTotalStringBytes");
            maxTotalStringBytes = requireNonNegative(value, "maxTotalStringBytes");
            hasMaxTotalStringBytes = true;
            return this;
        }

        public Builder maxTotalStates(long value) {
            requireUnset(hasMaxTotalStates, "maxTotalStates");
            maxTotalStates = requireNonNegative(value, "maxTotalStates");
            hasMaxTotalStates = true;
            return this;
        }

        public Builder maxPropertiesPerState(long value) {
            requireUnset(hasMaxPropertiesPerState, "maxPropertiesPerState");
            maxPropertiesPerState = requireNonNegative(value, "maxPropertiesPerState");
            hasMaxPropertiesPerState = true;
            return this;
        }

        public Builder maxTotalProperties(long value) {
            requireUnset(hasMaxTotalProperties, "maxTotalProperties");
            maxTotalProperties = requireNonNegative(value, "maxTotalProperties");
            hasMaxTotalProperties = true;
            return this;
        }

        public Builder maxDiscreteYawSteps(long value) {
            requireUnset(hasMaxDiscreteYawSteps, "maxDiscreteYawSteps");
            maxDiscreteYawSteps = requireNonNegative(value, "maxDiscreteYawSteps");
            hasMaxDiscreteYawSteps = true;
            return this;
        }

        public Builder maxTileEntityPayloadBytes(long value) {
            requireUnset(hasMaxTileEntityPayloadBytes, "maxTileEntityPayloadBytes");
            maxTileEntityPayloadBytes = requireNonNegative(value, "maxTileEntityPayloadBytes");
            hasMaxTileEntityPayloadBytes = true;
            return this;
        }

        public Builder maxDecompressedTileEntityPayloadBytes(long value) {
            requireUnset(hasMaxDecompressedTileEntityPayloadBytes, "maxDecompressedTileEntityPayloadBytes");
            maxDecompressedTileEntityPayloadBytes = requireNonNegative(value, "maxDecompressedTileEntityPayloadBytes");
            hasMaxDecompressedTileEntityPayloadBytes = true;
            return this;
        }

        public BlueprintDecodePolicy build() {
            if (!hasMaxDimension
                || !hasMaxCellCount
                || !hasMaxStringBytes
                || !hasMaxTotalStringBytes
                || !hasMaxTotalStates
                || !hasMaxPropertiesPerState
                || !hasMaxTotalProperties
                || !hasMaxDiscreteYawSteps
                || !hasMaxTileEntityPayloadBytes
                || !hasMaxDecompressedTileEntityPayloadBytes) {
                throw new IllegalStateException("All ten blueprint decode limits must be explicitly set");
            }
            return new BlueprintDecodePolicy(this);
        }

        private static long requireNonNegative(long value, String name) {
            if (value < 0) {
                throw new IllegalArgumentException(name + " must be non-negative");
            }
            return value;
        }

        private static void requireUnset(boolean alreadySet, String name) {
            if (alreadySet) {
                throw new IllegalStateException(name + " may only be set once");
            }
        }
    }
}
