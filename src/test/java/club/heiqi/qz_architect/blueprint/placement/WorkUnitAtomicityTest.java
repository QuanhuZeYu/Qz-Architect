package club.heiqi.qz_architect.blueprint.placement;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;

import org.junit.Test;

/** WorkUnit 原子边界与 owner 连续执行入口的行为基线。 */
public class WorkUnitAtomicityTest {
    @Test
    public void buildJobExposesNextWorkUnitForAtomicScheduling() throws Exception {
        Class<?> buildJob = Class.forName(
            "club.heiqi.qz_architect.server.ServerProjectionRegistry$BuildJob");
        Method method = buildJob.getDeclaredMethod("peekNextWorkUnit");
        assertNotNull("调度器必须在启动前窥视下一个 WorkUnit", method);
    }

    @Test
    public void workUnitContractContainsBudgetAdmissionGuard() throws Exception {
        Class<?> workUnit = Class.forName(
            "club.heiqi.qz_architect.blueprint.placement.WorkUnit");
        Method method = workUnit.getDeclaredMethod("canStart", long.class);
        assertTrue("WorkUnit 必须先判断预算再产生世界副作用", method.getReturnType() == Boolean.TYPE);
    }

    @Test
    public void buildJobStepHasSingleOwnerWorkUnitEntryPoint() throws Exception {
        Class<?> buildJob = Class.forName(
            "club.heiqi.qz_architect.server.ServerProjectionRegistry$BuildJob");
        Method method = buildJob.getDeclaredMethod("step",
            Class.forName("club.heiqi.qz_architect.server.CellWorkBudget"));
        assertTrue("BuildJob 必须由单一 owner step 连续收口 WorkUnit",
            method.getReturnType() == Class.forName("club.heiqi.qz_architect.blueprint.execution.WorkAdvance"));
    }
}
