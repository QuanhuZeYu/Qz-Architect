package club.heiqi.qz_architect.integration.minecraft;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/**
 * 在 Minecraft NBT 与平台无关的 TileEntity bytes 之间转换。
 *
 * <p><b>限额按每次调用从运行态读取</b>（{@link ServerPlacementConfig} 的 {@code static volatile} 字段）：
 * 本类不把 {@code maxNbtDepth} / {@code maxDecompressedBytes} 存进字段。原因见该类 javadoc 的读取契约
 * ——存字段 = 构造期固化 = 指令改值后继续用旧值，把已经生效的改动静默变成「需重启」（用户 2026-09-17
 * 裁定：配置真源在运行内存，改完立即生效）。构造器仍接受显式值，用于需要「一次调用内一致」或测试固定的
 * 场景；显式值只作用于<b>本次构造的那一个实例</b>，不改变运行态。</p>
 */
public final class MinecraftTileEntityDataAdapter {

    private final int fixedMaxNbtDepth;
    private final int fixedMaxDecompressedBytes;

    /** 每次调用实时读运行态的适配器（仓内生产路径默认用这个）。 */
    public MinecraftTileEntityDataAdapter() {
        this.fixedMaxNbtDepth = 0;
        this.fixedMaxDecompressedBytes = 0;
    }

    /**
     * 固定限额的适配器：本次实例的所有调用都用给定值。
     *
     * @param maxNbtDepth          NBT 嵌套深度上限（≥1）
     * @param maxDecompressedBytes 单条 TE payload 的字节上限（≥1）
     * @throws IllegalArgumentException 任一参数小于 1
     */
    public MinecraftTileEntityDataAdapter(int maxNbtDepth, int maxDecompressedBytes) {
        if (maxNbtDepth < 1) {
            throw new IllegalArgumentException("maxNbtDepth must be at least 1");
        }
        if (maxDecompressedBytes < 1) {
            throw new IllegalArgumentException("maxDecompressedBytes must be at least 1");
        }
        this.fixedMaxNbtDepth = maxNbtDepth;
        this.fixedMaxDecompressedBytes = maxDecompressedBytes;
    }

    public TileEntityData capture(World world, int x, int y, int z) throws IOException {
        Objects.requireNonNull(world, "world");
        TileEntity tileEntity = world.getTileEntity(x, y, z);
        if (tileEntity == null) {
            return null;
        }
        NBTTagCompound nbt = new NBTTagCompound();
        tileEntity.writeToNBT(nbt);
        removeCoordinates(nbt);
        return new TileEntityData(encode(nbt));
    }

    public boolean matches(World world, int x, int y, int z, TileEntityData data) throws IOException {
        if (data == null) {
            return world.getTileEntity(x, y, z) == null;
        }
        TileEntity current = world.getTileEntity(x, y, z);
        if (current == null) {
            return false;
        }
        NBTTagCompound currentNbt = new NBTTagCompound();
        current.writeToNBT(currentNbt);
        removeCoordinates(currentNbt);
        return currentNbt.equals(decode(data));
    }

    public void validate(TileEntityData data) throws IOException {
        if (data != null) {
            decode(data);
        }
    }

    public boolean apply(World world, int x, int y, int z, TileEntityData data) throws IOException {
        if (data == null) {
            if (world.getTileEntity(x, y, z) != null) {
                world.removeTileEntity(x, y, z);
            }
            return world.getTileEntity(x, y, z) == null;
        }
        NBTTagCompound nbt = decode(data);
        nbt.setInteger("x", x);
        nbt.setInteger("y", y);
        nbt.setInteger("z", z);
        TileEntity tileEntity = world.getTileEntity(x, y, z);
        if (tileEntity == null) {
            tileEntity = TileEntity.createAndLoadEntity(nbt);
            if (tileEntity == null) {
                return false;
            }
            world.setTileEntity(x, y, z, tileEntity);
        } else {
            tileEntity.readFromNBT(nbt);
            tileEntity.validate();
        }
        tileEntity.markDirty();
        return matches(world, x, y, z, data);
    }

