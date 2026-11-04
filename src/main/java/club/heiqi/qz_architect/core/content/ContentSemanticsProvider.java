package club.heiqi.qz_architect.core.content;

/**
 * 纯 Java 语义扩展，通过 META-INF/services 声明并在首次语义快照前装配。
 * 实现只向 ContentSemantics.register/registerInput 贡献能力，不读取宿主类或请求语义快照。
 * 同一提供者类型在一个核心 ClassLoader 内只安装一次；目标内容缺席不影响语义装载。
 */
public interface ContentSemanticsProvider {

    void install();
}
