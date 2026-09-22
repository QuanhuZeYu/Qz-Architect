package club.heiqi.qz_architect.blueprint.execution;

/**
 * 受限的索引读取推进端口：`blueprint/execution` 与「文件读写／索引」执行域（设计 §6.5 SERIAL_IO）之间
 * 的唯一边界。
 *
 * <p><b>为什么是专用接口而不是 `Executor`</b>：执行域只跑内置阶段动作，不接受任意 `Runnable`
 * （见 {@link StageExecutor} 类注释）。本接口把动作类型限死为「按次数上界推进一个读取端口」，
 * 因此调用方无法借它把世界闭包或任意代码送进工作线程。</p>
 *
 * <p><b>线程域</b>：实现方<b>不得</b>在 owner 线程内联执行该动作——那正是本端口存在的理由
 * （§6.7「主线程只消费就绪结果」）。owner 只登记请求，读取在 IO 域完成后把回执投递 owner 邮箱。</p>
 *
 * <p><b>受理与归还</b>：调用方先经 {@link SerialCellReadPort#beginAdvance()} 取得推进权再提交；
 * 提交被拒（执行域已收敛或队列已满）时由调用方 {@link SerialCellReadPort#endAdvance()} 归还，
 * 动作完成时由执行域归还。同一端口同一时刻至多一个在途推进，owner 每 tick 重复请求因此是幂等的。</p>
 */
public interface ReadPump {

    /**
     * 把一次受限读取推进挂到串行 IO 域。
     *
     * @param port     待推进的串行读取端口（调用方已持有推进权）
     * @param maxReads 本次推进的读取次数上界（至少 1）
     * @throws RuntimeException 执行域已收敛或无法受理；调用方负责归还推进权并下一 tick 重试
     */
    void submit(SerialCellReadPort port, int maxReads);
}
