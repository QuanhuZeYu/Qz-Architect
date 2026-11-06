package club.heiqi.qz_architect.core.content;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.InitialContents;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;

/**
 * 蓝图的唯一语义解释入口。能力快照与宿主内容注册、NBT 和安装编码无关。
 * 来源输入映射先投影为同一正式记录，之后只消费正式字段；编码缺口不能改变这里的结果。
 */
public final class ContentSemantics implements ConstructionData.Interpreter {

    public interface Capability {

        Interpretation interpret(ContentRecord record) throws IOException;

        /** 输入映射后投影施工目标；重复投影须幂等，来源备份和现场值沿原合同保留。 */
        default SemanticValue constructionState(ContentSemantics context, String identity, SemanticValue state,
            InitialContents contents) throws IOException {
            return initialInventory(state, contents);
        }

        default ConstructionData.Neighborhood neighborhood(Interpretation content) {
            return null;
        }

        default SemanticValue transform(String identity, SemanticValue state, SpatialTransform transform)
            throws IOException {
            return club.heiqi.qz_architect.core.space.SpatialState.transform(state, transform);
        }

        default SemanticValue transform(ContentSemantics context, String identity, SemanticValue state,
            SpatialTransform transform) throws IOException {
            return transform(identity, state, transform);
        }

        default long maximumInterpretationBytes() {
            return 65536;
        }

        /** 提供者可按当前记录细化完整解释工作区；未声明的跨能力调用仍保留固定快照的全局上界。 */
        default long interpretationWorkspaceBytes(ContentSemantics context, ContentRecord record) {
            return context.maximumInterpretationBytes();
        }
    }

    public interface InputMapper {

        /** 固定本次用途可达的全部输入子能力；无可变子注册表的映射器可直接复用自身。 */
        default InputMapper snapshot() { return this; }

        /** 子能力变更时推进版本；固定视图返回取快照时的版本。 */
        default long revision() { return 0; }

        boolean accepts(ContentRecord record);

        default String sourceContract(ContentRecord record) {
            return null;
        }

        ContentRecord project(ContentRecord record, ContentRecord sourceContext) throws IOException;

        default boolean acceptsBudget(ContentRecord record) {
            return accepts(record);
        }

        default long projectedBytes(ContentRecord record) throws IOException {
            return record.value.memoryBytes();
        }

        /** 映射方拥有投影及其正式解释链；未知输出或外部能力沿原全局上界，不由输入同名能力猜测。 */
        default long interpretationWorkspaceBytes(ContentSemantics context, ContentRecord record) {
            return context.maximumInterpretationBytes();
        }
    }

    private static final ContentRegistry<Capability> LIVE = new ContentRegistry<>("semantic-content");
    private static final ContentRegistry<InputMapper> INPUTS = new ContentRegistry<>("content-input");
    private static final Set<String> NAMES = new LinkedHashSet<>(), INPUT_NAMES = new LinkedHashSet<>();
    private static final Set<Class<?>> INSTALLED_PROVIDERS = new HashSet<>();
    private static final Set<ClassLoader> INSTALLED_LOADERS = new HashSet<>();
    private static IllegalStateException providerFailure;
    private static boolean installingProviders;
    private static String installingProvider;
    private static List<Contribution<Capability>> pendingCapabilities;
    private static List<Contribution<InputMapper>> pendingInputs;
    private static long observedRegistrations = -1, publishedRevision;
    private static List<Long> observedInputRevisions = Collections.emptyList();
    private final ContentRegistry<Capability> registry;
    private final List<InputMapper> inputs;
    private final Set<String> names;
    private final long revision, interpretationBound;
    private final InitialContents initialContents;

    private ContentSemantics(ContentRegistry<Capability> registry, List<InputMapper> inputs, Set<String> names,
        long revision) {
        this(registry, inputs, names, revision, null);
    }

    private ContentSemantics(ContentRegistry<Capability> registry, List<InputMapper> inputs, Set<String> names,
        long revision, InitialContents initialContents) {
        this.initialContents = initialContents;
        this.registry = registry;
        this.inputs = Collections.unmodifiableList(inputs);
        this.names = Collections.unmodifiableSet(new LinkedHashSet<>(names));
        this.revision = revision;
        long maximum = 65536;
        for (String name : names) maximum = Math.max(
            maximum,
            registry.find(name)
                .maximumInterpretationBytes());
        this.interpretationBound = maximum;
    }

