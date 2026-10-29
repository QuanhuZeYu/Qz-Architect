package club.heiqi.qz_architect.platform.forge;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 后台负责蓝图实例事实与配置的文件 I/O；库存和作业进度由各自存储维护。 */
final class SingleplayerBlueprintStore {
    private static final int MAGIC = 0x515A5350;
    private static final Map<Path, SingleplayerBlueprintStore> OWNERS = new HashMap<>();
    private final Path file;
    private boolean closed;
    private final Map<UUID,StoredState> storedStates=new HashMap<>();
    private enum StoredType { SURVIVAL, CREATIVE }
    private enum StoredPhase { ADJUSTING, FIXED }
    private enum StoredScan { NOT_REQUESTED, AWAITING_IMPLEMENTATION, STOPPED, RUNNING, COMPLETE, FAILED, STOPPING }
    /** 既有格式中的扫描字段只在此原样保留，不进入当前实例事实或资格裁决。 */
    private static final class StoredState {
        final StoredType type;final StoredPhase phase;final StoredScan scan;
        StoredState(StoredType type,StoredPhase phase,StoredScan scan){
            if((phase==StoredPhase.ADJUSTING)!=(scan==StoredScan.NOT_REQUESTED))throw new IllegalArgumentException("实例阶段与扫描记录矛盾");
            this.type=type;this.phase=phase;this.scan=scan;
        }
    }

    SingleplayerBlueprintStore(Path root) {
        file = root.toAbsolutePath().normalize().resolve("singleplayer-instances.dat");
        synchronized (OWNERS) { OWNERS.put(file, this); }
    }

    List<InstanceFacts> load() throws IOException {
        List<InstanceFacts> values = new ArrayList<>();
        if (!Files.exists(file)) return values;
        Set<UUID> ids = new HashSet<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != MAGIC || in.readInt() != 1) throw new IOException("单人实例文件格式无效");
            int count = in.readInt();
            if (count < 0) throw new IOException("单人实例数量无效");
            for (int i = 0; i < count; i++) {
                UUID id = uuid(in), owner = uuid(in), contentId = uuid(in);
                byte[] hash = new byte[32]; in.readFully(hash);
                int dimension = in.readInt();
                long sx = in.readLong(), sy = in.readLong(), sz = in.readLong(), revision = in.readLong();
                StoredType type = StoredType.valueOf(in.readUTF());
                StoredPhase phase = StoredPhase.valueOf(in.readUTF());
                StoredScan scan = StoredScan.valueOf(in.readUTF());
                long x = in.readLong(), y = in.readLong(), z = in.readLong();
                int[] basis = {in.readInt(), in.readInt(), in.readInt()};
                InstanceFacts.Display display = InstanceFacts.Display.valueOf(in.readUTF());
                float opacity = in.readFloat();
                String problem = in.readBoolean() ? in.readUTF() : null;
                if (!ids.add(id)) throw new IOException("单人实例身份重复：" + id);
                storedStates.put(id,new StoredState(type,phase,scan));
                values.add(new InstanceFacts(id, owner, new BlueprintIdentity(contentId, hash), dimension,
                    sx, sy, sz, revision,
                    SpatialTransform.restore(sx, sy, sz, x, y, z, basis), display, opacity, problem));
            }
            // 可选尾段承载实例配置；缺少尾段的文件沿用默认配置，既有实例完整保留。
            int marker=in.read();
            if(marker!=-1) {
                if(marker!=0x51 || in.readUnsignedByte()!=0x5a || in.readUnsignedByte()!=0x43 || in.readUnsignedByte()!=0x46)
                    throw new IOException("单人实例配置尾段无效");
                if(in.readInt()!=values.size())throw new IOException("实例配置数量不一致");
                for(int i=0;i<values.size();i++) {
                    InstanceFacts facts=values.get(i);
                    if(!uuid(in).equals(facts.id))throw new IOException("实例配置身份不一致");
                    club.heiqi.qz_architect.core.construction.ConstructionConfig config=new club.heiqi.qz_architect.core.construction.ConstructionConfig(
                        SpatialTransform.Axis.valueOf(in.readUTF()),in.readBoolean(),in.readBoolean(),in.readBoolean(),in.readBoolean());
                    values.set(i,new InstanceFacts(facts.id,facts.owner,facts.content,facts.dimension,facts.sizeX,facts.sizeY,facts.sizeZ,facts.revision,facts.transform,facts.display,facts.opacity,facts.contentProblem,config));
                }
                if(in.read()!=-1)throw new IOException("单人实例文件存在多余数据");
            }
        } catch (IllegalArgumentException e) { throw new IOException("单人实例事实损坏", e); }
        return values;
    }

    void save(List<InstanceFacts> values) throws IOException {
        Files.createDirectories(file.getParent());
        Path staged = Files.createTempFile(file.getParent(), ".singleplayer-instances-", ".tmp");
        try {
            try (FileOutputStream bytes = new FileOutputStream(staged.toFile());
                 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(bytes))) {
                out.writeInt(MAGIC); out.writeInt(1); out.writeInt(values.size());
                for (InstanceFacts f : values) {
                    uuid(out, f.id); uuid(out, f.owner); uuid(out, f.content.id); out.write(f.content.hash());
                    out.writeInt(f.dimension);
                    out.writeLong(f.sizeX); out.writeLong(f.sizeY); out.writeLong(f.sizeZ); out.writeLong(f.revision);
                    StoredState stored=storedStates.get(f.id);
                    out.writeUTF(stored==null?StoredType.CREATIVE.name():stored.type.name());out.writeUTF(stored==null?StoredPhase.ADJUSTING.name():stored.phase.name());
                    out.writeUTF(stored==null?StoredScan.NOT_REQUESTED.name():stored.scan.name());
                    for (SpatialTransform.Axis axis : SpatialTransform.Axis.values()) out.writeLong(f.transform.anchor(axis));
                    for (int axis : f.transform.basis()) out.writeInt(axis);
                    out.writeUTF(f.display.name()); out.writeFloat(f.opacity);
                    out.writeBoolean(f.contentProblem != null); if (f.contentProblem != null) out.writeUTF(f.contentProblem);
                }
                out.writeInt(0x515a4346);out.writeInt(values.size());
                for(InstanceFacts f:values) {
                    uuid(out,f.id);out.writeUTF(f.construction.axis.name());out.writeBoolean(f.construction.reverse);
                    out.writeBoolean(f.construction.chunkSlices);out.writeBoolean(f.construction.force);out.writeBoolean(f.construction.retainConnections);
                }
                out.flush(); bytes.getFD().sync();
            }
            // 当前 Runtime 独占存档发布；接管或关闭使在途保存失效，关闭沿用已发布的实例事实。
            synchronized (OWNERS) {
                if (closed || OWNERS.get(file) != this) throw new IOException("单人实例会话已关闭或被替换");
                Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(staged); }
    }

    void close() {
        synchronized (OWNERS) {
            closed = true;
            if (OWNERS.get(file) == this) OWNERS.remove(file);
        }
    }
    private static UUID uuid(DataInputStream in) throws IOException { return new UUID(in.readLong(), in.readLong()); }
    private static void uuid(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits());
    }
}
