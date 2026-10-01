package club.heiqi.qz_architect.blueprint.io;

/** Immutable inclusive resource limits required by every QZBP read operation. */
public final class BlueprintDecodePolicy {

    /**
     * 十项限额的<b>内置默认</b>：各项取配置层值域上限，即<b>默认不设卡</b>。
     *
     * <p>用户 2026-09-19 裁定：「默认下可创建大小 == 可放置大小，且都是几乎无上限水平」。此前这里是
     * 一组保守值（512 / 4096 / 65536 …），后果是<b>本地能创建、放到服务端却被拒</b>——实机日志里那条
     * {@code blueprint_too_large} 就是它。限额现在是<b>服主按需收紧的旋钮</b>，不再是默认闸门。</p>
     *
     * <p>两个 payload 键取 {@link Integer#MAX_VALUE} 而非 {@code Long.MAX_VALUE}：它们在配置层的值域
     * 上限就是 int 域（见 {@code QzArchitectConfigSchema}），再高没有落点。</p>
     *
     * <p><b>这不等于「没有资源约束」</b>：这些闸门守的是服务端从客户端收到的数据，超大蓝图会实打实占
     * 服务端内存。单机与自建服按需即可；公开服应调小这些键——它们全部运行态可调、立即生效。</p>
     */
    public static final long DEFAULT_MAX_DIMENSION = Long.MAX_VALUE;
    public static final long DEFAULT_MAX_CELL_COUNT = Long.MAX_VALUE;
    public static final long DEFAULT_MAX_STRING_BYTES = Long.MAX_VALUE;
    public static final long DEFAULT_MAX_TOTAL_STRING_BYTES = Long.MAX_VALUE;
    public static final long DEFAULT_MAX_TOTAL_STATES = Long.MAX_VALUE;
    public static final long DEFAULT_MAX_PROPERTIES_PER_STATE = Long.MAX_VALUE;
    public static final long DEFAULT_MAX_TOTAL_PROPERTIES = Long.MAX_VALUE;
    public static final long DEFAULT_MAX_DISCRETE_YAW_STEPS = Long.MAX_VALUE;
    public static final long DEFAULT_MAX_TILE_ENTITY_PAYLOAD_BYTES = Integer.MAX_VALUE;
    public static final long DEFAULT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES = Integer.MAX_VALUE;
    public static final long DEFAULT_MAX_MANIFEST_ENTRIES = Long.MAX_VALUE;

    public static final long DEFAULT_MAX_COMPONENTS_PER_POSITION = Integer.MAX_VALUE;
    public static final long DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES = Integer.MAX_VALUE;

    private final long maxComponentsPerPosition;
    private final long maxCellComponentPayloadBytes;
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
    private final long maxManifestEntries;

    private BlueprintDecodePolicy(Builder builder) {
        maxComponentsPerPosition = builder.maxComponentsPerPosition;
        maxCellComponentPayloadBytes = builder.maxCellComponentPayloadBytes;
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
        maxManifestEntries = builder.maxManifestEntries;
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
            .maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(Long.MAX_VALUE)
            .maxDecompressedTileEntityPayloadBytes(Long.MAX_VALUE)
            .maxManifestEntries(Long.MAX_VALUE)
            .build();
    }

