package club.heiqi.qz_architect.core.material;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.storage.ContentReader;

/**
 * 从不可变语义解算材料，世界 Actual 核对与建造 compare 归建造能力负责。
 * 能力支持后台调用，行为变化通过重新注册替换发布，缓存按注册版本失效。
 * 注册替换沿用 ContentRegistry 的 provider/replaces 冲突裁决。
 * 声明缺失或资料不足时返回未解算；平台可提供规范化不透明物品资料，核心保留精确变体。
 */
public final class MaterialDemandResolver {

    public interface Capability {

        Resolution resolve(Unit unit) throws IOException;

        /** 组成或来源附件依赖实际捕获位置，此类结果不能只按记录引用复用。 */
        default boolean positionDependent(ContentRecord record) throws IOException {
            return false;
        }

        default Resolution resolveAt(ContentReader reader, long x, long y, long z, Unit unit) throws IOException {
            return resolve(unit);
        }
    }

    public static final class Member {

        public final long x, y, z;
        public final String role;
        public final ContentRecord content;

        public Member(long x, long y, long z, String role, ContentRecord content) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.role = Objects.requireNonNull(role);
            this.content = Objects.requireNonNull(content);
        }
    }

    public static final class Unit {

        public final ContentRecord content;
        /** 已有能力的有界单次上下文；自由组合沿 Leaves 逐叶消费，不在此展开全树。 */
        public final List<Member> members;

        public Unit(ContentRecord content, List<Member> members) {
            this.content = Objects.requireNonNull(content);
            if (members.size() > 64) throw new IllegalArgumentException("材料语义组超过组成上限");
            this.members = Collections.unmodifiableList(new ArrayList<>(members));
        }
    }

    public interface LeafConsumer {

        void accept(Member member) throws IOException;
    }

    /** 材料与施工共用核心组成游标；COMPOSITE 只承载关系，实际叶才交给材料能力。 */
    public static final class Leaves implements AutoCloseable {

        private final ContentSemantics.Cursor cursor;

        private Leaves(ContentReader reader, ContentRecord root) {
            cursor = ContentSemantics.snapshot()
                .components(reader, root);
        }

        public boolean advance(long deadline, int maximum, long availableBytes, LeafConsumer consumer)
            throws IOException {
            return cursor.advance(deadline, maximum, availableBytes, (component, record) -> {
                if (!ContentRecord.COMPOSITE.equals(record.ref.partition))
                    consumer.accept(new Member(component.x, component.y, component.z, component.role, record));
            });
        }

        public long minimumBytes() {
            return cursor.minimumBytes();
        }

        @Override
        public void close() {
            cursor.close();
        }
    }

    public static final class Resolution {

        public final List<MaterialDemand.Row> rows;
        public final boolean resolved;

        public Resolution(List<MaterialDemand.Row> rows, boolean resolved) {
            if (rows.size() > MaterialDemand.MAX_ROWS) throw new IllegalArgumentException("单个语义单元材料超过上限");
            ArrayList<MaterialDemand.Row> copy = new ArrayList<>(rows);
            for (MaterialDemand.Row row : copy) Objects.requireNonNull(row);
            this.rows = Collections.unmodifiableList(copy);
            this.resolved = resolved;
        }

        public static Resolution unresolved() {
            return new Resolution(Collections.emptyList(), false);
        }

        public static Resolution empty() {
            return new Resolution(Collections.emptyList(), true);
        }

        public static Resolution of(MaterialDemand.Row row) {
            return new Resolution(Collections.singletonList(row), true);
        }
    }

    private final ContentRegistry<Capability> registry = new ContentRegistry<>("material-demand");

    public void register(String partition, String identity, String provider, String replaces, Capability capability) {
        if (!ContentRecord.ENTRY.equals(partition) && !ContentRecord.SOURCE.equals(partition)
            && !ContentRecord.COMPOSITE.equals(partition)
            && !ContentRecord.ANNEX.equals(partition)
            && !ContentRecord.ENTITY.equals(partition))
            throw new IllegalArgumentException("材料能力只解释主体、完整来源、组合、附加项或实体语义");
        registry.register(partition + "/" + identity, provider, replaces, capability);
    }

    public long revision() {
        return registry.revision();
    }

    public String provider(String partition, String contract) {
        return registry.provider(partition + "/" + contract);
    }

    public Snapshot snapshot() {
        return new Snapshot(registry.snapshot());
    }

    public static final class Snapshot {

        public final long revision;
        private final ContentRegistry<Capability> registry;

        private Snapshot(ContentRegistry<Capability> registry) {
            this.registry = registry;
            revision = registry.revision();
        }

        public Leaves leaves(ContentReader reader, ContentRecord root) {
            return new Leaves(reader, root);
        }

        /** 旧的一层组调用不能把尚未递归的子组合交给空 materials 并宣称精确。 */
        private static boolean incompleteGroup(Unit unit) {
            if (!ContentRecord.COMPOSITE.equals(unit.content.ref.partition)) return false;
            if (unit.members.isEmpty()) return true;
            for (Member member : unit.members)
                if (ContentRecord.COMPOSITE.equals(member.content.ref.partition)) return true;
            return false;
        }

        public boolean positionDependent(ContentRecord record) throws IOException {
            Capability capability = registry.find(record.ref.partition + "/" + record.contract);
            return capability != null && capability.positionDependent(record);
        }

        public Resolution resolveAt(ContentReader reader, long x, long y, long z, Unit unit) throws IOException {
            if (incompleteGroup(unit)) return Resolution.unresolved();
            Capability capability = registry.find(unit.content.ref.partition + "/" + unit.content.contract);
            return capability == null ? Resolution.unresolved()
                : Objects.requireNonNull(capability.resolveAt(reader, x, y, z, unit));
        }

        public Resolution resolve(Unit unit) throws IOException {
            if (incompleteGroup(unit)) return Resolution.unresolved();
            Capability capability = registry.find(unit.content.ref.partition + "/" + unit.content.contract);
            return capability == null ? Resolution.unresolved() : Objects.requireNonNull(capability.resolve(unit));
        }
    }
}
