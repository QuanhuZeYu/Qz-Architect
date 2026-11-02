package club.heiqi.qz_architect.platform.forge;

import java.util.concurrent.atomic.AtomicReference;

/** debugProbes开启后才创建；host和worker各记自身耗时，通过不可变片汇总交接，两侧重叠不能相加。 */
final class MaterialDemandProbe {
    private MaterialDemandProbe() {}

    static boolean enabled(long revision) {
        return ArchitectDiagnostics.debugEnabled() && ArchitectDiagnostics.revision() == revision;
    }

    static final class Worker {
        static final Worker EMPTY = new Worker(0, 0, 0, 0, 0, 0);
        final long calls, sumNs, maxNs, cells, extras, mergeRows;
        Worker(long calls, long sumNs, long maxNs, long cells, long extras, long mergeRows) {
            this.calls = calls; this.sumNs = sumNs; this.maxNs = maxNs;
            this.cells = cells; this.extras = extras; this.mergeRows = mergeRows;
        }
        Worker add(long elapsed, long cells, long extras, long mergeRows) {
            return new Worker(calls + 1, sumNs + elapsed, Math.max(maxNs, elapsed), this.cells + cells,
                this.extras + extras, this.mergeRows + mergeRows);
        }
        String fields() {
            return " workerAdvanceCalls=" + calls + " workerAdvanceSumNs=" + sumNs + " workerAdvanceMaxNs=" + maxNs
                + " processedUnitsDelta=" + (cells + extras) + " processedCellsDelta=" + cells + " processedExtrasDelta=" + extras
                + " processedMergeRowsDelta=" + mergeRows;
        }
    }

    static final class Scan {
        final long revision = ArchitectDiagnostics.revision(), started = System.nanoTime();
        final String instance, subscription;
        private volatile String kind = "initial";
        private volatile Worker worker = Worker.EMPTY;
        private volatile QueuePeak peak = new QueuePeak(0, 0, 0);
        private long hostCalls, hostSumNs, hostMaxNs, observed, singleMaxNs;
        private boolean logged;
        private volatile long workerCompletedNs;

        Scan(String instance, String subscription) { this.instance = instance; this.subscription = subscription; }
        void kind(String value) { kind = value; }
        void worker(long elapsed, long cells, long extras, long mergeRows, boolean complete, long completedNs) {
            worker = worker.add(elapsed, cells, extras, mergeRows);
            if (complete) workerCompletedNs = completedNs;
        }
        boolean complete() { return workerCompletedNs != 0; }
        // 只在既有pending同步区入队时更新，峰值与对应队列事实属于同一时刻。
        void queue(int outstanding, int pending, long bytes) {
            QueuePeak before = peak;
            peak = new QueuePeak(Math.max(before.outstanding, outstanding), Math.max(before.pending, pending), Math.max(before.bytes, bytes));
        }
        void observed() { observed++; }
        void host(long elapsed) {
            hostCalls++; hostSumNs += elapsed; hostMaxNs = Math.max(hostMaxNs, elapsed);
        }
        void single(long elapsed) { singleMaxNs = Math.max(singleMaxNs, elapsed); }
        void finish(String event) {
            if (logged || !enabled(revision)) return;
            logged = true;
            Worker w = worker;
            QueuePeak p = peak;
            long completed = complete() ? workerCompletedNs : System.nanoTime();
            ServerRuntime.LOG.info("[material-scan] instance=" + instance + " subscription=" + subscription + " kind=" + kind
                + " event=" + event + " debugRevision=" + revision + " startedNs=" + started + " completedNs=" + completed
                + " scanElapsedNs=" + (completed - started) + w.fields()
                + " hostPumpCalls=" + hostCalls + " hostPumpSumNs=" + hostSumNs + " hostPumpMaxNs=" + hostMaxNs
                + " observedCalls=" + observed + " observeInspectMaxNs=" + singleMaxNs
                + " outstandingPeak=" + p.outstanding + " pendingPeak=" + p.pending + " pendingBytesPeak=" + p.bytes);
        }
    }

    private static final class QueuePeak {
        final int outstanding, pending;
        final long bytes;
        QueuePeak(int outstanding, int pending, long bytes) { this.outstanding = outstanding; this.pending = pending; this.bytes = bytes; }
    }

    /** 窗口按host实际调用数划分；worker片计入完成时所在窗口，耗时含阻塞抢占而非CPU时间。 */
    static final class Window {
        final long revision = ArchitectDiagnostics.revision();
        private long started = System.nanoTime();
        private final AtomicReference<Worker> worker = new AtomicReference<>(Worker.EMPTY);
        private long calls, sumNs, maxNs;
        private int subscriptionsMin = Integer.MAX_VALUE, subscriptionsMax, tasksMin = Integer.MAX_VALUE, tasksMax;
        void worker(long elapsed, long cells, long extras, long mergeRows) {
            worker.updateAndGet(before -> before.add(elapsed, cells, extras, mergeRows));
        }
        void host(long elapsed, int subscriptions, int tasks) {
            calls++; sumNs += elapsed; maxNs = Math.max(maxNs, elapsed);
            presence(subscriptions, tasks);
        }
        void presence(int subscriptions, int tasks) {
            subscriptionsMin = Math.min(subscriptionsMin, subscriptions); subscriptionsMax = Math.max(subscriptionsMax, subscriptions);
            tasksMin = Math.min(tasksMin, tasks); tasksMax = Math.max(tasksMax, tasks);
        }
        boolean full() { return calls >= 400; }
        void finish(String event) {
            if (calls == 0 || !enabled(revision)) return;
            ServerRuntime.LOG.info("[material-host-window] event=" + event + " debugRevision=" + revision
                + " hostPumpCalls=" + calls + " elapsedNs=" + (System.nanoTime() - started)
                + " hostPumpSumNs=" + sumNs + " hostPumpMaxNs=" + maxNs
                + " activeSubscriptionsMin=" + subscriptionsMin + " activeSubscriptionsMax=" + subscriptionsMax
                + " activeTasksMin=" + tasksMin + " activeTasksMax=" + tasksMax + worker.getAndSet(Worker.EMPTY).fields());
            started = System.nanoTime();
            calls = sumNs = maxNs = 0;
            subscriptionsMin = tasksMin = Integer.MAX_VALUE;
            subscriptionsMax = tasksMax = 0;
        }
    }
}
