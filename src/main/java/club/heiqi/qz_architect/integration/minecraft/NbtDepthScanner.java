package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;

/**
 * 对未压缩 NBT 字节流（原版 {@code CompressedStreamTools.write(DataOutput)} 格式）做
 * 嵌套深度扫描。1.7.10 原版解码器只有 512 层硬编码检查，无法按服务器配置拒绝；
 * 本扫描器在把字节交给原版解析器之前用显式递归统计容器嵌套深度，超过
 * {@code maxNbtDepth} 即抛 {@link MalformedBlueprintException}。
 *
 * <p>深度语义：根 tag 为第 1 层；每进入一层 compound 子 tag 或 list 元素加 1 层。
 * 由于超过上限立即抛异常，递归深度被限制在 {@code maxNbtDepth + 2} 帧内，不会栈溢出。</p>
 */
final class NbtDepthScanner {

    private static final int TAG_END = 0;
    private static final int TAG_BYTE = 1;
    private static final int TAG_SHORT = 2;
    private static final int TAG_INT = 3;
    private static final int TAG_LONG = 4;
    private static final int TAG_FLOAT = 5;
    private static final int TAG_DOUBLE = 6;
    private static final int TAG_BYTE_ARRAY = 7;
    private static final int TAG_STRING = 8;
    private static final int TAG_LIST = 9;
    private static final int TAG_COMPOUND = 10;
    private static final int TAG_INT_ARRAY = 11;

    private final byte[] bytes;
    private final int maxDepth;
    private final String binding;
    private int offset;

    private NbtDepthScanner(byte[] bytes, int maxDepth, String binding) {
        this.bytes = bytes;
        this.maxDepth = maxDepth;
        this.binding = binding;
    }

    /**
     * 无来源信息的便捷入口：一律按运行态 {@code maxNbtDepth (值)} 来报。
     *
     * <p><b>当前生产路径已全部改走 {@link #requireDepth(byte[], int, String)}</b>（适配器的读入、写出与
     * 静态变换三处都会带上来源），本重载只剩测试直接压扫描器时使用。若限额来自固定实例构造器或调用方
     * 传参，请务必走带来源的重载——否则报错会指向一个对该次判定无效的键（独立审查实测过这条漏用：
     * 固定 {@code (8, …)} 的写出路径报 "bound by maxNbtDepth (8)"，而该键当时是 16）。</p>
     *
     * @param nbt      未压缩 NBT 字节
     * @param maxDepth 嵌套深度上限
     * @throws MalformedBlueprintException 超深或结构不合法
     */
    static void requireDepth(byte[] nbt, int maxDepth) throws MalformedBlueprintException {
        requireDepth(nbt, maxDepth,
            MinecraftTileEntityDataAdapter.RUNTIME_DEPTH_LIMIT_NAME + " (" + maxDepth + ")");
    }

    /**
     * 带来源的入口：报错点名<b>这个深度上限到底是谁给的</b>。
     *
     * <p>此前消息恒写 {@code "exceeds the server limit of N; lower maxNbtDepth"}，但 N 可能来自固定限额
     * 实例的构造器或调用方显式传参——那时"调 maxNbtDepth"这条指引对该次判定无效（独立审查实测：
     * 固定 {@code (8, 4096)} 且运行态深度 16 时，消息称 8 是 "server limit"）。</p>
     *
     * @param nbt      未压缩 NBT 字节
     * @param maxDepth 嵌套深度上限
     * @param binding  该上限的来源描述，直接进报错文案
     * @throws MalformedBlueprintException 超深或结构不合法
     */
    static void requireDepth(byte[] nbt, int maxDepth, String binding) throws MalformedBlueprintException {
        if (nbt == null || nbt.length == 0) {
            throw new MalformedBlueprintException("TileEntity NBT payload is empty");
        }
        if (maxDepth < 1) {
            throw new IllegalArgumentException("maxNbtDepth must be at least 1");
        }
        NbtDepthScanner scanner = new NbtDepthScanner(nbt, maxDepth, binding);
        scanner.scanRoot();
    }

