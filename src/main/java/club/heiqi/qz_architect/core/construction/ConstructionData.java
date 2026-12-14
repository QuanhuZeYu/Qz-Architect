package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 内容安装、现场复核和材料结算共用的施工数据，与扫描作业生命周期无关。 */
public final class ConstructionData {

    private ConstructionData() {}

    public enum Status {
        SATISFIED,
        NEEDED,
        CONFLICT,
        UNSUPPORTED
    }

    public static final class Material {

        public final String identity;
        public final int damage;
        public final long count;
        private final byte[] data;

        public Material(String identity, int damage, long count) {
            this(identity, damage, count, null);
        }

        /** 与材料页、实例库存共用平台规范化的完整物品根资料。 */
        public Material(String identity, int damage, long count, byte[] data) {
            this.data = data == null ? null : data.clone();
            this.identity = Objects.requireNonNull(identity);
            this.damage = damage;
            this.count = count;
            if (count <= 0) throw new IllegalArgumentException("非法材料数量");
        }

        public byte[] data() { return data == null ? null : data.clone(); }

        /** 持有成本在值拥有者内部计量，报价不复制私有物品资料。 */
        public long memoryBytes() {
            return 64L + identity.length() * 2L + (data == null ? 0 : 32L + data.length);
        }
    }

    public static final class Result {

        public final Status status;
        public final Material material;
        public final String reason;

        public Result(Status status, Material material, String reason) {
            this.status = status;
            this.material = material;
            this.reason = reason;
        }

        public static Result of(Status status, String reason) {
            return new Result(status, null, reason);
        }
    }

    /** 内容声明有限邻域，目标准备负责按额度读取；选择仅消费蓝图事实。 */
    public interface Neighborhood {

        int size();

        int offset(int index, int axis);

        Target select(Target origin, List<Target> neighbors,
            club.heiqi.qz_architect.core.space.SpatialTransform transform);
    }

    /** 内容提供者共同解释来源与正式记录；返回值只含语义，不含宿主编码或来源正文。 */
    public interface Interpreter {

        /** 实例范围内解析蓝图的内部关系；不影响共享蓝图、现场观察或初装选项。 */
        default Interpreter forProjection(InstanceFacts instance) { return this; }

        /** 目标用途派生视图；现场解释继续使用原始完整快照。 */
        default Interpreter forConstruction(ConstructionConfig.InitialContents initialContents) { return this; }

        /** 将外来记录映射为通用正式合同；存储与施工只消费映射结果。 */
        default ContentRecord project(ContentRecord record, ContentRecord sourceContext) throws IOException {
            return record;
        }

        default Neighborhood neighborhood(Interpretation content) {
            return null;
        }

        Interpretation interpret(ContentRecord record, club.heiqi.qz_architect.core.space.SpatialTransform transform)
            throws IOException;

        default String sourceContract(ContentRecord record) {
            return null;
        }

        default boolean requiresSource(ContentRecord record) {
            return sourceContract(record) != null;
        }

        default Interpretation interpret(ContentRecord record, ContentRecord sourceContext,
            club.heiqi.qz_architect.core.space.SpatialTransform transform) throws IOException {
            return interpret(record, transform);
        }

        default long maximumInterpretationBytes() {
            return 16384;
        }

        default long interpretationBytes(ContentRecord record) throws IOException {
            return maximumInterpretationBytes();
        }
    }

    /** 同一用途共享的不可变配对规则。来源键用于相互确认，变换后的成员共同决定目标引用。 */
    public interface Pairing {
        boolean primary(String role);

        boolean pointsTo(SemanticValue local, SemanticValue peer);

        SemanticValue bind(SemanticValue target, SemanticValue peer);
    }

    public static final class Interpretation {

        public final String identity, role, problem;
        public final SemanticValue state;
        public final boolean tileEntity, dependent, hasCompanion;
        public final Pairing pairing;
        public final int companionX, companionY, companionZ;
        public final List<Material> materials, returned;
        /** 本地属性与姿态基底始终保留，宿主不能编码目标时不丢弃语义。 */
        public final SemanticValue localState, relations;
        private final int[] localBasis;
        public final List<club.heiqi.qz_architect.core.content.ContentComponent> components;
        public final boolean semanticComplete;
        /** 目标采用能力声明的部分姿态。只用于说明，不参加判等、持久化或缺口统计。 */
        public final boolean partialOrientation;

        public Interpretation(String identity, SemanticValue state, boolean tileEntity, List<Material> materials,
            List<Material> returned, String role, int[] companion, boolean dependent, String problem) {
            this(
                identity,
                state,
                tileEntity,
                materials,
                returned,
                role,
                companion,
                dependent,
                problem,
                state,
                new int[] { 1, 2, 3 },
                java.util.Collections.emptyList(),
                SemanticValue.properties(),
                state != null);
        }

