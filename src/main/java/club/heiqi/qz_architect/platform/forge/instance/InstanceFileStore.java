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
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Type;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Phase;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Scan;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Display;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 整份轻量实例目录的当前事实快照。没有请求历史、未提交调整、扫描执行断点或虚构材料账目。 */
final class InstanceFileStore {
    private static final int LEGACY_MAGIC = 0x515A4931, CONTAINER_MAGIC=0x515A4932, MAGIC=0x515A4933;
    private final Path directory, file;
    private UUID snapshotRun;UUID snapshotRun(){return snapshotRun;}
    private final java.util.Map<UUID,club.heiqi.qz_architect.core.construction.RoundProgress> progress=new java.util.LinkedHashMap<>();
    java.util.Map<UUID,club.heiqi.qz_architect.core.construction.RoundProgress> progress(){return progress;}
    private final java.util.Map<UUID,MaterialContainer> containers=new java.util.LinkedHashMap<>();
    java.util.Map<UUID,MaterialContainer> containers(){return containers;}
    private final java.util.Map<UUID,Path> completed=new java.util.HashMap<>();
    Path completed(UUID id){return completed.get(id);}
    InstanceFileStore(Path directory) { this.directory=directory; file=directory.resolve("instances.dat"); }
    List<InstanceFacts> load() throws IOException {
        completed.clear();containers.clear();progress.clear();snapshotRun=null;
        List<InstanceFacts> facts = new ArrayList<>();
        java.io.InputStream bytes;
        try { bytes=Files.newInputStream(file); } catch (NoSuchFileException e) { return facts; }
        try (java.util.zip.CheckedInputStream checked=new java.util.zip.CheckedInputStream(bytes,new java.util.zip.CRC32());DataInputStream in = new DataInputStream(checked)) {
            int magic=in.readInt();boolean legacy=magic==LEGACY_MAGIC,construction=magic==MAGIC;if(!legacy&&!construction&&magic!=CONTAINER_MAGIC)throw new IOException("不支持的实例事实格式");
            if(construction)snapshotRun=uuid(in);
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
                club.heiqi.qz_architect.core.construction.ConstructionConfig config=construction?readConfig(in):club.heiqi.qz_architect.core.construction.ConstructionConfig.defaults();boolean build=construction&&in.readBoolean();UUID round=construction&&in.readBoolean()?uuid(in):null;long resultRevision=construction?in.readLong():0,rows=construction?in.readLong():0,done=construction?in.readLong():0;
                Scan saved=scan;
                if (phase == Phase.FIXED&&scan!=Scan.COMPLETE) scan=Scan.STOPPED;
                InstanceFacts restored=new InstanceFacts(id, owner, content, dimension, sx, sy, sz, Math.incrementExact(revision), type, phase,
                    scan, SpatialTransform.restore(sx, sy, sz, x, y, z, basis), display, opacity, "内容待校验",config,scan==Scan.COMPLETE&&build,false,false,scan==Scan.COMPLETE?round:null,scan==Scan.COMPLETE?resultRevision:0,scan==Scan.COMPLETE?rows:0,scan==Scan.COMPLETE?done:0,"");
                if(saved==Scan.COMPLETE){
                    Path result=findComplete(restored);
                    if(result!=null)completed.put(id,result);
                    else{
                        org.apache.logging.log4j.LogManager.getLogger("QzArchitect").warn("实例 {} 完成扫描结果缺失或不匹配，恢复为停止等待手动扫描",id);
                        // 先验证整份快照和完成节，再降级外部产物不可用；不能由外部缺失让合法库存无法恢复。
                    }
                }
                facts.add(restored);
            }
            if(legacy){if(in.read()!=-1)throw new IOException("旧实例事实尾随资料");}
            else{
                // 新格式必须带库存与整份CRC；不能把恰好截断在事实尾的损坏快照当成旧空容器。
                if(in.readInt()!=0x515A4331)throw new IOException("库存扩展格式无效");
                int containersCount=in.readInt();if(containersCount<0||containersCount>count)throw new IOException("库存实例数无效");java.util.Set<UUID> ids=new java.util.HashSet<>();for(InstanceFacts fact:facts)ids.add(fact.id);
                for(int n=0;n<containersCount;n++){UUID id=uuid(in);long revision=in.readLong(),entries=in.readLong();if(!ids.contains(id)||entries<0||entries>Files.size(file)||containers.containsKey(id))throw new IOException("库存归属或数量无效");java.util.Map<String,MaterialContainer.Entry> inventory=new java.util.LinkedHashMap<>();
                    for(long row=0;row<entries;row++){String key=in.readUTF(),identity=in.readUTF();int damage=in.readInt(),length=in.readInt();if(length<-1||length>Files.size(file))throw new IOException("库存标签长度无效");byte[] tag=null;if(length>=0){tag=new byte[length];in.readFully(tag);}long amount=in.readLong();if(tag!=null&&!java.util.Arrays.equals(tag,ForgeMaterialItems.canonicalTag(tag)))throw new IOException("库存标签不是规范NBT");if(!key.equals(ForgeMaterialItems.key(identity,damage,tag)))throw new IOException("库存精确身份校验失败");MaterialContainer.Key item=new MaterialContainer.Key(key,identity,damage,tag);if(inventory.put(key,new MaterialContainer.Entry(item,amount))!=null)throw new IOException("重复库存身份");}
                    containers.put(id,new MaterialContainer(revision,inventory));
                }
                if(construction){
                    if(in.readInt()!=0x515A5031)throw new IOException("缺少建造完成节");int size=in.readInt();if(size<0||size>count)throw new IOException("完成记录实例数无效");
                    for(int n=0;n<size;n++){UUID id=uuid(in),round=uuid(in);long rows=in.readLong(),revision=in.readLong(),done=in.readLong(),pages=in.readLong();InstanceFacts fact=null;for(InstanceFacts candidate:facts)if(candidate.id.equals(id))fact=candidate;
                        if(fact==null||fact.scan!=Scan.COMPLETE||!round.equals(fact.round)||fact.discoveredRows!=rows||fact.completedRows!=done||fact.resultRevision!=revision||pages<0||pages>Files.size(file)/Long.BYTES||progress.containsKey(id))throw new IOException("完成记录归属或数量无效");java.util.Map<Long,long[]> bits=new java.util.LinkedHashMap<>();
                        for(long p=0;p<pages;p++){long page=in.readLong();long[] words=new long[club.heiqi.qz_architect.core.construction.RoundProgress.WORDS];for(int w=0;w<words.length;w++)words[w]=in.readLong();if(bits.put(page,words)!=null)throw new IOException("重复完成页");}
                        progress.put(id,club.heiqi.qz_architect.core.construction.RoundProgress.restore(round,rows,revision,done,bits));
                    }
                    for(InstanceFacts fact:facts)if(fact.scan==Scan.COMPLETE&&fact.round!=null&&!progress.containsKey(fact.id))throw new IOException("完成扫描缺少本轮完成记录");
                }
                long checksum=checked.getChecksum().getValue();if(in.readLong()!=checksum)throw new IOException("实例库存快照CRC错误");if(in.read()!=-1)throw new IOException("实例库存尾随资料");
            }
        } catch (IllegalArgumentException | ArithmeticException e) { throw new IOException("实例事实文件无效", e); }
        for(int n=0;n<facts.size();n++){InstanceFacts f=facts.get(n);if(f.scan==Scan.COMPLETE&&!completed.containsKey(f.id)){facts.set(n,new InstanceFacts(f.id,f.owner,f.content,f.dimension,f.sizeX,f.sizeY,f.sizeZ,f.revision,f.type,f.phase,Scan.STOPPED,f.transform,f.display,f.opacity,f.contentProblem,f.construction,false,false,false,null,0,0,0,"本轮完成扫描产物不可用，请重新扫描"));progress.remove(f.id);}}
        return facts;
    }
    /** 只读最后成功事实对应的完成结果；流式校验每行和汇总，不删除未知旧任务文件。 */
    private Path findComplete(InstanceFacts facts){
        Path folder=directory.resolve("scan-results").resolve(facts.id.toString()),best=null;long revision=0;
        try(java.nio.file.DirectoryStream<Path> files=Files.newDirectoryStream(folder,"*.scan")){
            for(Path candidate:files){
                try(club.heiqi.qz_architect.storage.construction.ScanLedger.Reader reader=new club.heiqi.qz_architect.storage.construction.ScanLedger.Reader(candidate)){
                    if(facts.round!=null&&(!candidate.getFileName().toString().equals(facts.round+".scan")||reader.rows!=facts.discoveredRows))continue;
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
    private static club.heiqi.qz_architect.core.construction.ConstructionConfig readConfig(DataInputStream in)throws IOException{return new club.heiqi.qz_architect.core.construction.ConstructionConfig(value(SpatialTransform.Axis.values(),in.readUnsignedByte()),in.readBoolean(),in.readBoolean(),in.readBoolean(),in.readBoolean());}
    private static void writeConfig(DataOutputStream out,club.heiqi.qz_architect.core.construction.ConstructionConfig config)throws IOException{out.writeByte(config.axis.ordinal());out.writeBoolean(config.reverse);out.writeBoolean(config.chunkSlices);out.writeBoolean(config.force);out.writeBoolean(config.retainConnections);}
    private static <E> E value(E[] values, int ordinal) throws IOException {
        if (ordinal >= values.length) throw new IOException("非法实例枚举值"); return values[ordinal];
    }
    private static UUID uuid(DataInputStream in) throws IOException { return new UUID(in.readLong(), in.readLong()); }
    private static void uuid(DataOutputStream out, UUID id) throws IOException { out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits()); }
    void save(List<InstanceFacts> facts) throws IOException {save(facts,java.util.Collections.emptyMap());}
    void save(List<InstanceFacts> facts,java.util.Map<UUID,MaterialContainer> inventory) throws IOException {save(facts,inventory,java.util.Collections.emptyMap(),new UUID(0,0));}
    void save(List<InstanceFacts> facts,java.util.Map<UUID,MaterialContainer> inventory,java.util.Map<UUID,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot> progress,UUID run) throws IOException {
        Files.createDirectories(directory); Path temporary=directory.resolve("instances-" + UUID.randomUUID() + ".tmp");
        try {
            try (FileOutputStream bytes=new FileOutputStream(temporary.toFile()); java.util.zip.CheckedOutputStream checked=new java.util.zip.CheckedOutputStream(bytes,new java.util.zip.CRC32());DataOutputStream out=new DataOutputStream(checked)) {
                out.writeInt(MAGIC);uuid(out,run); out.writeInt(facts.size());
                for (InstanceFacts f : facts) {
                    uuid(out, f.id); uuid(out, f.owner); uuid(out, f.content.id); out.write(f.content.hash());
                    out.writeInt(f.dimension); out.writeLong(f.sizeX); out.writeLong(f.sizeY); out.writeLong(f.sizeZ); out.writeLong(f.revision);
                    out.writeByte(f.type.ordinal()); out.writeByte(f.phase.ordinal()); out.writeByte(f.scan.ordinal()); out.writeByte(f.display.ordinal());
                    out.writeFloat(f.opacity); out.writeLong(f.transform.anchor(SpatialTransform.Axis.X));
                    out.writeLong(f.transform.anchor(SpatialTransform.Axis.Y)); out.writeLong(f.transform.anchor(SpatialTransform.Axis.Z));
                    for (int axis : f.transform.basis()) out.writeByte(axis);
                    writeConfig(out,f.construction);boolean complete=f.scan==Scan.COMPLETE&&progress.containsKey(f.id);out.writeBoolean(complete&&f.buildOn);out.writeBoolean(complete);if(complete)uuid(out,f.round);out.writeLong(complete?f.resultRevision:0);out.writeLong(complete?f.discoveredRows:0);out.writeLong(complete?f.completedRows:0);
                }
                out.writeInt(0x515A4331);out.writeInt(inventory.size());for(java.util.Map.Entry<UUID,MaterialContainer> record:inventory.entrySet()){
                    uuid(out,record.getKey());MaterialContainer container=record.getValue();out.writeLong(container.revision());java.util.Map<String,MaterialContainer.Entry> entries=container.snapshot();out.writeLong(entries.size());
                    for(MaterialContainer.Entry entry:entries.values()){out.writeUTF(entry.item.key);out.writeUTF(entry.item.identity);out.writeInt(entry.item.damage);byte[] tag=entry.item.tag();out.writeInt(tag==null?-1:tag.length);if(tag!=null)out.write(tag);out.writeLong(entry.count);}
                }
                out.writeInt(0x515A5031);out.writeInt(progress.size());for(java.util.Map.Entry<UUID,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot> entry:progress.entrySet()){uuid(out,entry.getKey());club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot value=entry.getValue();uuid(out,value.round);out.writeLong(value.rows);out.writeLong(value.revision);out.writeLong(value.completed);java.util.Map<Long,long[]> pages=value.pages();out.writeLong(pages.size());for(java.util.Map.Entry<Long,long[]> page:pages.entrySet()){out.writeLong(page.getKey());for(long word:page.getValue())out.writeLong(word);}}
                long checksum=checked.getChecksum().getValue();out.writeLong(checksum);out.flush(); bytes.getFD().sync();
            }
            // 不能完成原子替换就报告失败，旧正式事实文件保留，不退化为先删后写。
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
}