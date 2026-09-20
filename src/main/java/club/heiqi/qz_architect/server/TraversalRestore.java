package club.heiqi.qz_architect.server;

import java.io.IOException;

import club.heiqi.qz_architect.QzArchitect;
import net.minecraft.world.WorldServer;

/**
 * 匹配式遍历作业共用的"整份还原"：逆序把回滚账本里的记录还原回去，并补客户端通知。
 *
 * <p><b>为什么抽出来</b>：移除与移动两个执行体各自要在三处做同一件事——失败回滚、停机回滚、
 * 被接管时中止回滚——其中"停机回滚"与"接管中止"是<b>不分片的整份还原</b>，两份实现逐字同构
 *（重复约 80 行）。第二份拷贝已经同时带上了一处原版陷阱：<b>还原走的是 {@code flags=0}，不补
 * {@code markBlockForUpdate} 的话客户端会一直显示"被清掉 / 已搬走"的样子</b>。抽到一处之后，
 * 下一类遍历作业不会再漏掉它。</p>
 *
 * <p><b>为什么作业内的失败回滚不在这里</b>：那条路径是<b>分片</b>的（受时间预算约束，逐批推进），
 * 与"整份还原"不是同一件事——把两者塞进一个方法会让预算语义含糊。这里只服务"一次性做完"的两处。</p>
 */
final class TraversalRestore {

    private TraversalRestore() {}

    /**
     * 逆序整份还原，并逐格补客户端通知。
     *
     * <p><b>还原前必须先把列备到现在</b>（F1）：这条路径不跨 tick，不能"等下一 tick 再来"；列读不到时
     * 直接还原只会得到 {@code restoreBlock == false}（账本自己会因 {@code chunkExists} 为假而失败），
     * 世界就永久停在被改过的状态。{@code chunks.restoreReadyNow} 走平台端口把这一列同步读进来（复检
     * 已加载 → 加载 → 按 {@code chunkLoadRetries} 重试封顶）；备不出来则如实记不完整，绝不跳过。</p>
     *
     * @param world     目标世界
     * @param originals 回滚账本
     * @param chunks    本作业的区块闸门（内部走<b>恢复侧</b>需求，见 {@link PlacementChunkGate}）
     * @return 是否有还原失败（true ＝ 世界可能停在中间态）
     */
    static boolean restoreAll(WorldServer world, RollbackLedger originals, PlacementChunkGate chunks) {
        boolean failed = false;
        for (long index = originals.size() - 1L; index >= 0L; index--) {
            try {
                RollbackLedger.Record original = originals.get(index);
                if (!chunks.restoreReadyNow(original.getX(), original.getZ())
                    || !original.restoreBlock(world)) {
                    failed = true;
                }
                world.markBlockForUpdate(original.getX(), original.getY(), original.getZ());
            } catch (IOException | RuntimeException | LinkageError failure) {
                failed = true;
                QzArchitect.LOG.error("Traversal restore could not process ledger record " + index, failure);
            }
        }
        for (long index = originals.size() - 1L; index >= 0L; index--) {
            try {
                RollbackLedger.Record original = originals.get(index);
                if (!chunks.restoreReadyNow(original.getX(), original.getZ())
                    || !original.restoreData(world)) {
                    failed = true;
                }
            } catch (IOException | RuntimeException | LinkageError failure) {
                failed = true;
                QzArchitect.LOG.error("Traversal restore finalization failed at " + index, failure);
            }
        }
        return failed;
    }
}