    static TileEntityData transformSkull(
        TileEntityData data,
        Integer sourceRotation,
        Integer targetRotation) throws IOException {
        if (data == null) {
            throw new IOException("Skull transform requires TileEntity NBT");
        }
        // 静态入口没有实例字段可用，故显式取一次运行态值；与实例路径同源同语义
        int[] limits = DecodeLimits.current();
        NBTTagCompound nbt = decodeWithin(data, limits[0], limits[1]);
        if (!nbt.hasKey("id", 8) || !"Skull".equals(nbt.getString("id"))
            || !nbt.hasKey("SkullType", 1) || !nbt.hasKey("Rot", 1)) {
            throw new IOException("Skull TileEntity NBT is missing its canonical fields");
        }
        int skullType = nbt.getByte("SkullType") & 255;
        int rotation = nbt.getByte("Rot") & 255;
        if (skullType > 4) {
            throw new IOException("Skull TileEntity NBT has an invalid type");
        }
        if (sourceRotation == null) {
            if (targetRotation != null) throw new IOException("Wall skull cannot transform into a floor skull");
            return data;
        }
        int expectedSource = sourceRotation.intValue();
        if (expectedSource < 0 || expectedSource > 15 || rotation != expectedSource) {
            throw new IOException("Skull semantic yaw does not match TileEntity rotation");
        }
        if (targetRotation == null) throw new IOException("Floor skull cannot transform into a wall skull");
        int target = targetRotation.intValue();
        if (target < 0 || target > 15) throw new IOException("Skull target rotation is outside 0..15");
        if (target == expectedSource) return data;
        nbt.setByte("Rot", (byte) target);
        return new TileEntityData(encode(nbt));
    }

    private static byte[] encode(NBTTagCompound nbt) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        CompressedStreamTools.write(nbt, output);
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * 本实例生效的限额：无参构造（生产路径）时每次调用实时读运行态，固定实例读构造期给定值。
     *
     * <p><b>每次调用各读一次</b>：不存在"同一次校验内冻结"的语义，也不该有——用户口径是改内存
     * 即生效，同一作业的前后两次调用取到不同限额是<b>预期行为</b>（设计稿 §4.3）。需要"一次调用内
     * 一致"的调用方自己取一次并向下传（见 {@link #validate(TileEntityData, int, int)}）。</p>
     *
     * @return 长度为 2 的数组：{@code [maxNbtDepth, maxDecompressedBytes]}
     */
    private int[] effectiveLimits() {
        if (fixedMaxNbtDepth > 0 && fixedMaxDecompressedBytes > 0) {
            return new int[] { fixedMaxNbtDepth, fixedMaxDecompressedBytes };
        }
        return DecodeLimits.current();
    }

    private NBTTagCompound decode(TileEntityData data) throws IOException {
        int[] limits = effectiveLimits();
        return decodeWithin(data, limits[0], limits[1]);
    }

    /**
     * 按<b>显式</b>限额校验并解析：用于「同一格内校验与比较/恢复必须同阈值」的调用方
     * （放置作业按格取一次运行态值后向下传）。
     *
     * @param data                 待校验的 TileEntity NBT
     * @param maxNbtDepth          NBT 嵌套深度上限
     * @param maxDecompressedBytes 单条 payload 字节上限
     * @throws IOException 超限或结构不合法
     */
    public void validate(TileEntityData data, int maxNbtDepth, int maxDecompressedBytes) throws IOException {
        if (data != null) {
            decodeWithin(data, maxNbtDepth, maxDecompressedBytes);
        }
    }

    /**
     * 受限解码：先把 payload 字节总量压入解压后字节上限（当前 QZBP wire 的 TE payload 为
     * 未压缩 NBT，上限即为 payload 长度；若未来 wire 引入压缩，此处在解压流上逐段计数），
     * 再做嵌套深度扫描，最后交给原版解析器。超限抛 {@link MalformedBlueprintException}。
     */
    private static NBTTagCompound decodeWithin(TileEntityData data, int maxNbtDepth, int maxDecompressedBytes)
        throws IOException {
        byte[] payload = data.getPayload();
        if (payload.length > maxDecompressedBytes) {
            throw new MalformedBlueprintException(
                "TileEntity NBT payload is " + payload.length + " bytes and exceeds the decompressed limit of "
                    + maxDecompressedBytes + "; lower maxDecompressedTileEntityPayloadBytes or shrink the blueprint");
        }
        NbtDepthScanner.requireDepth(payload, maxNbtDepth);
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload));
        NBTTagCompound nbt = CompressedStreamTools.read(input);
        if (input.read() != -1) {
            throw new IOException("TileEntity NBT has trailing bytes");
        }
        return nbt;
    }

    private static void removeCoordinates(NBTTagCompound nbt) {
        nbt.removeTag("x");
        nbt.removeTag("y");
        nbt.removeTag("z");
    }
}
