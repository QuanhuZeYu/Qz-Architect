package club.heiqi.qz_architect.core.model;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

import club.heiqi.qz_architect.core.capture.ContentAssembler;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.content.ContentComponent;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;

/** 单次建模后台独占来源和语义快照。预览查询占用，发布才解析正式状态与附件。 */
public final class ModelSources implements Closeable, Voxel.Lookup {

    private static final int OPEN_CARDS = 8;
    private final Function<BlueprintIdentity, Path> files;
    private final BooleanSupplier active;
    private final Predicate<String> transparent;
    private final ContentSemantics semantics = ContentSemantics.snapshot();
    private final Map<BlueprintIdentity, ModelSourceReader> readers = new LinkedHashMap<>(OPEN_CARDS, 0.75f, true);
    private Geometry target;
    private Interpretation[] palette = new Interpretation[0];
    private Appearance[][] appearances;
    private boolean closed;

    public ModelSources(Function<BlueprintIdentity, Path> files, BooleanSupplier active, Predicate<String> transparent) {
        this.files = Objects.requireNonNull(files);
        this.active = Objects.requireNonNull(active);
        this.transparent = Objects.requireNonNull(transparent);
    }

    /** 发布前固定最终几何。跨格关系必须同时通过裁剪、覆盖和实例姿态检查。 */
    public void target(Geometry geometry) {
        target = Objects.requireNonNull(geometry);
    }

    public void palette(Interpretation[] materials) {
        palette = materials.clone();
        appearances = null;
    }

    private Interpretation material(int slot) throws IOException {
        if (slot < 0 || slot >= palette.length || palette[slot] == null) {
            throw new IOException("没有绑定材料槽：" + slot);
        }
        return palette[slot];
    }

    private ContentRecord entry(Voxel voxel) throws IOException {
        ModelSourceReader reader = reader(voxel.card);
        ContentRecord root = reader.cell(voxel.x, voxel.y, voxel.z);
        return leaf(reader, root, voxel.x, voxel.y, voxel.z);
    }

    /** 单格可视状态按正式发布所用的姿态解释，不包含读卡器或任何宿主对象。 */
    public static final class Appearance {
        public final String identity;
        public final SemanticValue state;

