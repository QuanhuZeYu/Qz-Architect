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

/** 只保存蓝图实例的基本事实；不读取旧实例、库存或建造恢复记录。I/O 仅由后台调用。 */
final class SingleplayerBlueprintStore {
    private static final int MAGIC = 0x515A5350;
    private static final Map<Path, SingleplayerBlueprintStore> OWNERS = new HashMap<>();
    private final Path file;
    private boolean closed;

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
                InstanceFacts.Type type = InstanceFacts.Type.valueOf(in.readUTF());
                InstanceFacts.Phase phase = InstanceFacts.Phase.valueOf(in.readUTF());
                InstanceFacts.Scan scan = InstanceFacts.Scan.valueOf(in.readUTF());
                long x = in.readLong(), y = in.readLong(), z = in.readLong();
                int[] basis = {in.readInt(), in.readInt(), in.readInt()};
                InstanceFacts.Display display = InstanceFacts.Display.valueOf(in.readUTF());
                float opacity = in.readFloat();
                String problem = in.readBoolean() ? in.readUTF() : null;
                if (!ids.add(id)) throw new IOException("单人实例身份重复：" + id);
                if (phase != InstanceFacts.Phase.ADJUSTING || scan != InstanceFacts.Scan.NOT_REQUESTED)
                    throw new IOException("单人实例包含本轮不支持的阶段：" + id);
                values.add(new InstanceFacts(id, owner, new BlueprintIdentity(contentId, hash), dimension,
                    sx, sy, sz, revision, type, phase, scan,
                    SpatialTransform.restore(sx, sy, sz, x, y, z, basis), display, opacity, problem));
            }
            // 可选尾段只承载实例配置；旧文件到此结束时沿用默认值，不改写或丢弃既有实例。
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
                    values.set(i,new InstanceFacts(facts.id,facts.owner,facts.content,facts.dimension,facts.sizeX,facts.sizeY,facts.sizeZ,facts.revision,facts.type,facts.phase,facts.scan,facts.transform,facts.display,facts.opacity,facts.contentProblem,config,false,false,false,null,0,0,0,""));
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
                    out.writeUTF(f.type.name()); out.writeUTF(f.phase.name()); out.writeUTF(f.scan.name());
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
            // 新 Runtime 接管同一存档后，旧世界在途保存不能覆盖它；关闭也不再发起末次保存。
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
