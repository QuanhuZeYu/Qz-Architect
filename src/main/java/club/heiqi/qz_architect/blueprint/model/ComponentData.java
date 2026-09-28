package club.heiqi.qz_architect.blueprint.model;

import java.util.Arrays;
import java.util.Objects;

/** 有身份的不可变组件字节；payload 由所属 codec 按 schema 拥有，声明格式不授予猜读、解码或应用权限，未知 schema 只能原样保留。 */
public final class ComponentData {
    public static final ContentId BLOCK_ENTITY = ContentId.parse("minecraft:block_entity");
    public static final SchemaRef MINECRAFT_1_7_10_NBT =
        new SchemaRef(ContentId.parse("minecraft:1.7.10/block_entity_nbt"), 0);

    private final ContentId id;
    private final SchemaRef schema;
    private final String sourceFormat;
    private final byte[] payload;

    public ComponentData(ContentId id, SchemaRef schema, String sourceFormat, byte[] payload) {
        this.id = Objects.requireNonNull(id, "id");
        this.schema = Objects.requireNonNull(schema, "schema");
        this.sourceFormat = sourceFormat;
        this.payload = Objects.requireNonNull(payload, "payload").clone();
    }

    public ContentId getId() { return id; }
    public SchemaRef getSchema() { return schema; }
    public String getSourceFormat() { return sourceFormat; }
    public int size() { return payload.length; }
    public byte[] getPayload() { return payload.clone(); }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ComponentData)) return false;
        ComponentData that = (ComponentData) other;
        return id.equals(that.id) && schema.equals(that.schema)
            && Objects.equals(sourceFormat, that.sourceFormat) && Arrays.equals(payload, that.payload);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hash(id, schema, sourceFormat) + Arrays.hashCode(payload);
    }
}
