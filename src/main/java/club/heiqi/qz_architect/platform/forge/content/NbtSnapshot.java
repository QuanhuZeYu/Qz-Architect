package club.heiqi.qz_architect.platform.forge.content;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 仅解码已经由宿主线程序列化的独立资料，不创建或调用活跃 TileEntity/Entity。
 * 来源编码是 CompressedStreamTools.write 的未压缩根 compound，不能用 readCompressed。
 * 核心只接收标明格式的字节；NBT 字段含义仍由各专用适配解释。 */
public final class NbtSnapshot {
    public static final String DATA_TYPE = "minecraft:nbt";
    public static final String ENCODING = "uncompressed-root-compound";
    private NbtSnapshot() {}

    public static NBTTagCompound decode(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        NBTTagCompound tag = CompressedStreamTools.read(in);
        if (in.available() != 0) throw new IOException("独立NBT快照有尾随字节");
        return tag;
    }

    public static byte[] encode(NBTTagCompound tag) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CompressedStreamTools.write(tag, new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    public static byte[] remaining(byte[] bytes, String... explained) throws IOException {
        NBTTagCompound tag = decode(bytes);
        for (String field : explained) tag.removeTag(field);
        return encode(tag);
    }
    public static SemanticValue raw(byte[] bytes) {
        return SemanticValue.properties(
            SemanticValue.property("data_type", SemanticValue.text(DATA_TYPE)),
            SemanticValue.property("encoding", SemanticValue.text(ENCODING)),
            SemanticValue.property("raw", SemanticValue.bytes(bytes)));
    }
}
