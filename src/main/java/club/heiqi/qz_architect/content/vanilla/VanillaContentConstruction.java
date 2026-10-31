package club.heiqi.qz_architect.content.vanilla;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Result;
import club.heiqi.qz_architect.core.construction.ConstructionData.Status;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 消费共同内容解释。来源、正式记录与别名的材料和组成均不在此重复编码。 */
final class VanillaContentConstruction implements ConstructionCapability {

    private final ConstructionData.Interpreter interpreter;
    private final SpatialTransform transform;

    VanillaContentConstruction(ConstructionData.Interpreter interpreter, SpatialTransform transform) {
        this.interpreter = interpreter;
        this.transform = transform;
    }

    private Interpretation content(ConstructionData.Target target) {
        if (target.interpretation != null) return target.interpretation;
        try {
            return interpreter.interpret(target.content, transform);
        } catch (IOException error) {
            throw new IllegalArgumentException("施工内容解释失败：" + target.ref.id, error);
        }
    }

    private List<Placement> placements(Actual actual) {
        Interpretation root = content(actual.target);
        List<Placement> placements = new ArrayList<>();
        if (!actual.members.isEmpty()) {
            for (Actual member : actual.members) {
                Interpretation value = content(member.target);
                if (value.state == null || !value.problem.isEmpty()) return Collections.emptyList();
                if (value.hasCompanion) {
                    long x = Math.addExact(member.target.x, value.companionX),
                        y = Math.addExact(member.target.y, value.companionY),
                        z = Math.addExact(member.target.z, value.companionZ);
                    Actual other = null;
                    for (Actual candidate : actual.members)
                        if (candidate.target.x == x && candidate.target.y == y && candidate.target.z == z)
                            other = candidate;
                    if (other == null || !value.matchesCompanion(
                        content(other.target),
                        other.target.x - member.target.x,
                        other.target.y - member.target.y,
                        other.target.z - member.target.z)) return Collections.emptyList();
                }
                placements.add(new Placement(member.target, value.identity, value.state, value.tileEntity, member));
            }
            // 下半/床尾先安装，整组通知发生在全部成员写入之后。
            placements.sort((a, b) -> Boolean.compare(!content(a.target).primary(), !content(b.target).primary()));
        } else if (root.state != null && !root.hasCompanion)
            placements.add(new Placement(actual.target, root.identity, root.state, root.tileEntity, actual));
        return placements;
    }

    private Plan evaluate(Actual actual, Mode mode, boolean force, boolean planning) {
        Interpretation root = content(actual.target);
        if (!actual.problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, actual.problem), null);
        for (Actual member : actual.members)
            if (!member.problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, member.problem), null);
        if (root.state == null) return new Plan(Result.of(Status.UNSUPPORTED, root.problem), null);
        List<Placement> placements = placements(actual);
        if (placements.isEmpty()) return new Plan(
            Result.of(Status.UNSUPPORTED, root.problem.isEmpty() ? "安装组成缺少实际捕获且相互对应的成员" : root.problem),
            null);
        boolean satisfied = true, conflict = false;
        for (Placement member : placements) {
            Actual before = member.expected;
            boolean same = member.identity.equals(before.identity) && content(member.target).comparisonState()
                .equals(before.state) && member.tileEntity == before.tileEntity;
            satisfied &= same;
            conflict |= !before.solidSupport || !same && (mode == Mode.SURVIVAL ? !before.replaceable
                : !before.identity.equals("minecraft:air") || before.tileEntity);
        }
        if (satisfied) return new Plan(Result.of(Status.SATISFIED, ""), null);
        if (!root.problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, root.problem), null);
        if (root.dependent) return new Plan(Result.of(Status.CONFLICT, "该附属状态由所属主内容生成，等待现场更新"), null);
        if (root.identity.equals("minecraft:air") && !(mode == Mode.CREATIVE && force))
            return new Plan(Result.of(Status.CONFLICT, "目标空气格的现场须由玩家清理"), null);
        return installation(actual, placements, mode, force, planning, conflict);
    }

    private Plan installation(Actual actual, List<Placement> placements, Mode mode, boolean force,
        boolean planning, boolean conflict) {
        Interpretation root = content(actual.target);
        List<Material> materials = new ArrayList<>(), returned = new ArrayList<>();
        if (mode == Mode.SURVIVAL) for (Placement member : placements) {
            Interpretation value = content(member.target);
            if (value.primary()) {
                materials.addAll(value.materials);
                returned.addAll(value.returned);
            }
        }
        Material first = materials.isEmpty() || !planning && !root.primary() ? null : materials.get(0);
        if (conflict && !(mode == Mode.CREATIVE && force))
            return new Plan(new Result(Status.CONFLICT, first, "安装组存在主体冲突或缺少支撑，保留现场"), null);
        Action action = new Action(placements, mode == Mode.CREATIVE && force, materials, returned);
        return new Plan(new Result(Status.NEEDED, first, ""), action);
    }

    @Override
    public Result compare(ContentRecord target, Actual actual, Mode mode) {
        return evaluate(actual, mode, false, false).result;
    }

    @Override
    public Plan planStatic(ContentRecord target, Actual actual, Mode mode, boolean force) {
        Interpretation root = content(actual.target);
        if (!actual.problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, actual.problem), null);
        for (Actual member : actual.members)
            if (!member.problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, member.problem), null);
        if (root.state == null || !root.problem.isEmpty())
            return new Plan(Result.of(Status.UNSUPPORTED, root.problem), null);
        if (root.identity.equals("minecraft:air")) return new Plan(Result.of(Status.SATISFIED, ""), null);
        List<Placement> placements = placements(actual);
        if (placements.isEmpty())
            return new Plan(Result.of(Status.UNSUPPORTED, "安装组成缺少实际捕获且相互对应的成员"), null);
        if (root.dependent)
            return new Plan(Result.of(Status.CONFLICT, "该附属状态由所属主内容生成，等待现场更新"), null);
        boolean conflict = false;
        for (Placement member : placements)
            conflict |= !member.expected.solidSupport || !member.expected.replaceable;
        return installation(actual, placements, mode, force, true, conflict);
    }

    @Override
    public Plan plan(ContentRecord target, Actual actual, Mode mode, boolean force) {
        return evaluate(actual, mode, force, true);
    }
}
