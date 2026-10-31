package club.heiqi.qz_architect.client;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;

/** 一客户端一工作对象；页面只订阅，关闭页面保留选择，宿主身份变化统一收尾。 */
public final class ClientInstanceWorkspace {

    private final Signal<UUID> selected;
    private final Signal<InstanceFacts> facts;
    private final Signal<Boolean> assisting;
    private final Signal<String> feedback;
    private final Signal<Long> viewRevision;
    private final Map<UUID, InstanceView> views = new HashMap<>();
    private final Runnable changed;
    private SingleplayerSession session;
    private Object world, player;
    private int dimension;
    private InstanceSnapshot snapshot;
    private long generation;

    public ClientInstanceWorkspace(ReactiveDomain domain, Runnable changed) {
        this.changed = changed;
        selected = domain.signal(null);
        facts = domain.signal(null);
        assisting = domain.signal(false);
        feedback = domain.signal("");
        viewRevision = domain.signal(0L);
    }

    public ReadableSignal<UUID> selected() { return selected; }
    public ReadableSignal<InstanceFacts> facts() { return facts; }
    public ReadableSignal<Boolean> assisting() { return assisting; }
    public ReadableSignal<String> feedback() { return feedback; }
    long generation() { return generation; }

    public void update(SingleplayerSession available, Object currentWorld, Object currentPlayer, int currentDimension) {
        if (available != null && !available.ready()) available = null;
        if (session != available || world != currentWorld || player != currentPlayer || dimension != currentDimension) {
            session = available;
            world = currentWorld;
            player = currentPlayer;
            dimension = currentDimension;
            snapshot = null;
            views.clear();
            select(null);
            viewRevision.set(viewRevision.get() + 1);
            changed.run();
        }
        if (session == null) return;
        InstanceSnapshot next = session.instances();
        if (snapshot == next) return;
        snapshot = next;
        views.keySet().removeIf(id -> next.find(id) == null);
        UUID id = selected.get();
        InstanceFacts current = id == null ? null : next.find(id);
        if (current == null || current.dimension != dimension) select(null);
        else if (facts.get() != current) {
            facts.set(current);
            generation++;
        }
    }

    public void select(UUID id) {
        InstanceFacts next = id == null || session == null ? null : session.instances().find(id);
        if (next != null && next.dimension != dimension) next = null;
        UUID value = next == null ? null : next.id;
        if (!java.util.Objects.equals(selected.get(), value)) {
            selected.set(value);
            assisting.set(false);
            feedback.set("");
            generation++;
        }
        facts.set(next);
    }

    public InstanceView view(UUID id) {
        viewRevision.get();
        InstanceView view = views.get(id);
        if (view != null) return view;
        InstanceFacts current = session == null ? null : session.instances().find(id);
        if (current == null) return null;
        view = InstanceView.defaults(current);
        views.put(id, view);
        return view;
    }

    public void configure(UUID id, InstanceView view) {
        if (session == null || session.instances().find(id) == null) return;
        views.put(id, java.util.Objects.requireNonNull(view));
        generation++;
        viewRevision.set(viewRevision.get() + 1);
        feedback.set("");
        changed.run();
    }

    public void assist(boolean enabled) {
        assisting.set(enabled && facts.get() != null && facts.get().contentAvailable());
        generation++;
        feedback.set("");
    }

    public void feedback(String value) {
        feedback.set(value);
    }
}
