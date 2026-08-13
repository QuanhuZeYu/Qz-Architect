package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.Arrays;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

/** 多人服务器安全设计 N4.2：NBT 解压字节上限与嵌套深度限制的单元测试。 */
public class NbtDepthGuardTest {

    @Test
    public void scannerRejectsNestingBeyondTheConfiguredDepth() throws Exception {
        byte[] deep = encode(nestedCompound(30));

        assertThrows(MalformedBlueprintException.class, () -> NbtDepthScanner.requireDepth(deep, 16));
        NbtDepthScanner.requireDepth(deep, 32);
    }

    @Test
    public void scannerRejectsTruncatedAndUnknownTagPayloads() throws Exception {
        byte[] nbt = encode(nestedCompound(3));

        assertThrows(
            MalformedBlueprintException.class,
            () -> NbtDepthScanner.requireDepth(Arrays.copyOf(nbt, nbt.length - 4), 16));
        assertThrows(MalformedBlueprintException.class, () -> NbtDepthScanner.requireDepth(new byte[0], 16));
        assertThrows(
            MalformedBlueprintException.class,
            () -> NbtDepthScanner.requireDepth(new byte[] { 99, 0, 3, 'a', 'b', 'c' }, 16));
    }

    @Test
    public void adapterRejectsDeepNbtDuringValidate() throws Exception {
        TileEntityData data = new TileEntityData(encode(nestedCompound(30)));
        MinecraftTileEntityDataAdapter adapter = new MinecraftTileEntityDataAdapter(16, 1024 * 1024);

        assertThrows(MalformedBlueprintException.class, () -> adapter.validate(data));
    }

    @Test
    public void adapterRejectsPayloadsBeyondTheDecompressedLimit() throws Exception {
        TileEntityData data = new TileEntityData(encode(nestedCompound(3)));
        MinecraftTileEntityDataAdapter adapter = new MinecraftTileEntityDataAdapter(16, 8);

        assertThrows(MalformedBlueprintException.class, () -> adapter.validate(data));
    }

    @Test
    public void adapterAcceptsShallowNbtWithinLimits() throws Exception {
        NBTTagCompound nbt = nestedCompound(4);
        TileEntityData data = new TileEntityData(encode(nbt));
        MinecraftTileEntityDataAdapter adapter = new MinecraftTileEntityDataAdapter(16, 1024 * 1024);

        adapter.validate(data);
    }

    @Test
    public void constructorRejectsNonPositiveLimits() {
        assertThrows(IllegalArgumentException.class, () -> new MinecraftTileEntityDataAdapter(0, 1024));
        assertThrows(IllegalArgumentException.class, () -> new MinecraftTileEntityDataAdapter(16, 0));
    }

    private static NBTTagCompound nestedCompound(int depth) {
        NBTTagCompound root = new NBTTagCompound();
        NBTTagCompound cursor = root;
        for (int level = 1; level < depth; level++) {
            NBTTagCompound inner = new NBTTagCompound();
            cursor.setTag("n", inner);
            cursor = inner;
        }
        cursor.setString("leaf", "x");
        return root;
    }

    private static byte[] encode(NBTTagCompound nbt) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        CompressedStreamTools.write(nbt, output);
        output.flush();
        return bytes.toByteArray();
    }
}
