package club.heiqi.qz_architect.platform.forge.instance;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Type;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Phase;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Scan;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Display;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 整份轻量实例目录的当前事实快照。没有请求历史、未提交调整、扫描执行断点或虚构材料账目。 */
final class InstanceFileStore {
    private static final int MAGIC = 0x515A4931;
    private final Path directory, file;
    InstanceFileStore(Path directory) { this.directory=directory; file=directory.resolve("instances.dat"); }
    List<InstanceFacts> load() throws IOException {
        List<InstanceFacts> facts = new ArrayList<>();
        java.io.InputStream bytes;
        try { bytes=Files.newInputStream(file); } catch (NoSuchFileException e) { return facts; }
        try (DataInputStream in = new DataInputStream(bytes)) {
            if (in.readInt() != MAGIC) throw new IOException("不支持的实例事实格式");
            int count=in.readInt();
            if (count < 0 || count > Files.size(file)) throw new IOException("非法实例记录数");
            for (int n=0; n<count; n++) {
                UUID id=uuid(in), owner=uuid(in), blueprint=uuid(in); byte[] hash=new byte[32]; in.readFully(hash);
                BlueprintIdentity content=new BlueprintIdentity(blueprint, hash);
                int dimension=in.readInt(); long sx=in.readLong(), sy=in.readLong(), sz=in.readLong(), revision=in.readLong();
                Type type=value(Type.values(), in.readUnsignedByte()); Phase phase=value(Phase.values(), in.readUnsignedByte());
                Scan scan=value(Scan.values(), in.readUnsignedByte()); Display display=value(Display.values(), in.readUnsignedByte());
                float opacity=in.readFloat(); long x=in.readLong(), y=in.readLong(), z=in.readLong();
                int[] basis={in.readByte(), in.readByte(), in.readByte()};
                // 尚未执行/未完成的扫描不在重启后自主恢复；FIXED 阶段仍永久保留。
                if ((phase == Phase.ADJUSTING) != (scan == Scan.NOT_REQUESTED)) throw new IOException("保存阶段与扫描事实矛盾");
                if (phase == Phase.FIXED) scan=Scan.STOPPED;
                facts.add(new InstanceFacts(id, owner, content, dimension, sx, sy, sz, Math.incrementExact(revision), type, phase,
                    scan, SpatialTransform.restore(sx, sy, sz, x, y, z, basis), display, opacity, "内容待校验"));
            }
            if (in.read() != -1) throw new IOException("实例事实文件有多余资料");
        } catch (IllegalArgumentException | ArithmeticException e) { throw new IOException("实例事实文件无效", e); }
        return facts;
    }
    private static <E> E value(E[] values, int ordinal) throws IOException {
        if (ordinal >= values.length) throw new IOException("非法实例枚举值"); return values[ordinal];
    }
    private static UUID uuid(DataInputStream in) throws IOException { return new UUID(in.readLong(), in.readLong()); }
    private static void uuid(DataOutputStream out, UUID id) throws IOException { out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits()); }
    void save(List<InstanceFacts> facts) throws IOException {
        Files.createDirectories(directory); Path temporary=directory.resolve("instances-" + UUID.randomUUID() + ".tmp");
        try {
            try (FileOutputStream bytes=new FileOutputStream(temporary.toFile()); DataOutputStream out=new DataOutputStream(bytes)) {
                out.writeInt(MAGIC); out.writeInt(facts.size());
                for (InstanceFacts f : facts) {
                    uuid(out, f.id); uuid(out, f.owner); uuid(out, f.content.id); out.write(f.content.hash());
                    out.writeInt(f.dimension); out.writeLong(f.sizeX); out.writeLong(f.sizeY); out.writeLong(f.sizeZ); out.writeLong(f.revision);
                    out.writeByte(f.type.ordinal()); out.writeByte(f.phase.ordinal()); out.writeByte(f.scan.ordinal()); out.writeByte(f.display.ordinal());
                    out.writeFloat(f.opacity); out.writeLong(f.transform.anchor(SpatialTransform.Axis.X));
                    out.writeLong(f.transform.anchor(SpatialTransform.Axis.Y)); out.writeLong(f.transform.anchor(SpatialTransform.Axis.Z));
                    for (int axis : f.transform.basis()) out.writeByte(axis);
                }
                out.flush(); bytes.getFD().sync();
            }
            // 不能完成原子替换就报告失败，旧正式事实文件保留，不退化为先删后写。
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
}
