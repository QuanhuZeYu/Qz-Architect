package club.heiqi.qz_architect.client.appearance;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 外观内容适配器共用 Forge 来源包装，正式合同的编解码由各内容贡献者完成。 */
final class ForgeAppearanceRecords {

    private ForgeAppearanceRecords() {}

    static String identity(ContentRecord record) {
        if (record == null) return null;
        if (ContentRecord.ENTRY.equals(record.ref.partition)) return record.contract;
        if (!"forge:block_source".equals(record.contract) || !"forge".equals(text(record.value, "platform"))
            || !"1.7.10".equals(text(record.value, "game_version"))) return null;
        return text(record.value, "identity");
    }

    static int metadata(ContentRecord record) {
        if (record == null || identity(record) == null) return -1;
        SemanticValue number = AppearanceSnapshots.field(record.value, "metadata");
        return number != null && number.type == SemanticValue.Type.INT && number.bits() >= 0 && number.bits() < 16
            ? (int) number.bits()
            : -1;
    }

    static ContentRecord source(ContentRecord record, String identity, int metadata) {
        return new ContentRecord(
            new RecordRef(ContentRecord.SOURCE, record.ref.id),
            "forge:block_source",
            SemanticValue.properties(
                SemanticValue.property("platform", SemanticValue.text("forge")),
                SemanticValue.property("game_version", SemanticValue.text("1.7.10")),
                SemanticValue.property("identity", SemanticValue.text(identity)),
                SemanticValue.property("metadata", SemanticValue.intValue(metadata))));
    }

    static SemanticValue replace(SemanticValue value, String name, SemanticValue field) {
        Map<String, SemanticValue> fields = new TreeMap<>(value.propertyValues());
        fields.put(name, field);
        ArrayList<SemanticValue.Property> result = new ArrayList<>();
        for (Map.Entry<String, SemanticValue> entry : fields.entrySet())
            result.add(SemanticValue.property(entry.getKey(), entry.getValue()));
        return SemanticValue.properties(result.toArray(new SemanticValue.Property[0]));
    }

    private static String text(SemanticValue value, String name) {
        SemanticValue field = AppearanceSnapshots.field(value, name);
        return field != null && field.type == SemanticValue.Type.TEXT ? field.text() : null;
    }
}
