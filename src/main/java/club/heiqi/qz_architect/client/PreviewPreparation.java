package club.heiqi.qz_architect.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.library.SharedContentAccess;

/** 局部读取与外观生成的有界流水；票据从提交到消费占用同一槽位，状态通过回执交回客户端。 */
final class PreviewPreparation {

    private static final int CAPACITY = 4;
    private final Executor worker;
    private final Consumer<Runnable> post;
    private final PreviewPlanner planner;
    private final PreviewBackend backend;
    private final BiConsumer<PreviewSession, String> failed;
    private final Runnable changed;
    private final Set<Ticket> tickets = new LinkedHashSet<>();
    private final List<Ticket> batch = new ArrayList<>();
    private final ArrayDeque<Ticket> ready = new ArrayDeque<>();
    private long completed, discarded, decodeNanos, buildNanos, maxBuildStepNanos;

    PreviewPreparation(Executor worker, Consumer<Runnable> post, PreviewPlanner planner, PreviewBackend backend,
        BiConsumer<PreviewSession, String> failed, Runnable changed) {
        this.worker = worker;
        this.post = post;
        this.planner = planner;
        this.backend = backend;
        this.failed = failed;
        this.changed = changed;
    }

    boolean hasRoom() {
        return tickets.size() < CAPACITY;
    }

    boolean request(PreviewSession session, PreviewPart.Key key) {
        if (!hasRoom()) return false;
        for (Ticket ticket : tickets)
            if (!ticket.cancelled && ticket.session == session && ticket.key.equals(key)) return false;
        Ticket ticket = new Ticket(session, key);
        tickets.add(ticket);
        batch.add(ticket);
        return true;
    }

    /** 取消置位后，后台票据仍占槽位，收到回执再归还，保持在途上限。 */
    void discardObsolete() {
        for (Ticket ticket : tickets) if (!ticket.current()) ticket.cancelled = true;
        ready.removeIf(ticket -> {
            if (!ticket.cancelled) return false;
            retire(ticket);
            return true;
        });
    }

    void dispatch() {
        if (batch.isEmpty()) return;
        List<Ticket> submitted = new ArrayList<>(batch);
        batch.clear();
        try {
            worker.execute(() -> {
                int cursor = 0;
                try {
                    for (; cursor < submitted.size(); cursor++) decode(submitted.get(cursor));
                } finally {
                    // 非预期异常仍要终结本批剩余槽位；异常继续交给执行器暴露。
                    for (; cursor < submitted.size(); cursor++) {
                        Ticket abandoned = submitted.get(cursor);
                        post.accept(() -> retire(abandoned));
                    }
                }
            });
        } catch (RejectedExecutionException busy) {
            // 队列饱和时保留票据占位，下次激活重新提交。
            batch.addAll(submitted);
        }
    }

    private void decode(Ticket ticket) {
        if (ticket.cancelled || !ticket.lease.valid()) {
            post.accept(() -> retire(ticket));
            return;
        }
        long start = System.nanoTime();
        try {
            if (ticket.read == null) ticket.read = planner.begin(ticket.lease, ticket.key, ticket.edge, () -> !ticket.cancelled);
            if (!ticket.read.advance(System.nanoTime() + 5_000_000L)) {
                ticket.decodeNanos += System.nanoTime() - start;
                post.accept(() -> {
                    if (ticket.current()) batch.add(ticket);
                    else retire(ticket);
                });
                return;
            }
            PreviewOrientation part = new PreviewOrientation(ticket.read.result(), ticket.transform);
            long elapsed = ticket.decodeNanos + System.nanoTime() - start;
            post.accept(() -> {
                decodeNanos += elapsed;
                if (!ticket.current()) {
                    retire(ticket);
                    return;
                }
                ticket.builder = backend.begin(part, ticket.session);
                ready.addLast(ticket);
            });
        } catch (java.util.concurrent.CancellationException cancelled) {
            post.accept(() -> retire(ticket));
        } catch (Exception error) {
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                .error("预览局部读取失败 session=" + ticket.session.id + " part=" + ticket.key, error);
            post.accept(() -> {
                boolean current = ticket.current();
                retire(ticket);
                if (current) failed.accept(ticket.session, "局部读取失败：" + error.getMessage());
            });
        }
    }

