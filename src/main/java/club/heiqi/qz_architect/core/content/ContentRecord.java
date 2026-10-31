package club.heiqi.qz_architect.core.content;

import java.util.Objects;

/** 分区规定记录含义，存储保存契约和值，业务属性由对应能力解释。 */
public final class ContentRecord {

    public static final String ENTRY = "qz:entry";
    public static final String SOURCE = "qz:source";
    public static final String COMPOSITE = "qz:composite";
    public static final String ANNEX = "qz:annex";
    public static final String ENTITY = "qz:entity";
    public final RecordRef ref;
    public final String contract;
    public final SemanticValue value;

    public ContentRecord(RecordRef ref, String contract, SemanticValue value) {
        if (!contract.contains(":")) throw new IllegalArgumentException("契约需要命名空间");
        this.ref = Objects.requireNonNull(ref);
        this.contract = contract;
        this.value = Objects.requireNonNull(value);
    }
}
