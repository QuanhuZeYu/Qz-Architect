package club.heiqi.qz_architect.client.config;

import club.heiqi.config.schema.FieldSpec;
import club.heiqi.config.ui.DraftSignalAdapter;
import club.heiqi.config.ui.field.FieldRenderer;
import club.heiqi.config.ui.field.FieldRendererRegistry;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;

/**
 * 客户端偏好配置页的文本本地化（label + tooltip，中英对称）。
 *
 * <h3>已核实的 UILib 缺口</h3>
 * <p>{@link FieldSpec} 的 {@code label} / {@code helper} 都是字面量字符串：{@code FieldRenderSupport.labelOf}
 * 原样返回 {@code spec.label()}、{@code FieldShellBinder} 原样透传 {@code spec.helper()}，配置层没有语言表
 * 通道（UILib 侧的语言设施只有 {@code club.heiqi.uilib.i18n.LanguageEpochService}，那是「语言代际」失效
 * 通道，不是文本解析通道）。因此本地化只能由使用方在装配期注册「代理渲染器」，沿用 Qz-Miner 已验证的
 * 下游接入形态（{@code PreviewConfigTooltips}），不新造第二套机制。</p>
 *
 * <p>代理渲染器只把 helper / label 换成 {@code config.qz_architect.<键名>.tooltip} /
 * {@code config.qz_architect.<键名>.label} 的当前语言文本，控件形态、约束、草稿信号与值语义全部交给类型默认
 * 渲染器；语言键缺失时回退 Schema 字面量，不改变任何兜底行为。覆盖集合以
 * {@link QzArchitectClientConfigSchema#paths()} 为唯一事实源，新增键时只需同步两个语言文件。</p>
 *
 * <p><b>删除条件</b>：UILib 配置页支持 label / helper 的语言键（或 {@link FieldSpec} 增加语言键字段）后，
 * 删除本类与 {@link QzArchitectConfigGUI} 中的 install 调用，只保留语言文件条目。</p>
 */
public final class QzArchitectConfigLocalization {

    /** 语言键前缀。 */
    public static final String KEY_PREFIX = "config.qz_architect.";

    /** tooltip 语言键后缀（对应 {@link FieldSpec#helper()}）。 */
    public static final String KEY_SUFFIX_TOOLTIP = ".tooltip";

    /** label 语言键后缀。 */
    public static final String KEY_SUFFIX_LABEL = ".label";

    private QzArchitectConfigLocalization() {}

    /**
     * 为客户端偏好 schema 的**全部**键注册本地化代理渲染器（数量由 schema 决定，不在这里写死，
     * 避免新增键时注释与实现再次漂移）。
     *
     * @param registry 配置页字段渲染器注册表
     */
    public static void install(FieldRendererRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("registry must not be null");
        }
        LocalizingRenderer renderer = new LocalizingRenderer();
        for (String path : QzArchitectClientConfigSchema.paths()) {
            registry.registerPath(path, renderer);
        }
    }

    /**
     * @param path 字段完整 schema path
     * @return 该字段的 tooltip 语言键（{@code config.qz_architect.<键名>.tooltip}）
     */
    public static String tooltipKey(String path) {
        return languageKey(path, KEY_SUFFIX_TOOLTIP);
    }

    /**
     * @param path 字段完整 schema path
     * @return 该字段的 label 语言键（{@code config.qz_architect.<键名>.label}）
     */
    public static String labelKey(String path) {
        return languageKey(path, KEY_SUFFIX_LABEL);
    }

    /**
     * 语言文本可用时返回替换了 helper / label 的 {@link FieldSpec} 副本，否则原样返回（零分配）。
     *
     * <p>两个文本各判各的：只命中 label 时 helper 保持 Schema 原文，反之亦然；两者都未命中直接返回原实例。</p>
     *
     * @param spec 原字段元数据
     * @return 生效字段元数据
     */
    static FieldSpec localized(FieldSpec spec) {
        String helper = resolveOrNull(tooltipKey(spec.path()));
        String label = resolveOrNull(labelKey(spec.path()));
        if (helper == null && label == null) {
            return spec;
        }
        return new FieldSpec(spec.path(), spec.type(), spec.defaultValue(), spec.constraints(),
                label == null ? spec.label() : label, helper == null ? spec.helper() : helper,
                spec.widget(), spec.valueSpec());
    }

    /**
     * @param path   字段完整 schema path
     * @param suffix 语言键后缀
     * @return {@code config.qz_architect.<path 末段><suffix>}
     */
    private static String languageKey(String path, String suffix) {
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }
        int dot = path.lastIndexOf('.');
        String leaf = dot < 0 ? path : path.substring(dot + 1);
        return KEY_PREFIX + leaf + suffix;
    }

    /**
     * @param key 语言键
     * @return 命中文本；语言键缺失（原版 {@code I18n} 返回 key 本身）、空串或 null 一律返回 null
     */
    private static String resolveOrNull(String key) {
        String text = ClientFeedback.describe(key);
        if (text == null || text.isEmpty() || key.equals(text)) {
            return null;
        }
        return text;
    }

    /** 只替换 helper / label 的代理渲染器；控件选择仍按字段类型分发到默认渲染器。 */
    private static final class LocalizingRenderer implements FieldRenderer {

        /** 控件层：按字段类型分发的默认渲染器，本地化不参与控件选择。 */
        private final FieldRendererRegistry delegates = FieldRendererRegistry.defaultRegistry();

        @Override
        public SceneNode render(SceneRuntime rt, FieldSpec spec, DraftSignalAdapter adapter) {
            FieldRenderer delegate = delegates.resolve(spec);
            if (delegate == null) {
                throw new IllegalStateException("Missing default field renderer for " + spec.path());
            }
            return delegate.render(rt, localized(spec), adapter);
        }
    }
}
