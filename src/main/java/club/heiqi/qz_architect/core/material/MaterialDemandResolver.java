package club.heiqi.qz_architect.core.material;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;

/** 独立的语义到材料职责。贡献者只消费不可变语义，不接收世界 Actual 或建造 compare。
 * 能力须可在后台调用；行为变化须重新注册替换，注册版本是缓存失效依据。
 * 注册替换沿用 ContentRegistry 的 provider/replaces 冲突裁决。
 * 没有声明、语义不完整或需要此接口无法表达的物品数据时返回未解算，不能用空需求冒充。 */
public final class MaterialDemandResolver {
    public interface Capability { Resolution resolve(Unit unit) throws IOException; }
    public static final class Member {
        public final long x, y, z;
        public final String role;
        public final ContentRecord content;
        public Member(long x, long y, long z, String role, ContentRecord content) {
            this.x = x; this.y = y; this.z = z;
            this.role = Objects.requireNonNull(role); this.content = Objects.requireNonNull(content);
        }
    }
    public static final class Unit {
        public final ContentRecord content;
        public final List<Member> members;
        public Unit(ContentRecord content, List<Member> members) {
            this.content = Objects.requireNonNull(content);
            if (members.size() > 64) throw new IllegalArgumentException("材料语义组超过组成上限");
            this.members = Collections.unmodifiableList(new ArrayList<>(members));
        }
    }
    public static final class Resolution {
        public final List<MaterialDemand.Row> rows;
        public final boolean resolved;
        public Resolution(List<MaterialDemand.Row> rows, boolean resolved) {
            if (rows.size() > MaterialDemand.MAX_ROWS) throw new IllegalArgumentException("单个语义单元材料超过上限");
            ArrayList<MaterialDemand.Row> copy = new ArrayList<>(rows);
            for (MaterialDemand.Row row : copy) Objects.requireNonNull(row);
            this.rows = Collections.unmodifiableList(copy); this.resolved = resolved;
        }
        public static Resolution unresolved() { return new Resolution(Collections.emptyList(), false); }
        public static Resolution empty() { return new Resolution(Collections.emptyList(), true); }
        public static Resolution of(MaterialDemand.Row row) { return new Resolution(Collections.singletonList(row), true); }
    }
    private final ContentRegistry<Capability> registry = new ContentRegistry<>("material-demand");
    public void register(String partition, String identity, String provider, String replaces, Capability capability) {
        if (!ContentRecord.ENTRY.equals(partition) && !ContentRecord.COMPOSITE.equals(partition)
            && !ContentRecord.ANNEX.equals(partition) && !ContentRecord.ENTITY.equals(partition))
            throw new IllegalArgumentException("材料能力只解释正式主体、组合、附加项或实体语义");
        registry.register(partition + "/" + identity, provider, replaces, capability);
    }
    public long revision() { return registry.revision(); }
    public Snapshot snapshot() { return new Snapshot(registry.snapshot()); }
    public static final class Snapshot {
        public final long revision;
        private final ContentRegistry<Capability> registry;
        private Snapshot(ContentRegistry<Capability> registry) { this.registry = registry; revision = registry.revision(); }
        public Resolution resolve(Unit unit) throws IOException {
            Capability capability = registry.find(unit.content.ref.partition + "/" + unit.content.contract);
            return capability == null ? Resolution.unresolved() : Objects.requireNonNull(capability.resolve(unit));
        }
    }
}
