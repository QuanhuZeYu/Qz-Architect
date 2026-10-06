package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 内容适配解释恢复意图；平台在宿主线程提供已加载现场及真实结果，不裁决材料退款。 */
public interface ConstructionCapability extends ScanJob.Capability {
    enum Disposition { APPLIED, UNCHANGED, UNKNOWN }
    final class Action {
        public final ScanJob.Target target;
        public final String identity;
        public final int metadata;
        public final ScanJob.Actual expected;
        public final boolean force;
        public final List<ScanJob.Material> materials;
        public Action(ScanJob.Target target,String identity,int metadata,ScanJob.Actual expected,boolean force,List<ScanJob.Material> materials){
            this.target=Objects.requireNonNull(target);this.identity=Objects.requireNonNull(identity);this.metadata=metadata;this.expected=Objects.requireNonNull(expected);this.force=force;this.materials=Collections.unmodifiableList(new ArrayList<>(materials));
        }
    }
    final class Plan {
        public final ScanJob.Result result;public final Action action;
        public Plan(ScanJob.Result result,Action action){this.result=Objects.requireNonNull(result);this.action=action;if((action!=null)!=(result.status==ScanJob.Status.NEEDED))throw new IllegalArgumentException("可恢复结果必须带动作");}
    }
    final class Outcome {
        public final Disposition disposition;
        public final boolean completed;
        public final List<ScanJob.Material> used,returned;
        public final String reason;
        public Outcome(Disposition disposition,boolean completed,List<ScanJob.Material> used,List<ScanJob.Material> returned,String reason){
            this.disposition=Objects.requireNonNull(disposition);this.completed=completed;this.used=Collections.unmodifiableList(new ArrayList<>(used));this.returned=Collections.unmodifiableList(new ArrayList<>(returned));this.reason=Objects.requireNonNull(reason);
            if(disposition!=Disposition.APPLIED&&(completed||!used.isEmpty()||!returned.isEmpty()))throw new IllegalArgumentException("未执行或未知结果不能声明完成与材料结算");
        }
    }
    /** 所有方法仅宿主调用；prepare未就绪时保留推进位置，由平台回调唤醒，禁止忙轮询。 */
    interface Source extends ScanJob.Source {
        boolean prepare(ScanJob.Target target) throws IOException;
        Outcome execute(Action action) throws IOException;
        void release();
    }
    Plan plan(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type,boolean force);
}