        public Interpretation(String identity, SemanticValue state, boolean tileEntity, List<Material> materials,
            List<Material> returned, String role, int[] companion, boolean dependent, String problem,
            SemanticValue localState, int[] localBasis,
            List<club.heiqi.qz_architect.core.content.ContentComponent> components, SemanticValue relations,
            boolean semanticComplete) {
            this(identity, state, tileEntity, materials, returned, role, companion, dependent, problem,
                localState, localBasis, components, relations, semanticComplete, null);
        }

        public Interpretation(String identity, SemanticValue state, boolean tileEntity, List<Material> materials,
            List<Material> returned, String role, int[] companion, boolean dependent, String problem,
            SemanticValue localState, int[] localBasis,
            List<club.heiqi.qz_architect.core.content.ContentComponent> components, SemanticValue relations,
            boolean semanticComplete, Pairing pairing) {
            this(identity, state, tileEntity, materials, returned, role, companion, dependent, problem,
                localState, localBasis, components, relations, semanticComplete, pairing, false);
        }

        public Interpretation(String identity, SemanticValue state, boolean tileEntity, List<Material> materials,
            List<Material> returned, String role, int[] companion, boolean dependent, String problem,
            SemanticValue localState, int[] localBasis,
            List<club.heiqi.qz_architect.core.content.ContentComponent> components, SemanticValue relations,
            boolean semanticComplete, Pairing pairing, boolean partialOrientation) {
            if (pairing != null && companion == null) {
                throw new IllegalArgumentException("配对内容缺少来源格差");
            }
            this.partialOrientation = partialOrientation;
            this.pairing = pairing;
            this.identity = Objects.requireNonNull(identity);
            this.state = state;
            this.tileEntity = tileEntity;
            this.localState = localState;
            this.localBasis = localBasis.clone();
            this.components = java.util.Collections.unmodifiableList(new ArrayList<>(components));
            this.relations = Objects.requireNonNull(relations);
            this.semanticComplete = semanticComplete;
            this.materials = java.util.Collections.unmodifiableList(new ArrayList<>(materials));
            this.returned = java.util.Collections.unmodifiableList(new ArrayList<>(returned));
            this.role = role == null ? "" : role;
            this.hasCompanion = companion != null;
            this.companionX = companion == null ? 0 : companion[0];
            this.companionY = companion == null ? 0 : companion[1];
            this.companionZ = companion == null ? 0 : companion[2];
            this.dependent = dependent;
            this.problem = problem == null ? "" : problem;
        }

        public int[] localBasis() {
            return localBasis.clone();
        }

        public SemanticValue sourceRelations() {
            SemanticValue value = club.heiqi.qz_architect.core.content.SemanticFields.get(localState, "relations");
            return value == null ? SemanticValue.properties() : value;
        }

        public SemanticValue comparisonState() {
            return state == null || state.type != SemanticValue.Type.PROPERTIES ? state
                : club.heiqi.qz_architect.core.content.SemanticFields.without(
                    state,
                    "properties",
                    "relations",
                    "semantic_complete",
                    "structure",
                    "inventory",
                    "fluids",
                    "ordinary_inventory",
                    "inventory_external",
                    "record_item");
        }

        public Interpretation withProblem(String reason) {
            return copy(state, reason);
        }

        Interpretation bind(Interpretation peer) {
            return copy(Objects.requireNonNull(pairing.bind(state, peer.state)), problem);
        }

        private Interpretation copy(SemanticValue target, String reason) {
            return new Interpretation(identity, target, tileEntity, materials, returned, role,
                hasCompanion ? new int[] { companionX, companionY, companionZ } : null, dependent, reason,
                localState, localBasis, components, relations, semanticComplete, pairing, partialOrientation);
        }

        public boolean primary() {
            if (pairing != null) return pairing.primary(role);
            return !"upper".equals(role) && !"head".equals(role);
        }

        public boolean matchesCompanion(Interpretation other) {
            if (other == null || !hasCompanion || !other.hasCompanion || !identity.equals(other.identity)) return false;
            if (pairing != other.pairing) return false;
            if (pairing != null) {
                return semanticComplete && other.semanticComplete && primary() != other.primary()
                    && java.util.Arrays.equals(localBasis, other.localBasis)
                    && pairing.pointsTo(localState, other.localState)
                    && pairing.pointsTo(other.localState, localState);
            }
            if (("head".equals(role) && "foot".equals(other.role))
                || ("foot".equals(role) && "head".equals(other.role)))
                return Objects.equals(
                    state.propertyValues()
                        .get("facing"),
                    other.state.propertyValues()
                        .get("facing"));
            return ("upper".equals(role) && "lower".equals(other.role))
                || ("lower".equals(role) && "upper".equals(other.role));
        }

        /** 备料和施工按实际捕获坐标相互指认，缺件不视为空需求。 */
        public boolean matchesCompanion(Interpretation other, long dx, long dy, long dz) {
            return matchesCompanion(other) && dx == companionX
                && dy == companionY
                && dz == companionZ
                && -dx == other.companionX
                && -dy == other.companionY
                && -dz == other.companionZ;
        }