    public static synchronized void register(String identity, String provider, String replaces, Capability capability) {
        if (installingProviders) {
            // 同一提供者连续刷新尚未发布的能力时，保留原替换前驱，避免虚假的并行贡献。
            if (java.util.Objects.equals(provider, replaces)) {
                List<Contribution<Capability>> declared = new ArrayList<>();
                for (Contribution<Capability> contribution : pendingCapabilities)
                    if (contribution.identity.equals(identity)) declared.add(contribution);
                List<Contribution<Capability>> ordered = orderContributions(LIVE, declared);
                if (!ordered.isEmpty()) {
                    Contribution<Capability> previous = ordered.get(ordered.size() - 1);
                    if (previous.provider.equals(provider)) {
                        int index = pendingCapabilities.indexOf(previous);
                        pendingCapabilities.set(index, new Contribution<>(identity, provider, previous.replaces, capability, installingProvider));
                        return;
                    }
                }
            }
            pendingCapabilities.add(new Contribution<>(identity, provider, replaces, capability, installingProvider));
        } else {
            LIVE.register(identity, provider, replaces, capability);
            NAMES.add(identity);
        }
    }

    /** 无装配副作用的所有者观察；首次装配期间仅预览该身份已声明的替换链。 */
    public static synchronized String provider(String identity) {
        if (!installingProviders) return LIVE.provider(identity);
        List<Contribution<Capability>> declared = new ArrayList<>();
        for (Contribution<Capability> contribution : pendingCapabilities)
            if (contribution.identity.equals(identity)) declared.add(contribution);
        ContentRegistry<Capability> preview = LIVE.snapshot();
        for (Contribution<Capability> contribution : orderContributions(preview, declared))
            preview.register(contribution.identity, contribution.provider, contribution.replaces, contribution.capability);
        return preview.provider(identity);
    }

    public static synchronized void registerInput(String identity, String provider, String replaces,
        InputMapper mapper) {
        if (installingProviders) {
            pendingInputs.add(new Contribution<>(identity, provider, replaces, mapper, installingProvider));
        } else {
            INPUTS.register(identity, provider, replaces, mapper);
            INPUT_NAMES.add(identity);
        }
    }

