package club.heiqi.qz_architect.core.construction;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 单轮、常量空间的可选采集器，从轮次起点采集，关闭或版本变化即结束本轮采集。
 * nanoTime 记录包含等待的经过时间；后台交接延迟已包含排队、执行与宿主接收等待，后台耗时按独立口径报告。
 * 各阶段成功计数在动作受理后增加；动作区间涵盖预扣、预检、安装、更新与结算。
 * fullRound 表示采集覆盖至本轮终态，业务结果由终态给出；失败和取消按实际成功动作计数。
 * prepare 包含来源读取、校验和临时清单写出，read 包含批次读取与解码。
 * 停机排尾的 queue 包括等待原后台任务退出；world 统计 apply 占用，世界端口关闭计入 host。
 */
public final class ConstructionMeasurement {

    private final BooleanSupplier enabled;
    private final LongSupplier revision;
    private final Consumer<String> log;
    private final String context;
    private final long initialRevision, started;
    private final long[] successful = new long[7], phaseNanos = new long[7];
    private boolean active, interrupted, finished;
    private long stoppedAt;
    private String diagnostics = "";
    private long hostNanos, maxHostNanos, worldNanos, maxOperationNanos, prepareNanos, readNanos, cleanupNanos;
    private long queueNanos, readyNanos, handoffNanos, firstBlockNanos;
    private String maxOperationIdentity = "";
    private long maxOperationX, maxOperationY, maxOperationZ;

    public ConstructionMeasurement(BooleanSupplier enabled, LongSupplier revision, Consumer<String> log,
        String context) {
        this.enabled = enabled;
        this.revision = revision;
        this.log = log;
        this.context = context;
        initialRevision = revision.getAsLong();
        active = enabled.getAsBoolean();
        started = System.nanoTime();
    }

    private boolean observe() {
        if (active && (!enabled.getAsBoolean() || revision.getAsLong() != initialRevision)) {
            active = false;
            interrupted = true;
            stoppedAt = System.nanoTime();
            // 中止采集时丢弃当前调用，按已闭合区间报告，全程吞吐保持 n/a。
            emit("SAMPLING_STOPPED", stoppedAt, false);
        }
        return active;
    }

    public synchronized long stamp() {
        return observe() ? System.nanoTime() : 0;
    }

    public synchronized void host(long start) {
        if (start == 0 || !observe()) return;
        long elapsed = System.nanoTime() - start;
        hostNanos += elapsed;
        maxHostNanos = Math.max(maxHostNanos, elapsed);
    }

    public void operation(long start, int phase, boolean success) {
        operation(start, phase, success, 1);
    }

    /** 整组安装共享一次计时，成功数量按实际放置成员计入，与逐格复原口径一致。 */
    public void operation(long start, int phase, boolean success, long count) {
        operation(start, phase, success, count, null);
    }

    /** 仅在最大值变化时保存常量大小上下文，不持有目标树或批次工作集。 */
    public synchronized void operation(long start, int phase, boolean success, long count, ConstructionData.Target target) {
        if (start == 0 || !observe()) return;
        long now = System.nanoTime(), elapsed = now - start;
        worldNanos += elapsed;
        if (elapsed > maxOperationNanos) {
            maxOperationNanos = elapsed;
            String identity = target == null ? "" : target.interpretation == null ? target.content.contract
                : target.interpretation.identity;
            maxOperationIdentity = identity.length() > 160 ? identity.substring(0, 160) : identity;
            maxOperationX = target == null ? 0 : target.x;
            maxOperationY = target == null ? 0 : target.y;
            maxOperationZ = target == null ? 0 : target.z;
        }
        if (phase == 0 && success && firstBlockNanos == 0) firstBlockNanos = now - started;
        if (phase >= 0 && phase < successful.length) {
            phaseNanos[phase] += elapsed;
            if (success) successful[phase] = Math.addExact(successful[phase], count);
        }
    }

    public synchronized void background(long queued, long start, long end, int kind) {
        if (queued == 0 || start == 0 || !observe()) return;
        queueNanos += start - queued;
        if (kind == 0) prepareNanos += end - start;
        else if (kind == 1) readNanos += end - start;
        else cleanupNanos += end - start;
    }

    public synchronized void accepted(long queued, long ready) {
        if (queued == 0 || ready == 0 || !observe()) return;
        long now = System.nanoTime();
        readyNanos += now - ready;
        handoffNanos += now - queued;
    }

    public synchronized void finish(String terminal, String diagnostics) {
        this.diagnostics = diagnostics;
        finish(terminal);
    }

    public synchronized void finish(String terminal) {
        if (finished) return;
        observe();
        finished = true;
        if (active) {
            active = false;
            emit(terminal, System.nanoTime(), true);
        } else if (interrupted) emit(terminal, System.nanoTime(), false);
    }

    private static String rate(long count, long nanos) {
        return nanos <= 0 ? "n/a" : Double.toString(count * 1.0e9 / nanos);
    }

    private void emit(String terminal, long now, boolean completeCoverage) {
        long elapsed = now - started, count = 0;
        for (long value : successful) count += value;
        StringBuilder phases = new StringBuilder();
        for (int i = 0; i < successful.length; i++) {
            if (i != 0) phases.append(',');
            phases.append(i)
                .append(':')
                .append(successful[i])
                .append('@')
                .append(phaseNanos[i]);
        }
        log.accept(
            context + " terminal="
                + terminal
                + " fullRound="
                + completeCoverage
                + " elapsedNs="
                + elapsed
                + " sampledElapsedNs="
                + (completeCoverage ? elapsed : stoppedAt - started)
                + " samplingStopped="
                + interrupted
                + " successfulActions="
                + count
                + " successfulBlocks="
                + successful[0]
                + " successfulTiles="
                + successful[1]
                + " successfulEntities="
                + successful[2]
                + " phases(count@ns)="
                + phases
                + " hostNs="
                + hostNanos
                + " maxHostStepNs="
                + maxHostNanos
                + " worldNs="
                + worldNanos
                + " maxOperationNs="
                + maxOperationNanos
                + (maxOperationIdentity.isEmpty() ? "" : " maxOperationIdentity=" + maxOperationIdentity
                    + " maxOperationLocal=" + maxOperationX + "," + maxOperationY + "," + maxOperationZ)
                + " prepareNs="
                + prepareNanos
                + " firstBlockNs="
                + firstBlockNanos
                + " readNs="
                + readNanos
                + " cleanupNs="
                + cleanupNanos
                + " queueNs="
                + queueNanos
                + " readyWaitNs="
                + readyNanos
                + " handoffNs="
                + handoffNanos
                + " actionsPerSecond="
                + (completeCoverage ? rate(count, elapsed) : "n/a")
                + " blocksPerSecond="
                + (completeCoverage ? rate(successful[0], elapsed) : "n/a")
                + (diagnostics.isEmpty() ? "" : " " + diagnostics));
    }
}
