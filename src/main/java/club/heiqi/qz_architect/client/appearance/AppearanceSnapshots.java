package club.heiqi.qz_architect.client.appearance;

import java.io.IOException;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 后台按内容能力提取独立外观字段；预览缓存保存提取结果，完整库存与实体由来源管理。 */
public final class AppearanceSnapshots {
    public interface Capability { SemanticValue extract(SemanticValue source) throws IOException; }
    private static final ContentRegistry<Capability> REGISTRY = new ContentRegistry<>("appearance-snapshot");
    private AppearanceSnapshots() { }
    public static ContentRegistry<Capability> registry() { return REGISTRY; }
    /** 共享外观资料与网格沿同一能力版本失效；各职责的注册版本都只递增。 */
    public static long revision() { return Math.addExact(club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.currentRevision(),Math.addExact(REGISTRY.revision(), Math.addExact(AppearanceStates.revision(), AppearanceTransforms.revision()))); }
    public static ContentRegistry<Capability> snapshot() { return REGISTRY.snapshot(); }
    public static SemanticValue snapshot(ContentReader reader, long x, long y, long z, ContentRecord record) throws IOException {
        return snapshot(snapshot(), reader, x, y, z, record);
    }
    /** 后台一轮来源读取使用调用方持有的稳定注册快照。 */
    public static SemanticValue snapshot(ContentRegistry<Capability> capabilities, ContentReader reader, long x, long y, long z, ContentRecord record) throws IOException {
        Capability capability = capabilities.find(record.contract);
        SemanticValue source = null;
        if ("forge:block_source".equals(record.contract)) {
            source = record.value;
            SemanticValue identity = field(source, "identity");
            capability = identity != null && identity.type == SemanticValue.Type.TEXT ? capabilities.find(identity.text()) : null;
        } else if (capability != null) {
            final SemanticValue[] saved = { null };
            reader.readAttachments(x, y, z, attachment -> {
                if ("forge:creative_block_source".equals(attachment.contract)) {
                    if (saved[0] != null) throw new IOException("重复完整外观来源");
                    saved[0] = field(attachment.value, "data");
                }
            });
            source = saved[0];
        }
        return capability == null ? VanillaBlockAppearance.snapshot(record) : source == null ? null : capability.extract(source);
    }
    /** 专用快照可声明相对格位依赖，读取器只按需访问这些实际格位。 */
    public static java.util.List<SemanticValue> dependencies(SemanticValue snapshot) {
        SemanticValue dependencies = field(snapshot, "relative_neighbors");
        return dependencies == null ? java.util.Collections.emptyList() : dependencies.list();
    }
    static net.minecraft.nbt.NBTTagCompound nbt(SemanticValue snapshot) {
        SemanticValue raw = field(snapshot, "raw");
        if (raw == null || raw.type != SemanticValue.Type.BYTES) throw new IllegalArgumentException("外观快照缺少独立字节");
        try { return club.heiqi.qz_architect.platform.forge.content.NbtSnapshot.decode(raw.bytes()); }
        catch (IOException error) { throw new IllegalArgumentException("外观快照损坏", error); }
    }
    static SemanticValue field(SemanticValue value, String key) {
        return value != null && value.type == SemanticValue.Type.PROPERTIES ? value.propertyValues().get(key) : null;
    }
}
