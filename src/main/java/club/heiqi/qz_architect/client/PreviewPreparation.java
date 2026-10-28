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

/** 局部读取与外观生成的有界流水。票据从提交到消费占用同一槽位，后台不接触客户端状态。 */
final class PreviewPreparation {
    private static final int CAPACITY = 4;
    private final Executor worker;
    private final Consumer<Runnable> post;
    private final PreviewPlanner planner;
    private final PreviewBackend backend;
    private final BiConsumer<PreviewSession, String> failed;
    private final Set<Ticket> tickets = new LinkedHashSet<>();
    private final List<Ticket> batch = new ArrayList<>();
    private final ArrayDeque<Ticket> ready = new ArrayDeque<>();
    private long completed, discarded, decodeNanos, buildNanos, maxBuildStepNanos;

    PreviewPreparation(Executor worker, Consumer<Runnable> post, PreviewPlanner planner,
        PreviewBackend backend, BiConsumer<PreviewSession, String> failed) {
        this.worker = worker; this.post = post; this.planner = planner; this.backend = backend; this.failed = failed;
    }

    boolean hasRoom() { return tickets.size() < CAPACITY; }

    boolean request(PreviewSession session, PreviewPart.Key key) {
        if (!hasRoom()) return false;
        for (Ticket ticket : tickets)
            if (!ticket.cancelled && ticket.session == session && ticket.key.equals(key)) return false;
        Ticket ticket = new Ticket(session, key);
        tickets.add(ticket); batch.add(ticket);
        return true;
    }

    /** 取消只置标记；尚在后台的槽位直到回执才归还，不因取消绕过在途上限。 */
    void discardObsolete() {
        for (Ticket ticket : tickets) if (!ticket.current()) ticket.cancelled = true;
        ready.removeIf(ticket -> { if (!ticket.cancelled) return false; retire(ticket); return true; });
    }

    void dispatch() {
        if (batch.isEmpty()) return;
        List<Ticket> submitted = new ArrayList<>(batch); batch.clear();
        try { worker.execute(() -> {
            int cursor = 0;
            try { for (; cursor < submitted.size(); cursor++) decode(submitted.get(cursor)); }
            finally {
                // 非预期异常仍要终结本批剩余槽位；异常继续交给执行器暴露。
                for (; cursor < submitted.size(); cursor++) { Ticket abandoned = submitted.get(cursor); post.accept(() -> retire(abandoned)); }
            }
        }); }
        catch (RejectedExecutionException busy) {
            // 有界队列饱和只表示背压，保留原票据占位，下次激活再提交。
            batch.addAll(submitted);
        }
    }

    private void decode(Ticket ticket) {
        if (ticket.cancelled || !ticket.lease.valid()) { post.accept(() -> retire(ticket)); return; }
        long start = System.nanoTime();
        try {
            PreviewOrientation part = new PreviewOrientation(planner.prepare(ticket.lease, ticket.key), ticket.transform);
            long elapsed = System.nanoTime() - start;
            post.accept(() -> {
                decodeNanos += elapsed;
                if (!ticket.current()) { retire(ticket); return; }
                ticket.builder = backend.begin(part, ticket.session); ready.addLast(ticket);
            });
        } catch (Exception error) {
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error(
                "预览局部读取失败 session=" + ticket.session.id + " part=" + ticket.key, error);
            post.accept(() -> {
                boolean current = ticket.current(); retire(ticket);
                if (current) failed.accept(ticket.session, "局部读取失败：" + error.getMessage());
            });
        }
    }

    /** 在同一客户端预算内连续消费已就绪局部，不为每个局部额外等待一个 tick。 */
    void advance(long deadline, Runnable refill) {
        discardObsolete();
        while (System.nanoTime() < deadline) {
            // 空队列也先接收已经完成的后台回执；没有就绪资料才让出，绝不忙等。
            refill.run();
            if (System.nanoTime() >= deadline || ready.isEmpty()) return;
            Ticket ticket = ready.peekFirst();
            if (!ticket.current()) { ready.removeFirst(); retire(ticket); continue; }
            long start = System.nanoTime();
            try {
                if (!ticket.builder.advance(deadline)) return;
                PreviewBackend.Mesh mesh = ticket.builder.finish();
                PreviewSession session = ticket.session; session.meshes.put(ticket.key, mesh);
                session.status = "已准备 " + session.meshes.size() + " 个局部"; completed++;
                if (!mesh.reasons.isEmpty() && !session.reportedReasons.containsAll(mesh.reasons.keySet())) {
                    session.reportedReasons.addAll(mesh.reasons.keySet());
                    ClientRuntime.tell("预览 " + session.id + " 占位：" + mesh.reasons);
                }
            } catch (RuntimeException error) {
                org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error(
                    "预览外观准备失败 session=" + ticket.session.id + " part=" + ticket.key, error);
                failed.accept(ticket.session, "外观准备失败：" + error.getMessage());
            } finally {
                long elapsed = System.nanoTime() - start; buildNanos += elapsed;
                maxBuildStepNanos = Math.max(maxBuildStepNanos, elapsed);
            }
            ready.removeFirst(); tickets.remove(ticket);
        }
    }

    private void retire(Ticket ticket) {
        if (tickets.remove(ticket)) discarded++;
    }

    String inspect() {
        return "流水槽=" + tickets.size() + "/" + CAPACITY + "，已完成局部=" + completed + "，丢弃=" + discarded
            + "，解码累计ns=" + decodeNanos + "，外观累计ns=" + buildNanos + "，最长外观推进ns=" + maxBuildStepNanos;
    }

    private static final class Ticket {
        final PreviewSession session;
        final PreviewPart.Key key;
        final long generation;
        final club.heiqi.qz_architect.core.space.SpatialTransform transform;
        final SharedContentAccess.Lease lease;
        volatile boolean cancelled;
        PreviewBackend.Builder builder;
        Ticket(PreviewSession session, PreviewPart.Key key) {
            session.syncOrientation();
            this.session = session; this.key = key; this.generation = session.generation; this.lease = session.lease; this.transform = session.transform;
        }
        boolean current() {
            session.syncOrientation();
            return !cancelled && !session.closed && session.active && !session.failed
                && generation == session.generation && lease == session.lease && lease.valid();
        }
    }
}