    /** 在同一客户端预算内连续消费就绪局部。 */
    void advance(long deadline, Runnable refill) {
        discardObsolete();
        while (System.nanoTime() < deadline) {
            // 每轮先接收后台回执，预算耗尽或就绪队列为空时让出。
            refill.run();
            if (System.nanoTime() >= deadline || ready.isEmpty()) return;
            Ticket ticket = ready.peekFirst();
            if (!ticket.current()) {
                ready.removeFirst();
                retire(ticket);
                continue;
            }
            long start = System.nanoTime();
            try {
                if (!ticket.builder.advance(deadline)) return;
                PreviewBackend.Mesh mesh = ticket.builder.finish();
                changed.run();
                PreviewSession session = ticket.session;
                if (!session.workset.accept(session, ticket.key, mesh)) {
                    ready.removeFirst();
                    retire(ticket);
                    continue;
                }
                session.status = "已准备 " + session.meshes.size() + " 个可见局部";
                completed++;
                java.util.List<PreviewBackend.Problem> fresh = new java.util.ArrayList<>();
                for (java.util.Map.Entry<String, PreviewBackend.Problem> entry : mesh.reasons.entrySet()) {
                    if (!session.reportReason(entry.getKey())) continue;
                    PreviewBackend.Problem problem = entry.getValue();
                    fresh.add(problem);
                    org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                        .info(
                            "[preview-placeholder] session=" + session.id
                                + " instance="
                                + session.instance
                                + " basis="
                                + java.util.Arrays.toString(session.transform.basis())
                                + " stage="
                                + problem.stage
                                + " identity="
                                + problem.identity
                                + " "
                                + problem.details
                                + " reason="
                                + problem.reason);
                }
                if (!fresh.isEmpty()) ClientRuntime.tell("预览 " + session.id + " 占位：" + fresh);
            } catch (RuntimeException error) {
                org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                    .error("预览外观准备失败 session=" + ticket.session.id + " part=" + ticket.key, error);
                failed.accept(ticket.session, "外观准备失败：" + error.getMessage());
            } finally {
                long elapsed = System.nanoTime() - start;
                buildNanos += elapsed;
                maxBuildStepNanos = Math.max(maxBuildStepNanos, elapsed);
            }
            ready.removeFirst();
            tickets.remove(ticket);
        }
    }

    private void retire(Ticket ticket) {
        if (ticket.read != null) {
            ticket.read.close();
            ticket.read = null;
        }
        if (tickets.remove(ticket)) discarded++;
    }

    String inspect() {
        return "流水槽=" + tickets.size()
            + "/"
            + CAPACITY
            + "，已完成局部="
            + completed
            + "，丢弃="
            + discarded
            + "，解码累计ns="
            + decodeNanos
            + "，外观累计ns="
            + buildNanos
            + "，最长外观推进ns="
            + maxBuildStepNanos;
    }

    private static final class Ticket {

        final PreviewSession session;
        final PreviewPart.Key key;
        final int edge;
        final long generation;
        final club.heiqi.qz_architect.core.space.SpatialTransform transform;
        final SharedContentAccess.Lease lease;
        volatile boolean cancelled;
        PreviewBackend.Builder builder;
        PreviewPlanner.Read read;
        long decodeNanos;

        Ticket(PreviewSession session, PreviewPart.Key key) {
            session.syncOrientation();
            this.session = session;
            this.key = key;
            this.edge = session.workset.edge();
            this.generation = session.generation;
            this.lease = session.lease;
            this.transform = session.transform;
        }

        boolean current() {
            session.syncOrientation();
            return !cancelled && !session.closed
                && session.active
                && !session.failed
                && generation == session.generation
                && lease == session.lease
                && lease.valid()
                && session.workset.wants(key);
        }
    }
}