        private Appearance(String identity, SemanticValue state) {
            this.identity = identity;
            this.state = state;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Appearance)) return false;
            Appearance that = (Appearance) other;
            return identity.equals(that.identity) && Objects.equals(state, that.state);
        }

        @Override
        public int hashCode() {
            return 31 * identity.hashCode() + Objects.hashCode(state);
        }
    }

    public Appearance appearance(Voxel voxel) throws IOException {
        check();
        if (voxel.card != null) {
            ContentRecord source = entry(voxel);
            ModelSourceReader reader = reader(voxel.card);
            Interpretation value = reader.interpret(semantics, source, voxel.x, voxel.y, voxel.z, orientation(voxel));
            return new Appearance(value.identity, value.state);
        }
        Interpretation value = material(voxel.material);
        int pose = voxel.turns + (voxel.mirror ? 4 : 0);
        if (appearances == null) appearances = new Appearance[palette.length][8];
        Appearance[] variants = appearances[voxel.material];
        if (variants[pose] == null) {
            SemanticValue state = pose == 0 ? value.localState
                : semantics.transformState(value.identity, value.localState, orientation(voxel));
            variants[pose] = new Appearance(value.identity, state);
        }
        return variants[pose];
    }

    @FunctionalInterface
    public interface MaterialVisitor {
        void accept(Appearance material, boolean independent) throws IOException;
    }

    /**
     * 按源卡空间页枚举替换节点实际匹配的身份和局部状态。组成成员与独立方块可能同名同态，
     * 调用者须能识别会拆散组成的替换。与外观预览不同，这里不旋转状态、不抽样。
     */
    public void visitMaterials(ModelCard card, MaterialVisitor visitor) throws IOException {
        ModelSourceReader input = reader(card);
        input.cells((x, y, z, root) -> {
            check();
            ContentRecord entry = leaf(input, root, Math.toIntExact(x), Math.toIntExact(y), Math.toIntExact(z));
            if (!transparent.test(entry.contract)) {
                visitor.accept(new Appearance(entry.contract, entry.value), entry == root);
            }
        });
    }

    /** 直接查询换材的原始局部状态，不解析实际施工才需要的附件和空间关系。 */
    public Appearance sourceMaterial(Voxel voxel) throws IOException {
        ContentRecord source = entry(voxel);
        return new Appearance(source.contract, source.value);
    }

    /** 预览可按真实内容身份分色，材料槽未绑定时与正式发布一样报告错误。 */
    public String identity(Voxel voxel) throws IOException {
        return voxel.card == null ? material(voxel.material).identity : entry(voxel).contract;
    }

    @Override
    public boolean matches(Voxel voxel, int slot) throws IOException {
        Interpretation material = material(slot);
        if (voxel.card == null) return voxel.material == slot;
        ContentRecord entry = entry(voxel);
        return entry.contract.equals(material.identity) && sameMaterialState(entry.value, material.localState);
    }

    @Override
    public int replacement(Voxel voxel, ModelField[] from, int x, int y, int z, long index) throws IOException {
        // 每格只读一次源状态；动态端口仍在该格求值。按实际建材匹配，作者可把不同槽绑定成同一种方块。
        ContentRecord record = voxel.card == null ? null : entry(voxel);
        Interpretation generated = record == null ? material(voxel.material) : null;
        String identity = record == null ? generated.identity : record.contract;
        SemanticValue state = record == null ? generated.localState : record.value;
        for (int i = 0; i < from.length; i++) {
            Interpretation candidate = material(Geometry.integer(from[i].value(x, y, z, index)));
            if (identity.equals(candidate.identity) && sameMaterialState(state, candidate.localState)) return i;
        }
        return -1;
    }

    /** 早期源卡省略默认的完整标记。只容许显式 true 与缺省互认，缺口、方向和变体仍逐项匹配。 */
    public static boolean sameMaterialState(SemanticValue a, SemanticValue b) {
        if (Objects.equals(a, b)) return true;
        if (a == null || b == null) return false;
        if (a.type != SemanticValue.Type.PROPERTIES || b.type != SemanticValue.Type.PROPERTIES) return false;
        boolean marked = SemanticFields.flag(a, "semantic_complete");
        if (marked == SemanticFields.flag(b, "semantic_complete")) return false;
        Map<String, SemanticValue> full = (marked ? a : b).propertyValues();
        Map<String, SemanticValue> legacy = (marked ? b : a).propertyValues();
        if (full.size() != legacy.size() + 1 || legacy.containsKey("semantic_complete")) return false;
        for (Map.Entry<String, SemanticValue> field : legacy.entrySet()) {
            if (!field.getValue().equals(full.get(field.getKey()))) return false;
        }
        return true;
    }

    private void check() throws IOException {
        if (closed || !active.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new IOException("建模读取已结束");
        }
    }

    private ModelSourceReader reader(ModelCard card) throws IOException {
        check();
        ModelSourceReader reader = readers.get(card.identity);
        if (reader != null) {
            reader.checkSize(card);
            return reader;
        }
        Path path = files.apply(card.identity);
        if (path == null) {
            throw new IOException("找不到蓝图实例来源：" + card.name);
        }
        if (readers.size() == OPEN_CARDS) {
            BlueprintIdentity oldest = readers.keySet().iterator().next();
            readers.remove(oldest).close();
        }
        reader = new ModelSourceReader(path, card, active);
        readers.put(card.identity, reader);
        return reader;
    }

    @Override
    public boolean present(ModelCard card, int x, int y, int z) throws IOException {
        ModelSourceReader reader = reader(card);
        ContentRecord root = reader.cell(x, y, z);
        return !transparent.test(leaf(reader, root, x, y, z).contract);
    }

    private static ContentRecord leaf(ModelSourceReader reader, ContentRecord root, int x, int y, int z)
        throws IOException {
        ContentRecord entry = root;
        if (ContentRecord.COMPOSITE.equals(root.ref.partition)) {
            entry = reader.member(component(parts(root), x, y, z));
        }
        if (!ContentRecord.ENTRY.equals(entry.ref.partition)) {
            throw new IOException("实例需要独立正式条目，不能直接复制来源或嵌套组成：" + entry.ref);
        }
        return entry;
    }

    private static List<ContentComponent> parts(ContentRecord root) throws IOException {
        SemanticValue raw = SemanticFields.get(root.value, "parts");
        if (raw == null || raw.type != SemanticValue.Type.LIST || root.value.propertyValues().size() != 1
            || raw.list().size() > ConstructionTargets.MAX_MEMBERS) {
            throw new IOException("无法按格位重建扩展组成：" + root.ref);
        }
        for (SemanticValue part : raw.list()) {
            if (SemanticFields.text(part, "role") == null || part.propertyValues().size() != 5) {
                throw new IOException("组成成员含无法迁移的字段：" + root.ref);
            }
        }
        return ContentSemantics.components(root);
    }

    private static ContentComponent component(List<ContentComponent> parts, int x, int y, int z) throws IOException {
        ContentComponent found = null;
        for (ContentComponent part : parts) {
            if (part.x == x && part.y == y && part.z == z) {
                if (found != null) {
                    throw new IOException("组成成员格位重复");
                }
                found = part;
            }
        }
        if (found == null) {
            throw new IOException("组成不包含当前格位");
        }
        return found;
    }

    private static SpatialTransform orientation(Voxel voxel) {
        SpatialTransform transform = SpatialTransform.identity(1, 1, 1);
        if (voxel.mirror) {
            transform = transform.mirror(Axis.X, Frame.WORLD);
        }
        return transform.rotate(Axis.Y, voxel.turns, Frame.WORLD);
    }

    public RecordRef material(ContentAssembler entries, Voxel voxel, String identity, SemanticValue localState)
        throws IOException {
        check();
        SemanticValue state = semantics.transformState(identity, localState, orientation(voxel));
        return entries.content(identity, state);
    }

    /** 附件与正式条目都写入本次装配器；任何失败均由上层放弃整次发布。 */
    public RecordRef write(ContentAssembler entries, Voxel voxel, long x, long y, long z) throws IOException {
        if (voxel.card == null) {
            throw new IOException("实例写入需要蓝图来源");
        }
        ModelSourceReader reader = reader(voxel.card);
        ContentRecord root = reader.cell(voxel.x, voxel.y, voxel.z);
        ContentRecord entry = leaf(reader, root, voxel.x, voxel.y, voxel.z);
        if (transparent.test(entry.contract)) {
            throw new IOException("透明格位不能作为实例内容写入");
        }
        SpatialTransform transform = orientation(voxel).alignCell(voxel.x, voxel.y, voxel.z, x, y, z);
        ContentRecord source = copyAttachments(reader, entries, voxel, entry, x, y, z);
        Interpretation content = semantics.interpret(entry, source, transform);
        if (content.state == null || !content.components.isEmpty()) {
            throw new IOException("实例条目不是独立方块：" + entry.contract);
        }
        checkReferences(content.state);
        if (content.hasCompanion) {
            verifyCompanion(reader, voxel, transform, content);
        }
        // 后续反查最终几何可能打开其他卡片，不能再依赖原读取器仍在缓存中。
        verifyRelations(voxel, transform, content.sourceRelations());
        RecordRef ref = entries.content(content.identity, content.state);
        if (root == entry) {
            return ref;
        }
        return compose(entries, voxel, root, transform, x, y, z, ref);
    }

    private ContentRecord copyAttachments(ModelSourceReader reader, ContentAssembler entries, Voxel voxel,
        ContentRecord entry, long x, long y, long z) throws IOException {
        String contract = semantics.sourceContract(entry);
        ContentRecord[] source = { null };
        reader.attachments(voxel, attachment -> {
            SemanticValue data = SemanticFields.get(attachment.value, "data");
            if (data == null || attachment.value.propertyValues().size() != 4) {
                throw new IOException("无法重定位附加资料：" + attachment.ref);
            }
            if (attachment.contract.equals(contract)) {
                if (source[0] != null) {
                    throw new IOException("来源附件重复：" + contract);
                }
                source[0] = attachment;
            }
            // 单格库存及来源备份是独立值，保持原始载荷，仅重建归属。
            checkReferences(data);
            entries.attachment(x, y, z, attachment.contract, data);
        });
        if (contract != null && source[0] == null) {
            throw new IOException("缺少正式语义所需来源：" + contract);
        }
        return source[0];
    }

    /** 原图记录号在新本体内无意义；只有经组成装配器显式重建的引用才能写出。 */
    private static void checkReferences(SemanticValue value) throws IOException {
        if (value.type == SemanticValue.Type.LIST) {
            for (SemanticValue child : value.list()) {
                checkReferences(child);
            }
        } else if (value.type == SemanticValue.Type.PROPERTIES) {
            Map<String, SemanticValue> fields = value.propertyValues();
            if (fields.containsKey("partition") && fields.containsKey("id")) {
                throw new IOException("实例含有无法独立迁移的记录引用");
            }
            for (SemanticValue child : fields.values()) {
                checkReferences(child);
            }
        }
    }

    private void verifyCompanion(ModelSourceReader reader, Voxel voxel, SpatialTransform transform,
        Interpretation content) throws IOException {
        int x = Math.addExact(voxel.x, content.companionX);
        int y = Math.addExact(voxel.y, content.companionY);
        int z = Math.addExact(voxel.z, content.companionZ);
        ContentRecord peer = leaf(reader, reader.cell(x, y, z), x, y, z);
        Interpretation other = reader.interpret(semantics, peer, x, y, z, transform);
        if (!content.matchesCompanion(other, content.companionX, content.companionY, content.companionZ)) {
            throw new IOException("实例方块缺少相互匹配的成员：" + content.identity);
        }
        verifyPoint(voxel, transform, x, y, z);
    }

    private void verifyRelations(Voxel voxel, SpatialTransform transform, SemanticValue relations) throws IOException {
        if (relations.type == SemanticValue.Type.LIST) {
            for (SemanticValue child : relations.list()) {
                verifyRelations(voxel, transform, child);
            }
        } else if (relations.type == SemanticValue.Type.PROPERTIES) {
            // 与 ContentSemantics.transformRelations 一致，嵌套状态不是关系坐标。
            Map<String, SemanticValue> fields = relations.propertyValues();
            if (fields.containsKey("x")) {
                verifyPoint(voxel, transform, fields.get("x").bits(), fields.get("y").bits(), fields.get("z").bits());
            }
            for (Map.Entry<String, SemanticValue> field : fields.entrySet()) {
                if (!field.getKey().equals("state") && !field.getKey().equals("properties")) {
                    verifyRelations(voxel, transform, field.getValue());
                }
            }
        }
    }

    private void verifyPoint(Voxel voxel, SpatialTransform transform, long x, long y, long z) throws IOException {
        if (target == null) {
            throw new IOException("校验实例关联需要最终几何");
        }
        long[] point = transform.cell(x, y, z);
        Bounds bounds = target.bounds;
        Voxel other = null;
        if (point[0] >= 0 && point[0] < bounds.sizeX() && point[1] >= 0 && point[1] < bounds.sizeY()
            && point[2] >= 0 && point[2] < bounds.sizeZ()) {
            other = target.at(bounds.minX + (int) point[0], bounds.minY + (int) point[1],
                bounds.minZ + (int) point[2], this);
        }
        if (other == null || other.card == null || !voxel.card.identity.equals(other.card.identity)
            || other.turns != voxel.turns || other.mirror != voxel.mirror || other.x != x || other.y != y
            || other.z != z) {
            throw new IOException("实例关联格位被裁剪或覆盖：" + voxel.card.name + " (" + x + ", " + y + ", " + z + ")");
        }
    }

    private RecordRef compose(ContentAssembler entries, Voxel voxel, ContentRecord root, SpatialTransform transform,
        long x, long y, long z, RecordRef ref) throws IOException {
        List<ContentComponent> parts = parts(root);
        ContentComponent current = component(parts, voxel.x, voxel.y, voxel.z);
        ModelSourceReader reader = reader(voxel.card);
        for (ContentComponent part : parts) {
            reader.checkOwner(root, part);
        }
        for (ContentComponent part : parts) {
            verifyPoint(voxel, transform, part.x, part.y, part.z);
        }
        // 同一来源可被散布多次；用目标原点和姿态分隔不同实例的组。
        long[] origin = transform.cell(0, 0, 0);
        String key = voxel.card.identity + ":" + root.ref.id + ":" + voxel.turns + ":" + voxel.mirror
            + ":" + origin[0] + ":" + origin[1] + ":" + origin[2];
        return entries.compositePart(root.contract, key, parts.size(), x, y, z, current.role, ref);
    }

    @Override
    public void close() throws IOException {
        closed = true;
        target = null;
        IOException failure = null;
        for (ModelSourceReader reader : readers.values()) {
            try {
                reader.close();
            } catch (IOException error) {
                if (failure == null) {
                    failure = error;
                } else {
                    failure.addSuppressed(error);
                }
            }
        }
        readers.clear();
        if (failure != null) {
            throw failure;
        }
    }
}
