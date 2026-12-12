package club.heiqi.qz_architect.core.material;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.InitialContents;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpreter;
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

    /** 材料仍由原能力解算，选择器只决定对应目标单元的剩余口径。null 表示等待宿主观测。 */
    public interface Selection extends AutoCloseable {
        String key();
        default String basis() { return key(); }
        Resolution select(ContentReader reader, long x, long y, long z, Unit unit, Resolution full) throws IOException;
        default Resolution extra(Resolution full) { return full.rows.isEmpty() ? full : full.uncertain(); }
        default Resolution extra(ContentReader reader, ContentRecord record, Resolution full) throws IOException {
            return extra(full);
        }
        /** 已准备的来源目标和当前保留量；旧选择器继续沿原记录回调，新选择器据此共享正文和预算。 */
        default Resolution extra(ContentReader reader, Unit unit, Resolution full, long retainedBytes) throws IOException {
            return extra(reader, unit.content, full);
        }
        /** 显式允许完整校验后的恒空附件不构造正文；默认保留旧选择回调。 */
        default boolean acceptsEmptyAttachment(String contract) { return false; }
        default boolean waiting() { return false; }
        default Resolution poll() { return null; }
        default boolean pending() { return false; }
        /** 扫描完成后只保留快照失效依据，生命周期归缓存而非单次分页请求。 */
        default void finished() {}
        default boolean invalid() { return false; }
        club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking tracking();
        /** 单元已有异常执行事实，尚需所属观察系统确认真实剩余量。 */
        default long unverified() { return 0; }
        default long unloaded() { return 0; }
        default long conflicts() { return 0; }
        default long unsupported() { return 0; }
        @Override
        void close() throws IOException;
    }

    public interface Capability {

        /** 用途在受理时固定，后续解算直接消费已绑定能力。 */
        default Capability forConstruction(InitialContents contents) { return this; }

        Resolution resolve(Unit unit) throws IOException;

        /** 附件能力显式声明消费正式输入投影；来源格式映射继续归 InputMapper。 */
        default boolean requiresProjection() { return false; }

        /** 对所有合法正文均精确恒空，且不依赖解释、位置或正文校验之外的业务判断。 */
        default boolean alwaysEmpty() { return false; }

        static Capability empty() {
            return new Capability() {
                @Override
                public Resolution resolve(Unit unit) { return Resolution.empty(); }
                @Override
                public long resolutionBytes(Unit unit) { return 192; }
                @Override
                public boolean alwaysEmpty() { return true; }
            };
        }

        /** 材料解算含结果、规范化临时值及复制；-1沿旧能力合同租用单元剩余工作区，结果仍校验实际持有量。 */
        default long resolutionBytes(Unit unit) throws IOException {
            return -1;
        }

        /** 可选的当轮语义快照；声明后由有界准备方提供 Unit.target，能力直接消费解释结果。 */
        default Interpreter interpreter() {
            return null;
        }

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
        public final club.heiqi.qz_architect.core.construction.ConstructionData.Target target;

        public Unit(ContentRecord content, List<Member> members) {
            this(content, members, null);
        }

        public Unit(ContentRecord content, List<Member> members,
            club.heiqi.qz_architect.core.construction.ConstructionData.Target target) {
            this.target = target;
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

        private Leaves(ContentReader reader, ContentRecord root, ContentSemantics semantics) {
            cursor = semantics.components(reader, root);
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
        /** 已安装主体后仍需核对的附加语义；旧能力未声明拆分时保留全部需求。 */
        public final List<MaterialDemand.Row> additional;
        public final boolean separated;

        public Resolution(List<MaterialDemand.Row> rows, boolean resolved) {
            this(rows, resolved, null);
        }

        public Resolution(List<MaterialDemand.Row> rows, boolean resolved, List<MaterialDemand.Row> additional) {
            separated = additional != null;
            this.additional = additional == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(additional));
            if (rows.size() > MaterialDemand.MAX_ROWS) throw new IllegalArgumentException("单个语义单元材料超过上限");
            ArrayList<MaterialDemand.Row> copy = new ArrayList<>(rows);
            for (MaterialDemand.Row row : copy) Objects.requireNonNull(row);
            this.rows = Collections.unmodifiableList(copy);
            this.resolved = resolved;
        }

        /** rows和additional可共享同一Row，按值身份计一次；列表包装和引用分别计入。 */
        public long memoryBytes() {
            long bytes = 192L + 8L * (rows.size() + additional.size());
            java.util.Set<MaterialDemand.Row> values = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            values.addAll(rows);
            values.addAll(additional);
            for (MaterialDemand.Row row : values) bytes = Math.addExact(bytes, row.memoryBytes());
            return bytes;
        }

        public Resolution afterPlacement() {
            if (!separated) return rows.isEmpty() ? this : new Resolution(rows, false);
            return new Resolution(additional, resolved && additional.isEmpty(), additional);
        }

        public Resolution uncertain() {
            return new Resolution(rows, false, separated ? additional : null);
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
        return new Snapshot(registry.snapshot(), ContentSemantics.snapshot(), null);
    }

    public static final class Snapshot {

        public final long revision;
        private final ContentRegistry<Capability> registry;
        private final ContentSemantics defaultInterpreter;
        private final InitialContents contents;
        private final String cacheBasis;

        private Snapshot(ContentRegistry<Capability> registry, ContentSemantics defaultInterpreter,
            InitialContents contents) {
            this.registry = registry;
            this.defaultInterpreter = Objects.requireNonNull(defaultInterpreter);
            this.contents = contents;
            revision = registry.revision();
            cacheBasis = revision + ":" + (contents == null ? "source" : "initial-contents=" + contents.key());
        }

        /** 库预览保留原用途；施工只从本快照派生，不重新读取实时语义或材料注册表。 */
        public Snapshot forConstruction(InitialContents contents) {
            Objects.requireNonNull(contents);
            if (contents.equals(this.contents)) return this;
            return new Snapshot(registry.snapshot(capability -> capability.forConstruction(contents)),
                defaultInterpreter.forConstruction(contents), contents);
        }

        /** 注册版本与初装选择共同标识材料口径，旧用途的身份保持固定。 */
        public String cacheBasis() { return cacheBasis; }

        /** 旧材料能力的通用解释与材料注册表在受理时共同固定，后台扫描直接消费同一快照。 */
        public Interpreter defaultInterpreter() { return defaultInterpreter; }

        public Leaves leaves(ContentReader reader, ContentRecord root) {
            return new Leaves(reader, root, defaultInterpreter);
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

        public Interpreter interpreter(ContentRecord record) {
            Capability capability = registry.find(record.ref.partition + "/" + record.contract);
            return capability == null ? null : capability.interpreter();
        }

        /** 附件索引先判断能力归属，未声明的来源资料无需解码正文。 */
        public boolean supports(String partition, String contract) {
            return registry.find(partition + "/" + contract) != null;
        }

        public boolean emptyWithoutContent(String partition, String contract) {
            Capability capability = registry.find(partition + "/" + contract);
            return capability != null && capability.alwaysEmpty() && !capability.requiresProjection();
        }

        public boolean requiresProjection(ContentRecord record) {
            Capability capability = registry.find(record.ref.partition + "/" + record.contract);
            return capability != null && capability.requiresProjection();
        }

        public Resolution resolveAt(ContentReader reader, long x, long y, long z, Unit unit) throws IOException {
            if (incompleteGroup(unit)) return Resolution.unresolved();
            Capability capability = registry.find(unit.content.ref.partition + "/" + unit.content.contract);
            return capability == null ? Resolution.unresolved()
                : Objects.requireNonNull(capability.resolveAt(reader, x, y, z, unit));
        }

        public long resolutionBytes(Unit unit) throws IOException {
            Capability capability = registry.find(unit.content.ref.partition + "/" + unit.content.contract);
            long bytes = capability == null ? 192 : capability.resolutionBytes(unit);
            if (bytes < -1) throw new IllegalStateException("材料解算报价只能为-1或非负值");
            return bytes;
        }

        public Resolution resolve(Unit unit) throws IOException {
            if (incompleteGroup(unit)) return Resolution.unresolved();
            Capability capability = registry.find(unit.content.ref.partition + "/" + unit.content.contract);
            return capability == null ? Resolution.unresolved() : Objects.requireNonNull(capability.resolve(unit));
        }
    }
}
