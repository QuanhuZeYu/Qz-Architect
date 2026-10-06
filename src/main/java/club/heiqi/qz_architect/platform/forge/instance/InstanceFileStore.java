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
    private final java.util.Map<UUID,Path> completed=new java.util.HashMap<>();
    Path completed(UUID id){return completed.get(id);}
    InstanceFileStore(Path directory) { this.directory=directory; file=directory.resolve("instances.dat"); }
    List<InstanceFacts> load() throws IOException {
        completed.clear();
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
                Scan saved=scan;
                if (phase == Phase.FIXED&&scan!=Scan.COMPLETE) scan=Scan.STOPPED;
                InstanceFacts restored=new InstanceFacts(id, owner, content, dimension, sx, sy, sz, Math.incrementExact(revision), type, phase,
                    scan, SpatialTransform.restore(sx, sy, sz, x, y, z, basis), display, opacity, "内容待校验");
                if(saved==Scan.COMPLETE){
                    Path result=findComplete(restored);
                    if(result!=null)completed.put(id,result);
                    else{
                        org.apache.logging.log4j.LogManager.getLogger("QzArchitect").warn("实例 {} 完成扫描结果缺失或不匹配，恢复为停止等待手动扫描",id);
                        restored=new InstanceFacts(id,owner,content,dimension,sx,sy,sz,restored.revision,type,phase,Scan.STOPPED,restored.transform,display,opacity,"内容待校验");
                    }
                }
                facts.add(restored);
            }
            if (in.read() != -1) throw new IOException("实例事实文件有多余资料");
        } catch (IllegalArgumentException | ArithmeticException e) { throw new IOException("实例事实文件无效", e); }
        return facts;
    }
    /** 只读最后成功事实对应的完成结果；流式校验每行和汇总，不删除未知旧任务文件。 */
    private Path findComplete(InstanceFacts facts){
        Path folder=directory.resolve("scan-results").resolve(facts.id.toString()),best=null;long revision=0;
        try(java.nio.file.DirectoryStream<Path> files=Files.newDirectoryStream(folder,"*.scan")){
            for(Path candidate:files){
                try(club.heiqi.qz_architect.storage.construction.ScanLedger.Reader reader=new club.heiqi.qz_architect.storage.construction.ScanLedger.Reader(candidate)){
                    if(!reader.complete||!facts.id.equals(reader.instance)||!facts.content.equals(reader.content)||reader.revision>=facts.revision
                        ||reader.revision<=revision||reader.dimension!=facts.dimension||reader.type!=facts.type
                        ||reader.sizeX!=facts.sizeX||reader.sizeY!=facts.sizeY||reader.sizeZ!=facts.sizeZ
                        ||reader.bodyCells!=Math.multiplyExact(Math.multiplyExact(facts.sizeX,facts.sizeY),facts.sizeZ)
                        ||!java.util.Arrays.equals(reader.transform.basis(),facts.transform.basis()))continue;
                    boolean anchors=true;
                    for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())anchors&=reader.transform.anchor(axis)==facts.transform.anchor(axis);
                    if(!anchors)continue;
                    while(reader.next()!=null){/* Reader验证CRC、行数、分类及真实主体格位总量，绝不全量驻留。 */}
                    best=candidate.toAbsolutePath().normalize();revision=reader.revision;
                }catch(IOException|RuntimeException e){org.apache.logging.log4j.LogManager.getLogger("QzArchitect").warn("忽略实例扫描结果 {}：{}",candidate,e.toString());}
            }
        }catch(java.nio.file.NoSuchFileException e){return null;}
        catch(IOException|RuntimeException e){org.apache.logging.log4j.LogManager.getLogger("QzArchitect").warn("无法读取实例扫描结果 {}：{}",facts.id,e.toString());}
        return best;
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
