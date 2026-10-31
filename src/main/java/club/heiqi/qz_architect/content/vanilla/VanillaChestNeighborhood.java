package club.heiqi.qz_architect.content.vanilla;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 箱体配对来自蓝图格位，兼容既有独立箱体记录；库存附件仍各自归属原格位。 */
public final class VanillaChestNeighborhood implements ConstructionData.Neighborhood {

    private static final VanillaChestNeighborhood INSTANCE = new VanillaChestNeighborhood();
    private static final int[][] OFFSETS = {
        { -1, 0, 0 }, { 1, 0, 0 }, { 0, 0, -1 }, { 0, 0, 1 },
        { -2, 0, 0 }, { 2, 0, 0 }, { 0, 0, -2 }, { 0, 0, 2 },
        { -1, 0, -1 }, { -1, 0, 1 }, { 1, 0, -1 }, { 1, 0, 1 }
    };

    private VanillaChestNeighborhood() {}

    public static ConstructionData.Neighborhood forContent(Interpretation content) {
        return content != null && content.state != null && content.problem.isEmpty()
            && (content.identity.equals("minecraft:chest")
            || content.identity.equals("minecraft:trapped_chest")) ? INSTANCE : null;
    }

    @Override
    public int size() {
        return OFFSETS.length;
    }

    @Override
    public int offset(int index, int axis) {
        return OFFSETS[index][axis];
    }

    @Override
    public Target select(Target origin, List<Target> neighbors, SpatialTransform transform) {
        Target partner = null;
        for (Target candidate : neighbors) {
            if (!adjacent(origin, candidate) || !same(origin, candidate)) continue;
            if (partner != null) return problem(origin, "蓝图箱体存在多个同类型邻箱，无法组成双箱");
            partner = candidate;
        }
        if (partner == null) return origin;
        for (Target candidate : neighbors)
            if (candidate != origin && adjacent(partner, candidate) && same(partner, candidate))
                return problem(origin, "蓝图箱体配对不唯一，保留整组现场");
        if (!partner.interpretation.problem.isEmpty()) return problem(origin, "蓝图双箱成员语义不完整");
        String facing = SemanticFields.text(origin.interpretation.state, "facing");
        if (!java.util.Objects.equals(facing, SemanticFields.text(partner.interpretation.state, "facing")))
            return problem(origin, "蓝图双箱朝向不一致");
        double[] direction = transform.direction(partner.x - origin.x, partner.y - origin.y, partner.z - origin.z);
        boolean acrossX = "north".equals(facing) || "south".equals(facing);
        boolean acrossZ = "east".equals(facing) || "west".equals(facing);
        if (direction[1] != 0 || !(acrossX && direction[0] != 0 || acrossZ && direction[2] != 0))
            return problem(origin, "蓝图双箱配对轴与目标朝向不兼容");
        List<Target> members = Arrays.asList(origin, partner);
        return new Target(origin.x, origin.y, origin.z, origin.ref, origin.content, members, 0, origin.interpretation);
    }

    private static boolean adjacent(Target a, Target b) {
        return a.y == b.y && Math.abs(a.x - b.x) + Math.abs(a.z - b.z) == 1;
    }

    private static boolean same(Target a, Target b) {
        return b.interpretation != null && a.interpretation.identity.equals(b.interpretation.identity);
    }

    private static Target problem(Target origin, String reason) {
        return new Target(origin.x, origin.y, origin.z, origin.ref, origin.content, Collections.emptyList(), 0,
            origin.interpretation.withProblem(reason));
    }
}
