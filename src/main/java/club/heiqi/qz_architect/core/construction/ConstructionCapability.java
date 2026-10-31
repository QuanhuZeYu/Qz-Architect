package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 内容适配解释恢复意图，平台在宿主线程提供已加载现场及真实结果，材料退款归结算端口裁决。 */
public interface ConstructionCapability extends ConstructionData.Capability {

    enum Disposition {
        APPLIED,
        UNCHANGED,
        UNKNOWN
    }

    /** 动作携带正式语义状态，由版本适配器在写入边界编码；expected 用于现场并发核对。 */
    final class Placement {

        public final ConstructionData.Target target;
        public final String identity;
        public final SemanticValue state;
        public final boolean tileEntity;
        public final ConstructionData.Actual expected;

        public Placement(ConstructionData.Target target, String identity, SemanticValue state, boolean tileEntity,
            ConstructionData.Actual expected) {
            this.target = Objects.requireNonNull(target);
            this.identity = Objects.requireNonNull(identity);
            this.state = Objects.requireNonNull(state);
            this.tileEntity = tileEntity;
            this.expected = Objects.requireNonNull(expected);
        }
    }

    final class Action {

        public final ConstructionData.Target target;
        public final String identity;
        public final SemanticValue state;
        public final ConstructionData.Actual expected;
        public final boolean force;
        public final List<ConstructionData.Material> materials;
        /** 已确认安装完成才产生的容器或副产物；未知结果保留预扣而不生成。 */
        public final List<ConstructionData.Material> returned;
        public final List<Placement> placements;

        public Action(ConstructionData.Target target, String identity, SemanticValue state,
            ConstructionData.Actual expected, boolean force, List<ConstructionData.Material> materials) {
            this(Collections.singletonList(new Placement(target, identity, state, false, expected)), force, materials);
        }

        public Action(List<Placement> placements, boolean force, List<ConstructionData.Material> materials) {
            this(placements, force, materials, Collections.emptyList());
        }

        public Action(List<Placement> placements, boolean force, List<ConstructionData.Material> materials,
            List<ConstructionData.Material> returned) {
            this.returned = Collections.unmodifiableList(new ArrayList<>(returned));
            if (placements.isEmpty() || placements.size() > 64) throw new IllegalArgumentException("安装动作成员数无效");
            this.placements = Collections.unmodifiableList(new ArrayList<>(placements));
            Placement first = placements.get(0);
            this.target = first.target;
            this.identity = first.identity;
            this.state = first.state;
            this.expected = first.expected;
            this.force = force;
            this.materials = Collections.unmodifiableList(new ArrayList<>(materials));
        }
    }

    final class Plan {

        public final ConstructionData.Result result;
        public final Action action;

        public Plan(ConstructionData.Result result, Action action) {
            this.result = Objects.requireNonNull(result);
            this.action = action;
            if ((action != null) != (result.status == ConstructionData.Status.NEEDED))
                throw new IllegalArgumentException("可恢复结果必须带动作");
        }
    }

    final class Outcome {

        public final Disposition disposition;
        public final boolean completed;
        public final List<ConstructionData.Material> used, returned;
        public final String reason;

        public Outcome(Disposition disposition, boolean completed, List<ConstructionData.Material> used,
            List<ConstructionData.Material> returned, String reason) {
            this.disposition = Objects.requireNonNull(disposition);
            this.completed = completed;
            this.used = Collections.unmodifiableList(new ArrayList<>(used));
            this.returned = Collections.unmodifiableList(new ArrayList<>(returned));
            this.reason = Objects.requireNonNull(reason);
            if (disposition != Disposition.APPLIED && (completed || !used.isEmpty() || !returned.isEmpty()))
                throw new IllegalArgumentException("未执行或未知结果不能声明完成与材料结算");
        }
    }

    /** 所有方法由宿主调用；prepare 返回 false 时保留推进位置，等待平台回调唤醒。 */
    interface Source extends ConstructionData.Source {

        boolean prepare(ConstructionData.Target target) throws IOException;

        default boolean prepare(ConstructionData.Target target, long deadline) throws IOException {
            return prepare(target);
        }

        Outcome execute(Action action) throws IOException;

        void release();
    }

    Plan plan(ContentRecord target, ConstructionData.Actual actual, Mode mode, boolean force);
}
