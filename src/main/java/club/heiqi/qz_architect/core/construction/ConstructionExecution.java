package club.heiqi.qz_architect.core.construction;

/** 静态只认自身记录，动态只认动作前现场；共用执行流水不共享判断依据。 */
public interface ConstructionExecution {

    boolean done(BuildJob.Work item);
    ConstructionCapability.Plan plan(BuildJob.Work item, ConstructionData.Actual current);
    void executed(BuildJob.Work item);

    static ConstructionExecution staticOnce() { return Static.INSTANCE; }
    static ConstructionExecution dynamic() { return Dynamic.INSTANCE; }

    enum Static implements ConstructionExecution {
        INSTANCE;
        @Override
        public boolean done(BuildJob.Work item) { return item.completion != null && item.completion.done(); }
        @Override
        public ConstructionCapability.Plan plan(BuildJob.Work item, ConstructionData.Actual current) {
            return item.capability.planStatic(item.content, current, ConstructionStatus.Mode.SURVIVAL, false);
        }
        @Override
        public void executed(BuildJob.Work item) { if (item.completion != null) item.completion.complete(); }
    }

    enum Dynamic implements ConstructionExecution {
        INSTANCE;
        @Override
        public boolean done(BuildJob.Work item) { return false; }
        @Override
        public ConstructionCapability.Plan plan(BuildJob.Work item, ConstructionData.Actual current) {
            return item.capability.plan(item.content, current, ConstructionStatus.Mode.SURVIVAL, false);
        }
        @Override
        public void executed(BuildJob.Work item) {}
    }
}
