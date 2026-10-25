package club.heiqi.qz_architect.blueprint.adapter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 扩展点注册表：把一个扩展点上的多个插件按<b>内容 ID 索引</b>收拢成一次查询。
 *
 * <p><b>为什么不给"后注册覆盖先注册"</b>：静默覆盖在同一整合包里表现为"时好时坏"——同一份蓝图
 * 在不同模组加载顺序下结果不同，且没有任何线索指向冲突双方。因此同一索引键上的第二次注册
 * <b>fail-fast</b> 抛错，错误信息同时给出两个贡献者 id，直接把冲突指出来。</p>
 *
 * <p><b>注册窗口</b>：加载期注册；{@link #freeze()} 之后注册抛错。冻结是显式的——"什么时候还能注册"
 * 必须是代码里看得见的一行，而不是靠"加载顺序恰好没到"。</p>
 *
 * <p><b>动态化边界</b>：内容 ID 的集合来自运行时注册表（方块/物品都可能被模组增删），因此索引是
 * 按需构建的、可失效重建的快照（见 {@link #invalidate()}}），而不是一次性写死的表。</p>
 *
 * <p><b>诊断与报错文本用的是适配器的 {@code toString()}</b>：本类对契约类型没有任何结构要求
 * （{@code T} 是任意类型），拿不到各扩展点各自的 {@code id()}。因此契约里的 {@code id()}
 * 只是给实现者的稳定标识，<b>要让它出现在诊断快照与冲突报错里，实现必须同时覆写
 * {@code toString()}</b>——否则日志里只会看到 {@code Foo@1a2b3c}。</p>
 *
 * @param <T> 扩展点契约类型
 */
public final class AdapterRegistry<T> {

    private final String extensionPoint;
    private final java.util.function.Function<? super T, String> identity;
    private final Map<String, List<Entry<T>>> byType = new LinkedHashMap<String, List<Entry<T>>>();
    private final List<Entry<T>> unindexed = new ArrayList<Entry<T>>();
    private Map<String, Entry<T>> index;
    private List<T> fallbackSnapshot;
    private boolean frozen;
    private long revision;
    private long fingerprintRevision = -1L;
    private String semanticFingerprint;

    private AdapterRegistry(String extensionPoint, java.util.function.Function<? super T, String> identity) {
        this.extensionPoint = extensionPoint;
        this.identity = java.util.Objects.requireNonNull(identity, "identity");
    }

    /**
     * @param extensionPoint 扩展点名字（用于报错与诊断输出，例如 {@code "state"}）
     * @param <T>            扩展点契约类型
     * @return 空注册表
     */
    public static <T> AdapterRegistry<T> create(String extensionPoint) {
        if (extensionPoint == null || extensionPoint.isEmpty()) {
            throw new IllegalArgumentException("Extension point name must not be empty");
        }
        return create(extensionPoint, String::valueOf);
    }

    public static <T> AdapterRegistry<T> create(String extensionPoint,
        java.util.function.Function<? super T, String> identity) {
        return new AdapterRegistry<T>(extensionPoint, identity);
    }

    /** 默认优先级：内置实现用它注册，第三方不写优先级时也落在这里。 */
    public static final int DEFAULT_PRIORITY = 0;

    /**
     * 注册一个<b>按内容 ID 索引</b>的插件（默认优先级）。
     *
     * @param acceptedTypes 该插件声明负责的内容 ID
     * @param adapter       插件实例
     * @throws IllegalStateException    注册表已冻结，或同一 ID 上已有<b>同优先级</b>贡献者
     * @throws IllegalArgumentException 入参为空、{@code acceptedTypes} 为 null、或同一次注册里重复列了
     *                                  同一个内容 ID（与三参重载同一条判据）
     */
    public void register(Iterable<String> acceptedTypes, T adapter) {
        register(acceptedTypes, adapter, DEFAULT_PRIORITY);
    }

    /**
     * 注册一个按内容 ID 索引的插件，并声明优先级。
     *
     * <p><b>为什么需要优先级</b>：整合包最常见的诉求之一就是"给某个<b>原版</b>方块换行为"
     * （箱子 / 熔炉的 TE 处理等）。用户 2026-09-17 的裁定明确要求"原版的也做成插件、尽可能多的
     * 动态化"——如果同一内容 ID 一律不许第二个贡献者，这条通道就对"已被内置实现占用的 ID"
     * 彻底关闭，插件只能接管内置实现没碰过的 ID。因此冲突判据是<b>同 ID 且同优先级</b>：
     * 想覆盖内置实现就声明更高优先级，想并行贡献同一个 ID（且互不覆盖）就留默认优先级——
     * 但那会冲突，必须显式选一个。</p>
     *
     * <p><b>仍然不静默覆盖</b>：同 ID 同优先级的第二个贡献者照样 fail-fast，并把冲突双方与
     * 各自优先级一起报出来——静默覆盖在同一整合包里表现为"时好时坏"，且没有线索指向冲突双方。
     * 高优先级覆盖则是<b>显式声明</b>：写代码的人明确说了"我要接管这个 ID"。</p>
     *
     * @param acceptedTypes 该插件声明负责的内容 ID
     * @param adapter       插件实例
     * @param priority      越大越优先；同 ID 上取最高者
     * @throws IllegalStateException    注册表已冻结，或同一 ID 上已有同优先级贡献者
     * @throws IllegalArgumentException 入参为空、{@code acceptedTypes} 为 null、或同一次注册里
     *                                  重复列了同一个内容 ID（批内自冲突，显式报错而不是伪装成
     *                                  "已有同优先级贡献者"）
     */
    public void register(Iterable<String> acceptedTypes, T adapter, int priority) {
        requireNotFrozen();
        if (adapter == null) {
            throw new IllegalArgumentException("Adapter must not be null");
        }
        if (acceptedTypes == null) {
            throw new IllegalArgumentException("Accepted types must not be null");
        }
        List<String> types = new ArrayList<String>();
        for (String type : acceptedTypes) {
            if (type == null || type.isEmpty()) {
                throw new IllegalArgumentException("Accepted type must not be empty");
            }
            if (types.contains(type)) {
                // 同一次注册里重复列同一个 ID：批内自己和自己冲突，必须显式报错，
                // 否则会以"该 ID 上已有同优先级贡献者"的形式报出来，指向的是同一个适配器，无法理解
                throw new IllegalArgumentException(
                    "Accepted type is listed twice in the same registration: " + type);
            }
            types.add(type);
        }
        if (types.isEmpty()) {
            throw new IllegalArgumentException("Indexed adapter must accept at least one content id");
        }
        // **两阶段：先全量校验，再提交。** 边校验边写会在中途冲突时留下"半注册"条目。旧实现有
        // 两种表现（后者更严重，独立审查探针实测）：① 索引此前已构建时——半注册条目 describe 看得见、
        // lookup 看不见（索引还是旧快照）；② 索引尚未构建时——**失败的注册直接生效**（下一次 lookup
        // 重建索引就把半注册条目算了进去）。两种都归到"注册了却没生效／没成功却生效"，同属本类要
        // 消灭的"时好时坏"。校验阶段只读，异常时状态不变。
        for (String type : types) {
            List<Entry<T>> existingEntries = byType.get(type);
            if (existingEntries == null) {
                continue;
            }
            for (Entry<T> existing : existingEntries) {
                if (existing.priority == priority) {
                    throw new IllegalStateException(
                        "Extension point '" + extensionPoint + "' already has a contributor for '" + type
                            + "' at priority " + priority + ": " + existing.adapter
                            + " (new one: " + adapter + "; use a higher priority to override explicitly)");
                }
            }
        }
        for (String type : types) {
            List<Entry<T>> entries = byType.get(type);
            if (entries == null) {
                entries = new ArrayList<Entry<T>>(1);
                byType.put(type, entries);
            }
            entries.add(new Entry<T>(adapter, type, priority));
        }
        // **必须让惰性索引失效**：索引是"该 ID 上优先级最高者"的快照，新注册（尤其是更高优先级的
        // 覆盖注册）会改变胜者。漏掉这一步的后果是"注册了却没生效"——而且只在索引此前已被查询过时
        // 出现，属于典型的"时好时坏"。（本行由 MaterialCostAdaptersTest 的优先级用例抓出来。）
        index = null;
        revision++;
    }

    /**
     * 注册一个<b>兜底</b>插件（没有更具体的贡献者时使用）。
     *
     * <p>兜底是显式的、有数的：它不参与索引，只在 {@link #lookup(String)} 未命中时按注册顺序询问。
     * 原版适配之所以是兜底而不是索引项，是因为它的输入是"注册表里任意方块"，无法预先枚举。</p>
     *
     * <p><b>可以有多个兜底，但 {@link #lookup(String)} 只返回第一个</b>；需要"第一个兜底拒绝后
     * 继续问下一个"的调用方用 {@link #fallbacks()} 拿全序表（幽灵模型解析就是这么用的）。
     * 多个兜底时 {@link #describe()} 会把它们<b>全部按注册顺序</b>列出。</p>
     *
     * <p><b>兜底会吃掉该扩展点的全部回落语义</b>：以材料成本为例，原版映射表不在本注册表里，
     * 因此一旦有人注册兜底，"无人接管就回落原版表"这条路径对<b>所有</b>方块都不再成立
     * （见 {@code MaterialCostAdapters.registerFallback} 的说明）。</p>
     */
    public void registerFallback(T adapter) {
        requireNotFrozen();
        if (adapter == null) {
            throw new IllegalArgumentException("Adapter must not be null");
        }
        for (Entry<T> existing : unindexed) {
            if (existing.adapter == adapter) {
                throw new IllegalStateException("Fallback adapter is already registered: " + adapter);
            }
        }
        unindexed.add(new Entry<T>(adapter, null, DEFAULT_PRIORITY));
        fallbackSnapshot = null;
        // 兜底不参与索引，但失效一次无害且更安全（将来若把兜底也纳入索引不会漏）
        index = null;
        revision++;
    }

    /**
     * 查出该内容 ID 的贡献者。
     *
     * <p>顺序：索引命中者优先（同一 ID 上可能有多个贡献者，取<b>优先级最高</b>者；
     * 同优先级不允许共存，见 {@link #register(Iterable, Object, int)}），否则按注册顺序返回第一个兜底。
     * 索引是惰性构建的快照，{@link #invalidate()} 后重建。</p>
     *
     * @param type 内容 ID
     * @return 贡献者，或 null（无人接管 → 调用方按"未适配"如实回报）
     */
    public T lookup(String type) {
        if (type == null) {
            return null;
        }
        T indexed = lookupIndexed(type);
        return indexed != null ? indexed : unindexed.isEmpty() ? null : unindexed.get(0).adapter;
    }

    /** 只查该内容 ID 的最高优先级贡献者；逐个尝试兜底的调用方须与 {@link #fallbacks()} 配合。 */
    public T lookupIndexed(String type) {
        Entry<T> indexed = type == null ? null : index().get(type);
        return indexed == null ? null : indexed.adapter;
    }

    /**
     * 当前兜底贡献者的快照（按注册顺序）。
     *
     * <p>{@link #lookup} 只返回第一个兜底——对"给我一个就行"的调用方足够；需要在第一个兜底拒绝后
     * <b>继续问下一个</b>的调用方（例如幽灵模型解析要在内置原版兜底之后继续问第三方兜底）必须拿到全部。
     * 快照按兜底注册变更惰性重建；后续注册不会修改已返回的列表。</p>
     *
     * @return 不可变的兜底顺序表
     */
    public List<T> fallbacks() {
        if (fallbackSnapshot == null) {
            List<T> ordered = new ArrayList<T>(unindexed.size());
            for (Entry<T> entry : unindexed) {
                ordered.add(entry.adapter);
            }
            fallbackSnapshot = Collections.unmodifiableList(ordered);
        }
        return fallbackSnapshot;
    }

    /** 冻结注册窗口；之后任何注册都抛错。幂等。 */
    public void freeze() {
        frozen = true;
    }

    /** @return 是否已冻结 */
    public boolean isFrozen() {
        return frozen;
    }

    /** 让惰性索引失效，下次查询重建（内容 ID 集合变化后调用）；与注册一样推进 {@link #revision()}。 */
    public void invalidate() {
        index = null;
        revision++;
    }

    /** @return 当前注册版本号；每次注册或失效自增，供缓存判断是否需要重建 */
    public long revision() {
        return revision;
    }

    /**
     * 注册映射的语义摘要，按 revision 缓存；任一贡献者未签名时返回 null。
     * 内容 ID 与优先级排序消除无关注册先后差异，兜底仍保留实际查询顺序。
     * revision 只是失效信号，绝不写进跨重启的内容证明。
     */
    public String semanticFingerprint() {
        if (fingerprintRevision != revision) {
            semanticFingerprint = computeSemanticFingerprint();
            fingerprintRevision = revision;
        }
        return semanticFingerprint;
    }

    private String computeSemanticFingerprint() {
        List<String> fields = new ArrayList<String>();
        fields.add(extensionPoint);
        List<String> types = new ArrayList<String>(byType.keySet());
        Collections.sort(types);
        for (String type : types) {
            List<Entry<T>> entries = new ArrayList<Entry<T>>(byType.get(type));
            entries.sort((left, right) -> Integer.compare(left.priority, right.priority));
            for (Entry<T> entry : entries) {
                if (!addSemanticEntry(fields, "indexed", type, entry)) {
                    return null;
                }
            }
        }
        for (Entry<T> entry : unindexed) {
            if (!addSemanticEntry(fields, "fallback", "", entry)) {
                return null;
            }
        }
        return club.heiqi.qz_architect.blueprint.projection.BudgetIdentity.fingerprint(fields);
    }

    private static <T> boolean addSemanticEntry(List<String> fields, String kind, String type, Entry<T> entry) {
        if (!(entry.adapter instanceof BudgetSemanticContributor)) {
            return false;
        }
        String signature = ((BudgetSemanticContributor) entry.adapter).budgetSemanticSignature();
        if (signature == null || signature.isEmpty()) {
            return false;
        }
        fields.add(kind);
        fields.add(type);
        fields.add(Integer.toString(entry.priority));
        fields.add(signature);
        return true;
    }

    /**
     * 诊断快照：按内容 ID 排出贡献者。用于指令 / 日志展示"当前适配了哪些"，
     * 是"尽可能动态化"的可验证形态——用户能看见注册表里到底有什么。
     *
     * @return 不可变的有序映射（内容 ID → 贡献者 toString）
     */
    public Map<String, String> describe() {
        Map<String, String> described = new LinkedHashMap<String, String>();
        for (Map.Entry<String, List<Entry<T>>> entry : byType.entrySet()) {
            // 诊断快照列出该 ID 上的全部贡献者与各自优先级：被高优先级覆盖的那个也要看得见，
            // 否则"我注册了却没生效"会变成只能读代码才能解释的现象
            StringBuilder line = new StringBuilder();
            for (Entry<T> candidate : entry.getValue()) {
                if (line.length() > 0) {
                    line.append(", ");
                }
                line.append(identity.apply(candidate.adapter)).append(" (priority ").append(candidate.priority).append(')');
            }
            described.put(entry.getKey(), line.toString());
        }
        if (!unindexed.isEmpty()) {
            // 兜底要**全部按注册顺序**列出：lookup 只用第一个，而"诊断里只显示最后一个"会让
            // 排查者盯着一个根本不会被使用的对象（曾如此）。同一 ID 上多个贡献者的列法与本行同构。
            StringBuilder fallbacks = new StringBuilder();
            for (Entry<T> entry : unindexed) {
                if (fallbacks.length() > 0) {
                    fallbacks.append(", ");
                }
                fallbacks.append(identity.apply(entry.adapter)).append(" (priority ").append(entry.priority).append(')');
            }
            described.put("<fallback>", fallbacks.toString());
        }
        return Collections.unmodifiableMap(described);
    }

    /** owner 上绑定每个实现一次并复制索引；结果不持有旧注册表，发布后不能改变解释。 */
    public AdapterRegistry<T> bind(java.util.function.Function<T, T> binder) {
        AdapterRegistry<T> result = create(extensionPoint, identity);
        Map<T, T> copies = new java.util.IdentityHashMap<T, T>();
        for (Map.Entry<String, List<Entry<T>>> row : byType.entrySet()) {
            for (Entry<T> entry : row.getValue()) {
                T bound = copies.computeIfAbsent(entry.adapter, value -> java.util.Objects.requireNonNull(binder.apply(value), "bound"));
                result.registerCandidate(Collections.singletonList(row.getKey()), bound, entry.priority);
            }
        }
        for (Entry<T> entry : unindexed) {
            T bound = copies.computeIfAbsent(entry.adapter, value -> java.util.Objects.requireNonNull(binder.apply(value), "bound"));
            result.registerFallback(bound);
        }
        result.freeze();
        return result;
    }

    private Map<String, Entry<T>> index() {
        Map<String, Entry<T>> current = index;
        if (current != null) {
            return current;
        }
        Map<String, Entry<T>> built = new HashMap<String, Entry<T>>();
        for (Map.Entry<String, List<Entry<T>>> entry : byType.entrySet()) {
            Entry<T> winner = entry.getValue().get(0);
            for (Entry<T> candidate : entry.getValue()) {
                if (candidate.priority > winner.priority) {
                    winner = candidate;
                }
            }
            built.put(entry.getKey(), winner);
        }
        index = built;
        return built;
    }

    /** 同包有类型装配使用：版本范围冲突已由 descriptor 层检查，保留全部合法候选。 */
    void registerCandidate(Iterable<String> types, T adapter, int priority) {
        requireNotFrozen();
        for (String type : types) {
            List<Entry<T>> entries = byType.get(type);
            if (entries == null) {
                entries = new ArrayList<Entry<T>>();
                byType.put(type, entries);
            }
            entries.add(new Entry<T>(adapter, type, priority));
        }
        index = null;
        revision++;
    }

    /** 只读候选表；筛选 schema 和运行时歧义由有类型快照统一裁决。 */
    List<T> candidates(String type) {
        List<Entry<T>> entries = byType.get(type);
        if (entries == null) return Collections.emptyList();
        List<T> result = new ArrayList<T>(entries.size());
        for (Entry<T> entry : entries) result.add(entry.adapter);
        return Collections.unmodifiableList(result);
    }

    private void requireNotFrozen() {
        if (frozen) {
            throw new IllegalStateException(
                "Extension point '" + extensionPoint + "' is frozen; adapters must register during load");
        }
    }

    private static final class Entry<T> {

        private final T adapter;
        private final String type;
        private final int priority;

        private Entry(T adapter, String type, int priority) {
            this.adapter = adapter;
            this.type = type;
            this.priority = priority;
        }

        @Override
        public String toString() {
            return type == null ? String.valueOf(adapter) : type + " -> " + adapter;
        }
    }
}