    /** 默认使用宿主上下文 ClassLoader；须在首次快照前完成所有语义 Jar 的装配。 */
    public static synchronized void installProviders() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        installProviders(loader == null ? ContentSemanticsProvider.class.getClassLoader() : loader);
    }

    /** 同一提供者类型只安装一次；装配失败锁存，后续快照不得发布部分注册结果。 */
    public static synchronized void installProviders(ClassLoader loader) {
        if (providerFailure != null) throw providerFailure;
        if (installingProviders) {
            providerFailure = new IllegalStateException("语义提供者装配期间请求快照或递归装配：" + installingProvider);
            throw providerFailure;
        }
        java.util.Objects.requireNonNull(loader);
        if (INSTALLED_LOADERS.contains(loader)) return;
        installingProviders = true;
        pendingCapabilities = new ArrayList<>();
        pendingInputs = new ArrayList<>();
        Set<Class<?>> discovered = new HashSet<>();
        installingProvider = "ServiceLoader(" + loader + ")";
        try {
            for (ContentSemanticsProvider provider : ServiceLoader.load(ContentSemanticsProvider.class, loader)) {
                installingProvider = provider.getClass().getName();
                if (INSTALLED_PROVIDERS.contains(provider.getClass()) || !discovered.add(provider.getClass())) continue;
                provider.install();
                if (providerFailure != null) throw providerFailure;
            }
            // 两个职责先全部解析与验证，再统一更新正式注册表，发现顺序不决定替换前驱。
            List<Contribution<Capability>> capabilities = orderContributions(LIVE, pendingCapabilities);
            List<Contribution<InputMapper>> inputs = orderContributions(INPUTS, pendingInputs);
            applyContributions(LIVE, NAMES, capabilities);
            applyContributions(INPUTS, INPUT_NAMES, inputs);
            INSTALLED_PROVIDERS.addAll(discovered);
            INSTALLED_LOADERS.add(loader);
        } catch (RuntimeException | Error failure) {
            if (providerFailure == null) providerFailure = new IllegalStateException(
                "语义提供者装配失败：" + installingProvider, failure);
            throw providerFailure;
        } finally {
            pendingCapabilities = null;
            pendingInputs = null;
            installingProvider = null;
            installingProviders = false;
        }
    }

    /** 贡献队列只服务于本次装配；能力及版本的正式归属始终是 ContentRegistry。 */
    private static final class Contribution<T> {

        final String identity, provider, replaces, source;
        final T capability;

        Contribution(String identity, String provider, String replaces, T capability, String source) {
            this.identity = java.util.Objects.requireNonNull(identity);
            this.provider = java.util.Objects.requireNonNull(provider);
            this.replaces = replaces;
            this.capability = java.util.Objects.requireNonNull(capability);
            this.source = source;
        }

        @Override
        public String toString() {
            return source + "[provider=" + provider + ", replaces=" + replaces + "]";
        }
    }

    private static <T> List<Contribution<T>> orderContributions(ContentRegistry<T> registry,
        List<Contribution<T>> contributions) {
        ContentRegistry<T> preview = registry.snapshot();
        Map<String, List<Contribution<T>>> groups = new LinkedHashMap<>();
        for (Contribution<T> contribution : contributions)
            groups.computeIfAbsent(contribution.identity, key -> new ArrayList<>()).add(contribution);
        List<Contribution<T>> ordered = new ArrayList<>();
        for (Map.Entry<String, List<Contribution<T>>> group : groups.entrySet()) {
            String identity = group.getKey(), initial = preview.provider(identity);
            List<Contribution<T>> remaining = new ArrayList<>(group.getValue());
            Set<String> known = new HashSet<>(), applied = new HashSet<>();
            if (initial != null) {
                known.add(initial);
                applied.add(initial);
            }
            for (Contribution<T> contribution : remaining) known.add(contribution.provider);
            while (!remaining.isEmpty()) {
                String current = preview.provider(identity);
                Contribution<T> next = null;
                for (Contribution<T> contribution : remaining)
                    if (java.util.Objects.equals(current, contribution.replaces)) {
                        if (next != null) throw contributionFailure(registry, identity,
                            "同一替换前驱存在并行贡献，当前提供者=" + current, group.getValue());
                        next = contribution;
                    }
                if (next == null) {
                    String reason = "替换链成环";
                    for (Contribution<T> contribution : remaining) {
                        if (contribution.replaces != null && !known.contains(contribution.replaces)) {
                            reason = "替换目标不存在：" + contribution.replaces;
                            break;
                        }
                        if (contribution.replaces == null || applied.contains(contribution.replaces))
                            reason = "替换前驱已由其他贡献接管，当前提供者=" + current;
                    }
                    throw contributionFailure(registry, identity, reason, group.getValue());
                }
                preview.register(next.identity, next.provider, next.replaces, next.capability);
                ordered.add(next);
                applied.add(next.provider);
                remaining.remove(next);
            }
        }
        return ordered;
    }

    private static IllegalArgumentException contributionFailure(ContentRegistry<?> registry, String identity,
        String reason, List<?> contributions) {
        return new IllegalArgumentException("语义贡献装配失败：" + registry.responsibility + "/" + identity
            + "，" + reason + "，提供者=" + contributions);
    }

    private static <T> void applyContributions(ContentRegistry<T> registry, Set<String> names,
        List<Contribution<T>> contributions) {
        for (Contribution<T> contribution : contributions) {
            registry.register(contribution.identity, contribution.provider, contribution.replaces, contribution.capability);
            names.add(contribution.identity);
        }
    }

    public static synchronized long currentRevision() {
        installProviders();
        List<InputMapper> inputs = new ArrayList<>();
        for (String name : INPUT_NAMES) inputs.add(INPUTS.find(name));
        return revision(Math.addExact(LIVE.revision(), INPUTS.revision()), inputs);
    }

    private static long revision(long registrations, List<InputMapper> inputs) {
        List<Long> revisions = new ArrayList<>();
        for (InputMapper input : inputs) revisions.add(input.revision());
        // 比较版本元组后发布序号，避免替换mapper时子版本归零与注册增量相抵。
        if (registrations != observedRegistrations || !revisions.equals(observedInputRevisions)) {
            publishedRevision = Math.incrementExact(publishedRevision);
            observedRegistrations = registrations;
            observedInputRevisions = revisions;
        }
        return publishedRevision;
    }

    public static synchronized ContentSemantics snapshot() {
        installProviders();
        ContentRegistry<Capability> registry = LIVE.snapshot();
        List<InputMapper> inputs = new ArrayList<>();
        for (String name : INPUT_NAMES) inputs.add(java.util.Objects.requireNonNull(INPUTS.find(name).snapshot()));
        long revision = revision(Math.addExact(registry.revision(), INPUTS.revision()), inputs);
        return new ContentSemantics(registry, inputs, NAMES, revision);
    }

    @Override
    public ContentSemantics forConstruction(InitialContents contents) {
        return new ContentSemantics(registry, inputs, names, revision, java.util.Objects.requireNonNull(contents));
    }

    public long revision() {
        return revision;
    }

    public Set<String> identities() {
        return names;
    }

    /** 宿主只按所属业务快照组合能力，不回读实时注册表。 */
    public Capability capability(String identity) { return registry.find(identity); }

    @Override
    public long maximumInterpretationBytes() {
        return interpretationBound;
    }

    @Override
    public long interpretationBytes(ContentRecord record) throws IOException {
        InputMapper actual = inputMapper(record);
        try {
            long workspace = maximumInterpretationBytes();
            // 组成解释会遍历多个能力；普通记录只由实际映射方或正式能力细化自己的调用链。
            if (!ContentRecord.COMPOSITE.equals(record.ref.partition)) {
                Capability capability = registry.find(record.contract);
                if (actual != null) workspace = actual.interpretationWorkspaceBytes(this, record);
                else if (capability != null) workspace = capability.interpretationWorkspaceBytes(this, record);
            }
            if (workspace < 0) throw new IllegalStateException("内容解释工作区声明不能为负：" + record.ref
                + " contract=" + record.contract + " mapper=" + (actual == null ? "null" : actual.getClass().getName()));
            return Math.addExact(workspace, projectedDataBytes(record, actual));
        } catch (ArithmeticException overflow) {
            throw new IllegalStateException("内容解释额度溢出：" + record.ref + " contract=" + record.contract, overflow);
        }
    }

    /** 仅返回投影资料的8倍线性包络，不含固定工作区；供另行声明工作区的业务直接复用。 */
    public long projectedDataBytes(ContentRecord record) throws IOException {
        return projectedDataBytes(record, inputMapper(record));
    }

    private InputMapper inputMapper(ContentRecord record) {
        for (InputMapper input : inputs) if (input.accepts(record)) return input;
        return null;
    }

    private long projectedDataBytes(ContentRecord record, InputMapper actual) throws IOException {
        try {
            long source = record.value.memoryBytes();
            InputMapper budget = null;
            for (InputMapper input : inputs) if (input.acceptsBudget(record)) {
                budget = input;
                break;
            }
            if (budget != null) source = Math.max(source, projectedSourceBytes(record, budget));
            // 预算广匹配可以先于实际映射方；两者各声明自己的投影包络，同一实例不重复扫描。
            if (actual != null && actual != budget) source = Math.max(source, projectedSourceBytes(record, actual));
            return Math.multiplyExact(8L, source);
        } catch (ArithmeticException overflow) {
            throw new IllegalStateException("内容投影资料额度溢出：" + record.ref + " contract=" + record.contract, overflow);
        }
    }

    private static long projectedSourceBytes(ContentRecord record, InputMapper input) throws IOException {
        long bytes = input.projectedBytes(record);
        if (bytes < 0) throw new IllegalStateException("输入投影资料声明不能为负：" + record.ref
            + " contract=" + record.contract + " mapper=" + input.getClass().getName());
        return bytes;
    }

    @Override
    public ContentRecord project(ContentRecord record, ContentRecord sourceContext) throws IOException {
        ContentRecord formal = record;
        for (InputMapper input : inputs) if (input.accepts(record)) {
            formal = input.project(record, sourceContext);
            break;
        }
        if (initialContents == null) return formal;
        Capability capability = registry.find(formal.contract);
        SemanticValue state = capability == null ? initialInventory(formal.value, initialContents)
            : capability.constructionState(this, formal.contract, formal.value, initialContents);
        if (state == null) throw new IOException("施工目标投影没有交付正式状态：" + formal.contract);
        return state == formal.value ? formal : new ContentRecord(formal.ref, formal.contract, state);
    }

    private static SemanticValue initialInventory(SemanticValue state, InitialContents contents) {
        if (contents.inventory || state == null || state.type != SemanticValue.Type.PROPERTIES) return state;
        if (SemanticFields.get(state, "inventory") == null && SemanticFields.get(state, "ordinary_inventory") == null
            && SemanticFields.get(state, "record_item") == null) return state;
        return SemanticFields.without(state, "inventory", "ordinary_inventory", "record_item");
    }

    @Override
    public String sourceContract(ContentRecord record) {
        for (InputMapper input : inputs) if (input.accepts(record)) return input.sourceContract(record);
        return null;
    }

    @Override
    public ConstructionData.Neighborhood neighborhood(Interpretation content) {
        Capability capability = registry.find(content.identity);
        return capability == null ? null : capability.neighborhood(content);
    }

    @Override
    public Interpretation interpret(ContentRecord record, SpatialTransform transform) throws IOException {
        return interpret(record, null, transform);
    }

    @Override
    public Interpretation interpret(ContentRecord record, ContentRecord sourceContext, SpatialTransform transform)
        throws IOException {
        ContentRecord formal = project(record, sourceContext);
        if (ContentRecord.ENTITY.equals(formal.ref.partition) && registry.find(formal.contract) == null) return entity(formal, transform);
        if (ContentRecord.COMPOSITE.equals(formal.ref.partition)) return transform(composite(formal), transform);
        Capability capability = registry.find(formal.contract);
        SemanticValue savedBasis = SemanticFields.get(formal.value, "local_basis");
        int[] basis = savedBasis == null ? new int[] { 1, 2, 3 } : readBasis(savedBasis);
        if (savedBasis != null) formal = new ContentRecord(
            formal.ref,
            formal.contract,
            SemanticFields.without(formal.value, "local_basis"));
        Interpretation value = capability == null ? generic(formal) : capability.interpret(formal);
        if (savedBasis != null) value = new Interpretation(
            value.identity,
            value.state,
            value.tileEntity,
            value.materials,
            value.returned,
            value.role,
            value.hasCompanion ? new int[] { value.companionX, value.companionY, value.companionZ } : null,
            value.dependent,
            value.problem,
            value.localState,
            basis,
            value.components,
            value.relations,
            value.semanticComplete);
        return transform(value, transform);
    }

    private static Interpretation entity(ContentRecord record, SpatialTransform transform) throws IOException {
        SemanticValue pose = club.heiqi.qz_architect.core.space.EntityPose
            .transform(club.heiqi.qz_architect.core.space.EntityPose.fromRecord(record.value), transform);
        SemanticValue state = SemanticFields.with(record.value, "pose", pose),
            data = SemanticFields.get(record.value, "data");
        String gap = SemanticFields.text(data, "semantic_gap");
        return new Interpretation(
            record.contract,
            state,
            false,
            Collections.emptyList(),
            Collections.emptyList(),
            "",
            null,
            false,
            gap,
            record.value,
            new int[] { 1, 2, 3 },
            Collections.emptyList(),
            SemanticValue.properties(),
            gap == null);
    }

    private static Interpretation generic(ContentRecord record) {
        String missing = SemanticFields.text(record.value, "semantic_gap");
        return new Interpretation(
            record.contract,
            record.value,
            SemanticFields.flag(record.value, "block_entity"),
            Collections.emptyList(),
            Collections.emptyList(),
            SemanticFields.text(record.value, "role"),
            null,
            false,
            missing == null ? "该扩展尚未声明安装与材料规则" : missing,
            record.value,
            new int[] { 1, 2, 3 },
            Collections.emptyList(),
            relations(record.value),
            false);
    }

    public Interpretation transform(Interpretation source, SpatialTransform transform) throws IOException {
        if (source.state == null) return source;
        if (SemanticFields.get(source.state, "pose") != null) {
            Capability capability = registry.find(source.identity);
            SemanticValue state = capability == null ? SemanticFields.with(source.state, "pose",
                club.heiqi.qz_architect.core.space.EntityPose.transform(SemanticFields.get(source.state, "pose"), transform))
                : capability.transform(this, source.identity, source.state, transform);
            boolean encoded = state != null;
            if (!encoded) state = SemanticFields.with(source.state, "semantic_gap",
                SemanticValue.text("实体姿态无法由目标挂载几何表达"));
            return new Interpretation(
                source.identity,
                state,
                false,
                source.materials,
                source.returned,
                source.role,
                null,
                source.dependent,
                encoded ? source.problem : "实体姿态无法由目标挂载几何表达",
                source.localState,
                source.localBasis(),
                source.components,
                source.relations,
                source.semanticComplete && encoded);
        }
        int[] old = source.localBasis(), outer = transform.basis(), basis = new int[3];
        for (int world = 0; world < 3; world++) {
            int index = Math.abs(outer[world]) - 1;
            basis[world] = (outer[world] < 0 ? -1 : 1) * old[index];
        }
        SpatialTransform orientation = SpatialTransform.restore(1, 1, 1, 0, 0, 0, basis);
        SemanticValue state = transformState(source.identity, source.localState, orientation);
        SemanticValue targetRelations = transformRelations(source.relations, transform),
            stateRelations = SemanticFields.get(state, "relations");
        SemanticValue main = SemanticFields.get(stateRelations, "main"),
            targetMain = SemanticFields.get(targetRelations, "main");
        if (main != null && targetMain != null && SemanticFields.get(main, "state") != null)
            targetRelations = SemanticFields.with(
                targetRelations,
                "main",
                SemanticFields.with(targetMain, "state", SemanticFields.get(main, "state")));
        if (!targetRelations.propertyValues()
            .isEmpty()) state = SemanticFields.with(state, "relations", targetRelations);
        List<ContentComponent> components = new ArrayList<>(source.components.size());
        for (ContentComponent component : source.components) {
            long[] point = transform.cell(component.x, component.y, component.z);
            components.add(new ContentComponent(component.ref, point[0], point[1], point[2], component.role));
        }
        return new Interpretation(
            source.identity,
            state,
            source.tileEntity,
            source.materials,
            source.returned,
            source.role,
            source.hasCompanion ? new int[] { source.companionX, source.companionY, source.companionZ } : null,
            source.dependent,
            source.problem,
            source.localState,
            basis,
            components,
            targetRelations,
            source.semanticComplete);
    }

    /** 嵌套内容复用当前不可变快照，不重新读取实时注册表。 */
    public SemanticValue transformState(String identity, SemanticValue state, SpatialTransform transform)
        throws IOException {
        SemanticValue saved = SemanticFields.get(state, "local_basis");
        if (saved != null) {
            int[] old = readBasis(saved), outer = transform.basis(), basis = new int[3];
            for (int i = 0; i < 3; i++) basis[i] = (outer[i] < 0 ? -1 : 1) * old[Math.abs(outer[i]) - 1];
            transform = SpatialTransform.restore(1, 1, 1, 0, 0, 0, basis);
            state = SemanticFields.without(state, "local_basis");
        }
        Capability capability = registry.find(identity);
        SemanticValue target = capability == null
            ? club.heiqi.qz_architect.core.space.SpatialState.transform(state, transform)
            : capability.transform(this, identity, state, transform);
        if (target == null) {
            List<SemanticValue> basis = new ArrayList<>();
            for (int axis : transform.basis()) basis.add(SemanticValue.intValue(axis));
            target = SemanticFields.with(state, "local_basis", SemanticValue.list(basis));
        }
        return target;
    }

    public static SemanticValue transformRelations(SemanticValue value, SpatialTransform transform) throws IOException {
        if (value.type == SemanticValue.Type.LIST) {
            List<SemanticValue> children = new ArrayList<>();
            for (SemanticValue child : value.list()) children.add(transformRelations(child, transform));
            return SemanticValue.list(children);
        }
        if (value.type != SemanticValue.Type.PROPERTIES) return value;
        java.util.Map<String, SemanticValue> fields = new java.util.TreeMap<>(value.propertyValues());
        SemanticValue x = fields.get("x"), y = fields.get("y"), z = fields.get("z");
        if (x != null || y != null || z != null) {
            if (x == null || y == null
                || z == null
                || x.type != SemanticValue.Type.LONG
                || y.type != SemanticValue.Type.LONG
                || z.type != SemanticValue.Type.LONG) throw new IOException("正式关系需要完整LONG坐标");
            long[] point = transform.cell(x.bits(), y.bits(), z.bits());
            fields.put("x", SemanticValue.longValue(point[0]));
            fields.put("y", SemanticValue.longValue(point[1]));
            fields.put("z", SemanticValue.longValue(point[2]));
        }
        for (java.util.Map.Entry<String, SemanticValue> field : new java.util.ArrayList<>(fields.entrySet()))
            if (!field.getKey()
                .equals("state")
                && !field.getKey()
                    .equals("properties"))
                fields.put(field.getKey(), transformRelations(field.getValue(), transform));
        return SemanticFields.value(fields);
    }

    public static int[] readBasis(SemanticValue value) throws IOException {
        if (value.type != SemanticValue.Type.LIST || value.list()
            .size() != 3) throw new IOException("语义姿态基底需要三轴列表");
        int[] basis = new int[3];
        for (int i = 0; i < 3; i++) {
            SemanticValue axis = value.list()
                .get(i);
            if (axis.type != SemanticValue.Type.INT) throw new IOException("语义基底轴需要INT");
            basis[i] = (int) axis.bits();
        }
        try {
            SpatialTransform.restore(1, 1, 1, 0, 0, 0, basis);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("非法语义姿态基底", invalid);
        }
        return basis;
    }

    private static SemanticValue relations(SemanticValue value) {
        SemanticValue relations = SemanticFields.get(value, "relations");
        return relations == null ? SemanticValue.properties() : relations;
    }

    private static Interpretation composite(ContentRecord record) throws IOException {
        return new Interpretation(
            record.contract,
            record.value,
            false,
            Collections.emptyList(),
            Collections.emptyList(),
            "",
            null,
            false,
            "",
            record.value,
            new int[] { 1, 2, 3 },
            components(record),
            relations(record.value),
            true);
    }

    public static List<ContentComponent> components(ContentRecord record) throws IOException {
        SemanticValue parts = SemanticFields.get(record.value, "parts");
        if (parts == null) return Collections.emptyList();
        if (parts.type != SemanticValue.Type.LIST) throw new IOException("组成需要parts列表：" + record.ref);
        List<ContentComponent> result = new ArrayList<>();
        for (SemanticValue part : parts.list()) result.add(
            new ContentComponent(
                RecordRefs.read(SemanticFields.get(part, "content")),
                coordinate(part, "x"),
                coordinate(part, "y"),
                coordinate(part, "z"),
                SemanticFields.text(part, "role")));
        return result;
    }

    private static long coordinate(SemanticValue value, String key) throws IOException {
        SemanticValue field = SemanticFields.get(value, key);
        if (field == null || field.type != SemanticValue.Type.LONG) throw new IOException("组成坐标需要LONG：" + key);
        return field.bits();
    }

    public Cursor components(ContentReader reader, ContentRecord root) {
        return components(reader, root, component -> true);
    }

    public Cursor components(ContentReader reader, ContentRecord root,
        java.util.function.Predicate<ContentComponent> leafFilter) {
        return new Cursor(reader, root, leafFilter);
    }

    public interface ComponentConsumer {

        void accept(ContentComponent component, ContentRecord record) throws IOException;
    }

    /** 深度优先游标只保留当前路径；每轮按记录数量和时间预算持续交付，不把组成限制为双格。 */
    public static final class Cursor implements AutoCloseable {

        private long retainedBytes, minimumBytes;
        private boolean closed;

        public long minimumBytes() {
            return minimumBytes;
        }

        public long retainedBytes() {
            return retainedBytes;
        }

        @Override
        public void close() {
            closed = true;
            stack.clear();
            active.clear();
            retainedBytes = 0;
        }

        private final ContentReader reader;
        private final java.util.function.Predicate<ContentComponent> leafFilter;
        private final ArrayDeque<Frame> stack = new ArrayDeque<>();
        private final Set<RecordRef> active = new HashSet<>();

        Cursor(ContentReader reader, ContentRecord root, java.util.function.Predicate<ContentComponent> leafFilter) {
            this.reader = reader;
            this.leafFilter = java.util.Objects.requireNonNull(leafFilter);
            stack.push(new Frame(new ContentComponent(root.ref, 0, 0, 0, ""), root));
            retainedBytes = frameBytes(root);
            minimumBytes = retainedBytes;
        }

        private static long frameBytes(ContentRecord record) {
            return Math.addExact(
                192L + record.contract.length() * 2L + record.ref.partition.length() * 2L,
                record.value.memoryBytes());
        }

        public boolean advance(long deadline, int maximum, ComponentConsumer consumer) throws IOException {
            return advance(deadline, maximum, Long.MAX_VALUE, consumer);
        }

        public boolean advance(long deadline, int maximum, long availableBytes, ComponentConsumer consumer)
            throws IOException {
            if (closed) return true;
            if (retainedBytes > availableBytes) {
                minimumBytes = retainedBytes;
                return false;
            }
            if (maximum <= 0) throw new IllegalArgumentException("组成步长必须为正数");
            if (availableBytes <= 0) throw new IllegalArgumentException("组成工作集额度必须为正数");
            int delivered = 0;
            while (!stack.isEmpty() && delivered < maximum && System.nanoTime() < deadline) {
                delivered++;
                if (Thread.currentThread()
                    .isInterrupted()) throw new IOException("组成解释已取消");
                Frame frame = stack.peek();
                if (!frame.open) {
                    if (!active.add(frame.component.ref)) throw new IOException("组成引用环：" + frame.component.ref);
                    frame.open = true;
                    if (stack.size() > 1 && !ContentRecord.COMPOSITE.equals(frame.record.ref.partition)) {
                        ContentComponent component = frame.component;
                        if (component.x < 0 || component.y < 0
                            || component.z < 0
                            || component.x >= reader.sizeX()
                            || component.y >= reader.sizeY()
                            || component.z >= reader.sizeZ()) throw new IOException("组成空间成员超出捕获范围：" + component.ref);
                        RecordRef actual = reader.cellReference(component.x, component.y, component.z);
                        if (!component.ref.equals(actual) && !active.contains(actual)) throw new IOException(
                            "组成成员不属于实际捕获格位：" + component.ref
                                + " @ "
                                + component.x
                                + ","
                                + component.y
                                + ","
                                + component.z);
                    }
                    consumer.accept(frame.component, frame.record);
                }
                SemanticValue parts = SemanticFields.get(frame.record.value, "parts");
                List<SemanticValue> values = parts == null ? Collections.emptyList() : parts.list();
                if (frame.index == values.size()) {
                    active.remove(frame.component.ref);
                    retainedBytes = Math.subtractExact(retainedBytes, frameBytes(frame.record));
                    stack.pop();
                    continue;
                }
                SemanticValue part = values.get(frame.index++);
                RecordRef ref = RecordRefs.read(SemanticFields.get(part, "content"));
                boolean relative = SemanticFields.flag(part, "relative");
                long x = coordinate(part, "x"), y = coordinate(part, "y"), z = coordinate(part, "z");
                if (relative) {
                    x = Math.addExact(x, frame.component.x);
                    y = Math.addExact(y, frame.component.y);
                    z = Math.addExact(z, frame.component.z);
                }
                ContentComponent component = new ContentComponent(ref, x, y, z, SemanticFields.text(part, "role"));
                if (!ContentRecord.COMPOSITE.equals(ref.partition) && !leafFilter.test(component)) continue;
                long declared = Math.addExact(192L, reader.recordMemoryBytes(ref)),
                    required = Math.addExact(retainedBytes, declared);
                if (required > availableBytes) {
                    frame.index--;
                    minimumBytes = required;
                    return false;
                }
                ContentRecord child = reader.record(ref);
                long actual = frameBytes(child);
                if (actual > declared) throw new IOException("正文内存超过读取边界声明：" + ref);
                retainedBytes = Math.addExact(retainedBytes, actual);
                minimumBytes = retainedBytes;
                stack.push(new Frame(component, child));
            }
            return stack.isEmpty();
        }

        private static final class Frame {

            final ContentComponent component;
            final ContentRecord record;
            int index;
            boolean open;

            Frame(ContentComponent component, ContentRecord record) {
                this.component = component;
                this.record = record;
            }
        }
    }
}
