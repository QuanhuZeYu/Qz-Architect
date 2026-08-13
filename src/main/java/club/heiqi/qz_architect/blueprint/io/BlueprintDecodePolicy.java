package club.heiqi.qz_architect.blueprint.io;

/** Immutable inclusive resource limits required by every QZBP read operation. */
public final class BlueprintDecodePolicy {

    private final long maxDimension;
    private final long maxCellCount;
    private final long maxStringBytes;
    private final long maxTotalStringBytes;
    private final long maxTotalStates;
    private final long maxPropertiesPerState;
    private final long maxTotalProperties;
    private final long maxDiscreteYawSteps;

    private BlueprintDecodePolicy(Builder builder) {
        maxDimension = builder.maxDimension;
        maxCellCount = builder.maxCellCount;
        maxStringBytes = builder.maxStringBytes;
        maxTotalStringBytes = builder.maxTotalStringBytes;
        maxTotalStates = builder.maxTotalStates;
        maxPropertiesPerState = builder.maxPropertiesPerState;
        maxTotalProperties = builder.maxTotalProperties;
        maxDiscreteYawSteps = builder.maxDiscreteYawSteps;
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
            && maxDiscreteYawSteps == that.maxDiscreteYawSteps;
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
        private boolean hasMaxDimension;
        private boolean hasMaxCellCount;
        private boolean hasMaxStringBytes;
        private boolean hasMaxTotalStringBytes;
        private boolean hasMaxTotalStates;
        private boolean hasMaxPropertiesPerState;
        private boolean hasMaxTotalProperties;
        private boolean hasMaxDiscreteYawSteps;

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

        public BlueprintDecodePolicy build() {
            if (!hasMaxDimension
                || !hasMaxCellCount
                || !hasMaxStringBytes
                || !hasMaxTotalStringBytes
                || !hasMaxTotalStates
                || !hasMaxPropertiesPerState
                || !hasMaxTotalProperties
                || !hasMaxDiscreteYawSteps) {
                throw new IllegalStateException("All eight blueprint decode limits must be explicitly set");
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
