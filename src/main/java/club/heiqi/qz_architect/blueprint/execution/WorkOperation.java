package club.heiqi.qz_architect.blueprint.execution;

import java.io.IOException;

/** 作业保留片内游标、业务阶段及结算责任；每次推进只做一个可保留续跑位置的有限操作。 */
public interface WorkOperation {
    /** 进入片时登记需求并建立有界片内状态，不能在此写世界。 */
    void enter(WorkSlice slice) throws IOException;
    /** 每次动作前复检资源；ADVANCED 表示就绪，其余返回明确等待或失败。 */
    WorkAdvance prepare(WorkSlice slice) throws IOException;
    WorkAdvance advance(WorkSlice slice, ExecutionBudget budget) throws IOException;
    /** 仅在片业务完成后释放；异常时执行器保留该片，绝不重新执行已完成动作。 */
    void release(WorkSlice slice) throws IOException;
}