        public long memoryBytes() {
            long bytes = 192L + identity.length() * 2L
                + role.length() * 2L
                + (problem == null ? 0 : problem.length() * 2L);
            bytes = Math.addExact(bytes, 64L + components.size() * 64L);
            if (state != null) bytes = Math.addExact(bytes, state.memoryBytes());
            if (localState != null && localState != state) bytes = Math.addExact(bytes, localState.memoryBytes());
            bytes = Math.addExact(bytes, relations.memoryBytes());
            for (club.heiqi.qz_architect.core.content.ContentComponent component : components) bytes = Math
                .addExact(bytes, 64L + component.ref.partition.length() * 2L + component.role.length() * 2L);
            for (Material material : materials) bytes = Math.addExact(bytes, material.memoryBytes());
            for (Material material : returned) bytes = Math.addExact(bytes, material.memoryBytes());
            return bytes;
        }
    }

    public interface Capability {

        Result compare(ContentRecord target, Actual actual, Mode mode);
    }

    public static final class Target {
        /** 只有已配齐的从格由主格统一消费。缺件仍交由原有诊断链路。 */
        public boolean pairedSecondary() {
            return interpretation != null && interpretation.pairing != null && !interpretation.primary()
                && members.size() == 2 && interpretation.problem.isEmpty();
        }


        public final long x, y, z;
        public final RecordRef ref;
        /** 持有解析内容、来源坐标与实际捕获的格位成员，供安装与现场复核共享。 */
        public final ContentRecord content;
        public final List<Target> members;
        public final long semanticBytes;
        public final Interpretation interpretation;

        public Target(long x, long y, long z, RecordRef ref) {
            this(x, y, z, ref, null, java.util.Collections.emptyList());
        }

        public Target(long x, long y, long z, RecordRef ref, ContentRecord content, List<Target> members) {
            this(x, y, z, ref, content, members, 0);
        }

        public Target(long x, long y, long z, RecordRef ref, ContentRecord content, List<Target> members,
            long semanticBytes) {
            this(x, y, z, ref, content, members, semanticBytes, null);
        }

        public Target(long x, long y, long z, RecordRef ref, ContentRecord content, List<Target> members,
            long semanticBytes, Interpretation interpretation) {
            this.interpretation = interpretation;
            if (members.size() > 64) throw new IllegalArgumentException("安装组成员超限");
            this.x = x;
            this.y = y;
            this.z = z;
            this.ref = Objects.requireNonNull(ref);
            this.content = content;
            this.members = java.util.Collections.unmodifiableList(new ArrayList<>(members));
            this.semanticBytes = semanticBytes;
        }
    }

    public static final class Actual {

        public final Target target;
        public final String identity;
        public final SemanticValue state;
        public final boolean tileEntity;
        /** 同一 Source 内的原始观测凭证，用途限定为并发核对与诊断。 */
        public final int sourceToken;
        public final List<Actual> members;
        public final boolean solidSupport, replaceable;
        public final String problem;

        /** state 为 null 表示正式解释缺失；宿主未声明 replaceable 时按不可替换处理。 */
        public Actual(Target target, String identity, SemanticValue state, int sourceToken, boolean tileEntity,
            boolean solidSupport, List<Actual> members) {
            this(
                target,
                identity,
                state,
                sourceToken,
                tileEntity,
                solidSupport,
                members,
                false);
        }

        public Actual(Target target, String identity, SemanticValue state, int sourceToken, boolean tileEntity,
            boolean solidSupport, List<Actual> members, boolean replaceable) {
            this(target, identity, state, sourceToken, tileEntity, solidSupport, members, replaceable, "");
        }

        public Actual(Target target, String identity, SemanticValue state, int sourceToken, boolean tileEntity,
            boolean solidSupport, List<Actual> members, boolean replaceable, String problem) {
            this.problem = problem == null ? "" : problem;
            this.replaceable = replaceable && !tileEntity;
            this.target = target;
            this.identity = Objects.requireNonNull(identity);
            this.state = state;
            this.sourceToken = sourceToken;
            this.tileEntity = tileEntity;
            this.solidSupport = solidSupport;
            this.members = java.util.Collections.unmodifiableList(new ArrayList<>(members));
        }

        public long bytes() {
            long size = Math.addExact(target.semanticBytes, 224L + identity.length() * 2L);
            if (state != null) size = Math.addExact(size, state.memoryBytes());
            for (Actual member : members) size = Math.addExact(size, member.bytes());
            return size;
        }
    }

    public interface Source extends AutoCloseable {

        Actual read(Target target) throws IOException;

        /** 单个现场值的保守上界；平台注册表变化后，新用途重新声明。 */
        default long maximumCellBytes() {
            return 512;
        }

        @Override
        void close() throws IOException;
    }

    public static final class Prepared {

        public final List<Target> targets;
        public final long bytes, minimum;

        public Prepared(List<Target> targets, long bytes, long minimum) {
            this.targets = java.util.Collections.unmodifiableList(new ArrayList<>(targets));
            this.bytes = bytes;
            this.minimum = minimum;
        }
    }
}