    private void scanRoot() throws MalformedBlueprintException {
        int type = readByte();
        if (type == TAG_END) {
            throw new MalformedBlueprintException("TileEntity NBT root tag is empty");
        }
        readName();
        scanPayload(type, 1);
    }

    private void scanPayload(int type, int depth) throws MalformedBlueprintException {
        if (depth > maxDepth) {
            throw new MalformedBlueprintException(
                "TileEntity NBT nesting depth " + depth + " exceeds the depth limit of " + maxDepth
                    + " (bound by " + binding + "); lower that limit to tighten it or shrink the blueprint");
        }
        switch (type) {
            case TAG_BYTE:
                skip(1);
                return;
            case TAG_SHORT:
                skip(2);
                return;
            case TAG_INT:
            case TAG_FLOAT:
                skip(4);
                return;
            case TAG_LONG:
            case TAG_DOUBLE:
                skip(8);
                return;
            case TAG_BYTE_ARRAY:
                int byteArrayLength = readInt();
                requireNonNegativeLength(byteArrayLength);
                skip(byteArrayLength);
                return;
            case TAG_STRING:
                int stringLength = readUnsignedShort();
                skip(stringLength);
                return;
            case TAG_INT_ARRAY:
                int intArrayLength = readInt();
                requireNonNegativeLength(intArrayLength);
                skip(4L * intArrayLength);
                return;
            case TAG_LIST:
                scanList(depth);
                return;
            case TAG_COMPOUND:
                scanCompound(depth);
                return;
            default:
                throw new MalformedBlueprintException("TileEntity NBT contains an unknown tag type: " + type);
        }
    }

    private void scanList(int depth) throws MalformedBlueprintException {
        int elementType = readByte();
        int count = readInt();
        requireNonNegativeLength(count);
        if (elementType == TAG_END) {
            if (count != 0) {
                throw new MalformedBlueprintException("TileEntity NBT list has an invalid element type");
            }
            return;
        }
        for (int index = 0; index < count; index++) {
            scanPayload(elementType, depth + 1);
        }
    }

    private void scanCompound(int depth) throws MalformedBlueprintException {
        int type;
        while ((type = readByte()) != TAG_END) {
            readName();
            scanPayload(type, depth + 1);
        }
    }

    private int readByte() throws MalformedBlueprintException {
        if (offset >= bytes.length) {
            throw new MalformedBlueprintException("TileEntity NBT is truncated");
        }
        return bytes[offset++] & 0xFF;
    }

    private int readUnsignedShort() throws MalformedBlueprintException {
        if (offset + 2 > bytes.length) {
            throw new MalformedBlueprintException("TileEntity NBT is truncated");
        }
        int value = (bytes[offset] & 0xFF) << 8 | bytes[offset + 1] & 0xFF;
        offset += 2;
        return value;
    }

    private int readInt() throws MalformedBlueprintException {
        if (offset + 4 > bytes.length) {
            throw new MalformedBlueprintException("TileEntity NBT is truncated");
        }
        int value = (bytes[offset] & 0xFF) << 24
            | (bytes[offset + 1] & 0xFF) << 16
            | (bytes[offset + 2] & 0xFF) << 8
            | bytes[offset + 3] & 0xFF;
        offset += 4;
        return value;
    }

    private void readName() throws MalformedBlueprintException {
        int length = readUnsignedShort();
        skip(length);
    }

    private void skip(long amount) throws MalformedBlueprintException {
        if (amount < 0 || amount > bytes.length - offset) {
            throw new MalformedBlueprintException("TileEntity NBT is truncated");
        }
        offset += (int) amount;
    }

    private void requireNonNegativeLength(int length) throws MalformedBlueprintException {
        if (length < 0) {
            throw new MalformedBlueprintException("TileEntity NBT declares a negative collection length");
        }
    }
}
