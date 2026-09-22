package club.heiqi.qz_architect.blueprint.execution;

import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * cell 的异步读取边界（§6.7）：组合既有 {@code CellSource}／索引读取能力，不新造蓝图格式与 cell 模型。
 * 成功、失败和取消有唯一完成责任；callback 只投递 owner 邮箱。禁止在 getCell 或 codec 内
 * 偷偷提交任务并 join——读取边界显式化，数据完整性验证与 cell 读取各有任务预算和失败边界。
 * 面向消费方的有界预取与按序提交见 {@link CellReadSequence}（§6.6 重排窗口）。
 */
public interface CellReadPort {
    PendingRead request(long cellIndex, ReadCompletion<CubicCell> completion);
}
