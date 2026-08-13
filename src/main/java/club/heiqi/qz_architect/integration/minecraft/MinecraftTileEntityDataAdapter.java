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

/** 在 Minecraft NBT 与平台无关的 TileEntity bytes 之间转换。 */
public final class MinecraftTileEntityDataAdapter {

    private final int maxNbtDepth;
    private final int maxDecompressedBytes;

    public MinecraftTileEntityDataAdapter() {
        this(
            ServerPlacementConfig.getMaxNbtDepth(),
            ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
    }

    public MinecraftTileEntityDataAdapter(int maxNbtDepth, int maxDecompressedBytes) {
        if (maxNbtDepth < 1) {
            throw new IllegalArgumentException("maxNbtDepth must be at least 1");
        }
        if (maxDecompressedBytes < 1) {
            throw new IllegalArgumentException("maxDecompressedBytes must be at least 1");
        }
        this.maxNbtDepth = maxNbtDepth;
        this.maxDecompressedBytes = maxDecompressedBytes;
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
        NBTTagCompound nbt = decode(
            data,
            ServerPlacementConfig.getMaxNbtDepth(),
            ServerPlacementConfig.getMaxDecompressedTileEntityPayloadBytes());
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

    private NBTTagCompound decode(TileEntityData data) throws IOException {
        return decode(data, maxNbtDepth, maxDecompressedBytes);
    }

    /**
     * 受限解码：先把 payload 字节总量压入解压后字节上限（当前 QZBP wire 的 TE payload 为
     * 未压缩 NBT，上限即为 payload 长度；若未来 wire 引入压缩，此处在解压流上逐段计数），
     * 再做嵌套深度扫描，最后交给原版解析器。超限抛 {@link MalformedBlueprintException}。
     */
    private static NBTTagCompound decode(TileEntityData data, int maxNbtDepth, int maxDecompressedBytes)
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
