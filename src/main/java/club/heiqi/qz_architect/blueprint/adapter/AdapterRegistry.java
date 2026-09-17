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
 * @param <T> 扩展点契约类型
 */
public final class AdapterRegistry<T> {

    private final String extensionPoint;
    private final Map<String, List<Entry<T>>> byType = new LinkedHashMap<String, List<Entry<T>>>();
    private final List<Entry<T>> unindexed = new ArrayList<Entry<T>>();
    private Map<String, Entry<T>> index;
    private boolean frozen;
    private long revision;

    private AdapterRegistry(String extensionPoint) {
        this.extensionPoint = extensionPoint;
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
        return new AdapterRegistry<T>(extensionPoint);
    }

    /**
     * 注册一个<b>按内容 ID 索引</b>的插件。
     *
     * @param acceptedTypes 该插件声明负责的内容 ID；空集合表示它是"通配"插件（见 {@link #registerFallback}）
     * @param adapter       插件实例
     * @throws IllegalStateException    注册表已冻结
     * @throws IllegalArgumentException 同一 ID 已有贡献者（不静默覆盖）
     */
    public void register(Iterable<String> acceptedTypes, T adapter) {
        requireNotFrozen();
        if (adapter == null) {
            throw new IllegalArgumentException("Adapter must not be null");
        }
        List<String> types = new ArrayList<String>();
        for (String type : acceptedTypes) {
            if (type == null || type.isEmpty()) {
                throw new IllegalArgumentException("Accepted type must not be empty");
            }
            types.add(type);
        }
        if (types.isEmpty()) {
            throw new IllegalArgumentException("Indexed adapter must accept at least one content id");
        }
        for (String type : types) {
            List<Entry<T>> entries = byType.get(type);
            if (entries == null) {
                entries = new ArrayList<Entry<T>>(1);
                byType.put(type, entries);
            }
            for (Entry<T> existing : entries) {
                throw new IllegalStateException(
                    "Extension point '" + extensionPoint + "' already has a contributor for '" + type
                        + "': " + existing.adapter + " (new one: " + adapter + ")");
            }
            entries.add(new Entry<T>(adapter, type));
        }
        revision++;
    }

    /**
     * 注册一个<b>兜底</b>插件（没有更具体的贡献者时使用）。
     *
     * <p>兜底是显式的、有数的：它不参与索引，只在 {@link #lookup(String)} 未命中时按注册顺序询问。
     * 原版适配之所以是兜底而不是索引项，是因为它的输入是"注册表里任意方块"，无法预先枚举。</p>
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
        unindexed.add(new Entry<T>(adapter, null));
        revision++;
    }

    /**
     * 查出该内容 ID 的贡献者。
     *
     * <p>顺序：索引命中者优先（同一 ID 只可能有一个，见 {@link #register}），否则按注册顺序返回兜底。
     * 索引是惰性构建的快照，{@link #invalidate()} 后重建。</p>
     *
     * @param type 内容 ID
     * @return 贡献者，或 null（无人接管 → 调用方按"未适配"如实回报）
     */
    public T lookup(String type) {
        if (type == null) {
            return null;
        }
        Entry<T> indexed = index().get(type);
        if (indexed != null) {
            return indexed.adapter;
        }
        for (Entry<T> entry : unindexed) {
            return entry.adapter;
        }
        return null;
    }

    /** 冻结注册窗口；之后任何注册都抛错。幂等。 */
    public void freeze() {
        frozen = true;
    }

    /** @return 是否已冻结 */
    public boolean isFrozen() {
        return frozen;
    }

    /** 让惰性索引失效，下次查询重建（内容 ID 集合变化后调用）。 */
    public void invalidate() {
        index = null;
    }

    /** @return 当前注册版本号；每次注册或失效自增，供缓存判断是否需要重建 */
    public long revision() {
        return revision;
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
            described.put(entry.getKey(), entry.getValue().get(0).adapter.toString());
        }
        for (Entry<T> entry : unindexed) {
            described.put("<fallback>", entry.adapter.toString());
        }
        return Collections.unmodifiableMap(described);
    }

    private Map<String, Entry<T>> index() {
        Map<String, Entry<T>> current = index;
        if (current != null) {
            return current;
        }
        Map<String, Entry<T>> built = new HashMap<String, Entry<T>>();
        for (Map.Entry<String, List<Entry<T>>> entry : byType.entrySet()) {
            built.put(entry.getKey(), entry.getValue().get(0));
        }
        index = built;
        return built;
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

        private Entry(T adapter, String type) {
            this.adapter = adapter;
            this.type = type;
        }

        @Override
        public String toString() {
            return type == null ? String.valueOf(adapter) : type + " -> " + adapter;
        }
    }
}
