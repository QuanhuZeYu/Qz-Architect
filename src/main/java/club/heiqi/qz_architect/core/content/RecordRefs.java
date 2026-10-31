package club.heiqi.qz_architect.core.content;

import java.io.IOException;
import java.util.Map;

/**
 * 内容契约通过通用属性结构表达引用，由明确声明引用的契约在读取边界解析。
 * 存储负责透传未知契约的属性。
 */
public final class RecordRefs {

    private RecordRefs() {}

    public static SemanticValue value(RecordRef ref) {
        return SemanticValue.properties(
            SemanticValue.property("partition", SemanticValue.text(ref.partition)),
            SemanticValue.property("id", SemanticValue.longValue(ref.id)));
    }

    public static RecordRef read(SemanticValue value) throws IOException {
        if (value == null || value.type != SemanticValue.Type.PROPERTIES) throw new IOException("记录引用需要属性结构");
        Map<String, SemanticValue> fields = value.propertyValues();
        SemanticValue partition = fields.get("partition"), id = fields.get("id");
        if (fields.size() != 2 || partition == null
            || partition.type != SemanticValue.Type.TEXT
            || id == null
            || id.type != SemanticValue.Type.LONG) throw new IOException("记录引用字段或类型错误");
        try {
            return new RecordRef(partition.text(), id.bits());
        } catch (IllegalArgumentException e) {
            throw new IOException("非法记录引用", e);
        }
    }
}
