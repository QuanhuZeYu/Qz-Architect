package club.heiqi.qz_architect.client;

import java.util.UUID;

import net.minecraft.util.Vec3;

import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 工作对象仍按包围框点选，但框先应用同一客户端显示与世界分层条件。 */
final class ClientInstancePicking {

    private ClientInstancePicking() {}

    static UUID pick(Iterable<InstanceFacts> instances, ClientInstanceWorkspace workspace, int dimension,
        Vec3 eye, Vec3 look, double reach, double blockDistance) {
        look = look.normalize();
        UUID selected = null;
        double nearest = Math.min(reach, blockDistance);
        for (InstanceFacts facts : instances) {
            if (facts.dimension != dimension || !facts.contentAvailable()) continue;
            InstanceView view = workspace.view(facts.id);
            if (view == null || !view.enabled || view.opacity == 0) continue;
            long[] a = facts.transform.cell(0, 0, 0);
            long[] b = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
            long[] min = new long[3], max = new long[3];
            for (int axis = 0; axis < 3; axis++) {
                min[axis] = Math.min(a[axis], b[axis]);
                max[axis] = Math.addExact(Math.max(a[axis], b[axis]), 1);
            }
            if (view.layered) {
                if (facts.transform.basis()[1] < 0) max[1] = Math.addExact(max[1], 1);
                min[1] = Math.max(min[1], view.minY);
                if (view.maxY < max[1] - 1) max[1] = view.maxY + 1;
                if (min[1] >= max[1]) continue;
            }
            double distance = PreviewPicking.intersection(min, max, eye, look);
            if (distance <= nearest && (selected == null || distance < nearest || facts.id.compareTo(selected) < 0)) {
                nearest = distance;
                selected = facts.id;
            }
        }
        return selected;
    }
}
