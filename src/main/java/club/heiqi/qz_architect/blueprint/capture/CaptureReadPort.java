package club.heiqi.qz_architect.blueprint.capture;

import club.heiqi.qz_architect.blueprint.execution.PendingRead;
import club.heiqi.qz_architect.blueprint.execution.ReadCompletion;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;

/**
 * 活世界观察的异步读取边界（§6.5 观察阶段）：位置及只读作用域 → 有限不可变观察数据。
 * 宿主所属线程实现并推进观察；callback 只投递 owner 邮箱，绝不在观察／IO 线程执行。
 * 不向 worker 传活对象；成功、失败和取消有唯一完成责任（见 {@code ReadTicket}）。
 */
public interface CaptureReadPort {
    /**
     * 请求观察一个位置（作用域只读）。
     *
     * @param scope 只读授权作用域；位置越界按失败完成，不静默截断
     */
    PendingRead request(long x, long y, long z, RegionBounds scope, ReadCompletion<ObservationResult> completion);
}
