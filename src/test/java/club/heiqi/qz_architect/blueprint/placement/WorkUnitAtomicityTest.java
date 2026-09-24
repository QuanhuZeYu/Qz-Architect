package club.heiqi.qz_architect.blueprint.placement;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;

import org.junit.Test;

/**
 * WorkUnit 原子边界的红灯基线。
 *
 * <p>这些断言故意先锁定调度器需要消费的生产契约：下一个单元必须可窥视，
 * 单元必须能表达“当前预算不足时不启动”。任务 1 不添加生产接缝；任务 2/3
 * 将以真实计划和 BuildJob 执行路径满足这些契约。</p>
 */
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
}
