package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** BUILD 与源预算共用的闭合判据；只解释存储内容，不读取世界，不扩大组。 */
public final class PlacementAssemblyRules {
    private final MinecraftContentRules rules;
    public PlacementAssemblyRules(MinecraftContentRules rules) { this.rules = Objects.requireNonNull(rules, "rules"); }

    public ConversionResult<BlueprintContent> transform(BlueprintContent source, OrthogonalTransform transform) throws IOException {
        ConversionResult<BlueprintContent> result = rules.transform(source, transform);
        if (result.kind() != ConversionResult.Kind.SUPPORTED) return result;
        BlueprintContent target = result.value();
        if (!rules.hasRelations(source) || !rules.hasRelations(target)) {
            return ConversionResult.unsupported("No content assembly relations capability");
        }
        ContentRelations before = rules.relations(source);
        ContentRelations after = rules.relations(target);
        if (!Objects.equals(transformedOffset(before.partner(source), transform), after.partner(target))
            || !Objects.equals(transformedOffset(before.groupPartner(source), transform), after.groupPartner(target))) {
            return ConversionResult.unsupported("Transformed assembly relation does not match transformed member positions");
        }
        return result;
    }

    public boolean completePair(BlueprintContent first, BlueprintContent second) throws IOException {
        ContentRelations a = rules.relations(first);
        ContentRelations b = rules.relations(second);
        RelativeOffset offset = a.partner(first);
        if (offset == null || (offset.x() == 0 && offset.y() == 0 && offset.z() == 0)) return false;
        if (!opposite(offset, b.partner(second)) || !a.compatible(first, second) || !b.compatible(second, first)) return false;
        RelativeOffset groupA = a.groupPartner(first);
        RelativeOffset groupB = b.groupPartner(second);
        return groupA == null && groupB == null || groupA != null && groupA.equals(offset)
            && opposite(groupA, groupB) && a.canonicalAnchor(first) != b.canonicalAnchor(second);
    }

    public boolean providesGroupPrice(BlueprintContent content) throws IOException {
        ContentRelations relations = rules.relations(content);
        return relations.groupPartner(content) == null || relations.canonicalAnchor(content);
    }

    private static boolean opposite(RelativeOffset a, RelativeOffset b) {
        return b != null && a.x() == Math.negateExact(b.x()) && a.y() == Math.negateExact(b.y())
            && a.z() == Math.negateExact(b.z());
    }

    public static RelativeOffset transformedOffset(RelativeOffset offset, OrthogonalTransform transform) {
        if (offset == null) return null;
        long[] input = { offset.x(), offset.y(), offset.z() };
        long[] output = new long[3];
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                output[row] = Math.addExact(output[row], Math.multiplyExact(transform.get(row, column), input[column]));
            }
        }
        return new RelativeOffset(output[0], output[1], output[2]);
    }
}