    /**
     * 服务端<b>内置默认</b>限额（各项取 {@code DEFAULT_*} 常量，即默认不设卡）；
     * {@code PlacementBlueprints} 与服务器配置以此为基准。
     */
    public static BlueprintDecodePolicy defaultPolicy() {
        return builder()
            .maxDimension(DEFAULT_MAX_DIMENSION)
            .maxCellCount(DEFAULT_MAX_CELL_COUNT)
            .maxStringBytes(DEFAULT_MAX_STRING_BYTES)
            .maxTotalStringBytes(DEFAULT_MAX_TOTAL_STRING_BYTES)
            .maxTotalStates(DEFAULT_MAX_TOTAL_STATES)
            .maxPropertiesPerState(DEFAULT_MAX_PROPERTIES_PER_STATE)
            .maxTotalProperties(DEFAULT_MAX_TOTAL_PROPERTIES)
            .maxDiscreteYawSteps(DEFAULT_MAX_DISCRETE_YAW_STEPS)
            .maxComponentsPerPosition(BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION)
            .maxCellComponentPayloadBytes(BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES)
            .maxTileEntityPayloadBytes(DEFAULT_MAX_TILE_ENTITY_PAYLOAD_BYTES)
            .maxDecompressedTileEntityPayloadBytes(DEFAULT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES)
            .maxManifestEntries(DEFAULT_MAX_MANIFEST_ENTRIES)
            .build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 稳定规则签名使用完整限额，不以 hashCode 代替精确配置。 */
    public String semanticSignature() {
        return maxDimension + ":" + maxCellCount + ":" + maxStringBytes + ":" + maxTotalStringBytes + ":"
            + maxTotalStates + ":" + maxPropertiesPerState + ":" + maxTotalProperties + ":" + maxDiscreteYawSteps + ":"
            + maxTileEntityPayloadBytes + ":" + maxDecompressedTileEntityPayloadBytes + ":"
            + maxComponentsPerPosition + ":" + maxCellComponentPayloadBytes + ":" + maxManifestEntries;
    }

    public long getMaxComponentsPerPosition() { return maxComponentsPerPosition; }
    public long getMaxCellComponentPayloadBytes() { return maxCellComponentPayloadBytes; }

    /** 捕获、编码和解码共用，必须在复制集合或分配载荷前调用。 */
    public void requireComponentCount(long count) throws BlueprintTooLargeException {
        if (count < 0 || count > maxComponentsPerPosition) {
            throw new BlueprintTooLargeException("Components per position exceed decode policy");
        }
    }

    /** 一个 cell 的所有组件 payload 累加；字符串另受累计字符串预算约束。 */
    public long consumeCellComponentPayloadBytes(long current, long amount) throws BlueprintTooLargeException {
        if (amount < 0 || current < 0 || current > maxCellComponentPayloadBytes
            || amount > maxCellComponentPayloadBytes - current) {
            throw new BlueprintTooLargeException("Cell component payload bytes exceed decode policy");
        }
        return current + amount;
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

    public long getMaxManifestEntries() {
        return maxManifestEntries;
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
        return maxComponentsPerPosition == that.maxComponentsPerPosition
            && maxCellComponentPayloadBytes == that.maxCellComponentPayloadBytes
            && maxDimension == that.maxDimension
            && maxCellCount == that.maxCellCount
            && maxStringBytes == that.maxStringBytes
            && maxTotalStringBytes == that.maxTotalStringBytes
            && maxTotalStates == that.maxTotalStates
            && maxPropertiesPerState == that.maxPropertiesPerState
            && maxTotalProperties == that.maxTotalProperties
            && maxDiscreteYawSteps == that.maxDiscreteYawSteps
            && maxTileEntityPayloadBytes == that.maxTileEntityPayloadBytes
            && maxDecompressedTileEntityPayloadBytes == that.maxDecompressedTileEntityPayloadBytes
            && maxManifestEntries == that.maxManifestEntries;
    }

    @Override
    public int hashCode() {
        int result = hashLong(maxDimension);
        result = 31 * result + hashLong(maxComponentsPerPosition);
        result = 31 * result + hashLong(maxCellComponentPayloadBytes);
        result = 31 * result + hashLong(maxCellCount);
        result = 31 * result + hashLong(maxStringBytes);
        result = 31 * result + hashLong(maxTotalStringBytes);
        result = 31 * result + hashLong(maxTotalStates);
        result = 31 * result + hashLong(maxPropertiesPerState);
        result = 31 * result + hashLong(maxTotalProperties);
        result = 31 * result + hashLong(maxDiscreteYawSteps);
        result = 31 * result + hashLong(maxTileEntityPayloadBytes);
        result = 31 * result + hashLong(maxDecompressedTileEntityPayloadBytes);
        result = 31 * result + hashLong(maxManifestEntries);
        return result;
    }

    private static int hashLong(long value) {
        return (int) (value ^ value >>> 32);
    }

    public static final class Builder {

        private long maxComponentsPerPosition;
        private long maxCellComponentPayloadBytes;
        private boolean hasMaxComponentsPerPosition;
        private boolean hasMaxCellComponentPayloadBytes;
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
        private long maxManifestEntries;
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
        private boolean hasMaxManifestEntries;

        private Builder() {}

        public Builder maxComponentsPerPosition(long value) {
            requireUnset(hasMaxComponentsPerPosition, "maxComponentsPerPosition");
            maxComponentsPerPosition = requireNonNegative(value, "maxComponentsPerPosition");
            hasMaxComponentsPerPosition = true;
            return this;
        }

        public Builder maxCellComponentPayloadBytes(long value) {
            requireUnset(hasMaxCellComponentPayloadBytes, "maxCellComponentPayloadBytes");
            maxCellComponentPayloadBytes = requireNonNegative(value, "maxCellComponentPayloadBytes");
            hasMaxCellComponentPayloadBytes = true;
            return this;
        }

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

        public Builder maxManifestEntries(long value) {
            requireUnset(hasMaxManifestEntries, "maxManifestEntries");
            maxManifestEntries = requireNonNegative(value, "maxManifestEntries");
            hasMaxManifestEntries = true;
            return this;
        }

        public Builder maxDecompressedTileEntityPayloadBytes(long value) {
            requireUnset(hasMaxDecompressedTileEntityPayloadBytes, "maxDecompressedTileEntityPayloadBytes");
            maxDecompressedTileEntityPayloadBytes = requireNonNegative(value, "maxDecompressedTileEntityPayloadBytes");
            hasMaxDecompressedTileEntityPayloadBytes = true;
            return this;
        }

        public BlueprintDecodePolicy build() {
            if (!hasMaxComponentsPerPosition || !hasMaxCellComponentPayloadBytes
                || !hasMaxDimension
                || !hasMaxCellCount
                || !hasMaxStringBytes
                || !hasMaxTotalStringBytes
                || !hasMaxTotalStates
                || !hasMaxPropertiesPerState
                || !hasMaxTotalProperties
                || !hasMaxDiscreteYawSteps
                || !hasMaxTileEntityPayloadBytes
                || !hasMaxDecompressedTileEntityPayloadBytes
                || !hasMaxManifestEntries) {
                throw new IllegalStateException("All blueprint decode limits must be explicitly set");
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
