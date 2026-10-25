package club.heiqi.qz_architect.client.screen;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.capture.AtomicBlueprintStore;
import club.heiqi.qz_architect.client.placement.BlueprintEntryFilter;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.qz_architect.client.ui.ClientState;

/** 档案唯一事实源。文件与排序工作有界串行，只有客户端域可发布快照和选择。 */
final class LibraryState {
    enum Phase { IDLE, REFRESHING, READY, WRITING }
    enum Operation { RENAME, DUPLICATE, MOVE, DELETE }

    static final class Snapshot {
        static final Snapshot EMPTY = new Snapshot(0, null, Collections.emptyList(), false);
        final long revision;
        final List<BlueprintFileLoader.Entry> entries;
        final Map<Path, BlueprintFileLoader.Entry> byPath;
        final List<String> groups, unreadable, skipped;
        final boolean groupsFailed;

        Snapshot(long revision, BlueprintFileLoader.Listing listing, List<String> groups, boolean groupsFailed) {
            this.revision = revision;
            entries = listing == null ? Collections.emptyList() : listing.getEntries();
            Map<Path, BlueprintFileLoader.Entry> index = new LinkedHashMap<>();
            for (BlueprintFileLoader.Entry entry : entries) index.put(identity(entry.getPath()), entry);
            byPath = Collections.unmodifiableMap(index);
            this.groups = Collections.unmodifiableList(new ArrayList<>(groups));
            unreadable = listing == null ? Collections.emptyList() : listing.getUnreadableGroups();
            skipped = listing == null ? Collections.emptyList() : listing.getSkippedGroups();
            this.groupsFailed = groupsFailed;
        }
    }

    static final class Request {
        final long revision;
        final List<Path> paths;
        Request(long revision, List<Path> paths) {
            this.revision = revision;
            this.paths = Collections.unmodifiableList(new ArrayList<>(paths));
        }
    }

    static final class Failure {
        final Path path;
        final String location, reason;
        Failure(Path path, String location, Throwable reason) {
            this.path = path;
            this.location = location;
            this.reason = reason.getMessage() == null ? reason.getClass().getSimpleName() : reason.getMessage();
        }
    }

    static final class Outcome {
        final Operation operation;
        final int succeeded;
        final List<Failure> failures;
        final String messageKey;
        final Object[] arguments;
        final boolean error;
        Outcome(Operation operation, int succeeded, List<Failure> failures, String key, Object... arguments) {
            this.operation = operation;
            this.succeeded = succeeded;
            this.failures = Collections.unmodifiableList(new ArrayList<>(failures));
            messageKey = key;
            this.arguments = arguments.clone();
            error = !failures.isEmpty();
        }
        Outcome(boolean error, String key, Object... arguments) {
            operation = null;
            succeeded = 0;
            failures = Collections.emptyList();
            messageKey = key;
            this.arguments = arguments.clone();
            this.error = error;
        }
        boolean complete() { return failures.isEmpty(); }
        String message() { return BlueprintUi.tr(messageKey, arguments); }
    }

    static final class Query {
        final String search, group;
        final int sort, page, pageSize;
        Query(String search, String group, int sort, int page, int pageSize) {
            this.search = search;
            this.group = group;
            this.sort = sort;
            this.page = page;
            this.pageSize = Math.max(1, pageSize);
        }
        boolean same(Query other) {
            return other != null && search.equals(other.search) && group.equals(other.group)
                && sort == other.sort && page == other.page && pageSize == other.pageSize;
        }
    }

    static final class View {
        static final View EMPTY = new View(0, Collections.emptyList(), 0, 0, 1);
        final long revision;
        final List<BlueprintFileLoader.Entry> rows;
        final Set<Path> paths;
        final int matches, page, pages;
        View(long revision, List<BlueprintFileLoader.Entry> rows, int matches, int page, int pages) {
            this.revision = revision;
            this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
            Set<Path> keys = new LinkedHashSet<>();
            for (BlueprintFileLoader.Entry entry : rows) keys.add(identity(entry.getPath()));
            paths = Collections.unmodifiableSet(keys);
            this.matches = matches;
            this.page = page;
            this.pages = pages;
        }
    }

    // 进程级单工作者保证关闭后尚未完成的原子写与下次刷新顺序一致；队列满立即反馈，绝不回落客户端执行。
    private static final ThreadPoolExecutor FILES = worker("Qz-Architect-Library-IO", 16);
    private static final ThreadPoolExecutor FILTER = worker("Qz-Architect-Library-Filter", 4);
    final ClientState<Snapshot> snapshot = ClientState.create(Snapshot.EMPTY);
    final ClientState<View> view = ClientState.create(View.EMPTY);
    final ClientState<Path> focused = ClientState.create(null);
    final ClientState<Set<Path>> checked = ClientState.create(Collections.emptySet());
    final ClientState<Phase> phase = ClientState.create(Phase.IDLE);
    final ClientState<Boolean> stale = ClientState.create(false);
    final ClientState<Boolean> filtering = ClientState.create(false);
    final ClientState<Outcome> outcome = ClientState.create(null);
    private final BlueprintFileLoader loader;
    private final AtomicBlueprintStore store;
    private volatile long lifetime, listingGeneration, filterGeneration;
    private volatile boolean attached;
    private Future<?> listingWork, filterWork, operationWork;
    private Query lastQuery;
    private long projectedRevision = -1;

    LibraryState(File gameDirectory, boolean singleplayer) {
        loader = new BlueprintFileLoader(gameDirectory.toPath(), singleplayer);
        store = new AtomicBlueprintStore(gameDirectory);
    }

    static Path identity(Path path) { return path.toAbsolutePath().normalize(); }

    private static ThreadPoolExecutor worker(String name, int capacity) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity), action -> {
            Thread thread = new Thread(action, name);
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    long attach() {
        attached = true;
        long token = ++lifetime;
        load();
        return token;
    }

    void detach(long token) { if (lifetime == token) detach(); }

    void detach() {
        if (!attached) return;
        attached = false;
        lifetime++;
        listingGeneration++;
        filterGeneration++;
        cancel(FILES, listingWork);
        cancel(FILTER, filterWork);
        // 不中断正在原子落盘的文件；逐项事务在下一项前检查 lifetime，回屏后重新列举。
        cancel(FILES, operationWork);
        lastQuery = null;
        projectedRevision = -1;
        phase.set(Phase.IDLE);
        stale.set(true);
        filtering.set(false);
    }

    void refresh() { if (phase.get() != Phase.WRITING) load(); }

    void acceptListing(BlueprintFileLoader.Listing listing) {
        Objects.requireNonNull(listing, "listing");
        // 外部列举不携带本页代际，只接受刷新意图；旧 Entry 不得重新成为当前快照。
        if (attached && phase.get() != Phase.WRITING) load();
    }

    void markListingFailed() {
        stale.set(true);
        if (phase.get() == Phase.WRITING) return;
        listingGeneration++;
        cancel(FILES, listingWork);
        phase.set(Phase.READY);
    }

    private void load() {
        if (!attached) return;
        long life = lifetime, generation = ++listingGeneration;
        cancel(FILES, listingWork);
        phase.set(Phase.REFRESHING);
        try {
            listingWork = FILES.submit(() -> {
                if (!valid(life, generation)) return;
                try {
                    Snapshot next = readSnapshot(generation);
                    ArchitectClientRuntime.postCompletion(() -> {
                        if (!valid(life, generation)) return;
                        publish(next);
                        phase.set(Phase.READY);
                    });
                } catch (IOException | RuntimeException failure) {
                    QzArchitect.LOG.error("Could not refresh the blueprint library", failure);
                    ArchitectClientRuntime.postCompletion(() -> {
                        if (!valid(life, generation)) return;
                        stale.set(true);
                        phase.set(Phase.READY);
                        feedback(true, "qz_architect.placement.files_failed");
                    });
                }
            });
        } catch (RejectedExecutionException full) {
            stale.set(true);
            phase.set(Phase.READY);
            feedback(true, "qz_architect.placement.files_failed");
        }
    }

    private Snapshot readSnapshot(long revision) throws IOException {
        BlueprintFileLoader.Listing listing = loader.list();
        List<String> groups;
        boolean groupsFailed = false;
        try { groups = loader.listGroupNames(); }
        catch (IOException | RuntimeException failure) {
            groups = Collections.emptyList();
            groupsFailed = true;
            QzArchitect.LOG.warn("Could not list blueprint groups", failure);
        }
        return new Snapshot(revision, listing, groups, groupsFailed);
    }

    private void publish(Snapshot next) {
        snapshot.set(next);
        stale.set(false);
        Path current = focused.get();
        if (current != null && !next.byPath.containsKey(current)) focused.set(null);
        Set<Path> retained = new LinkedHashSet<>(checked.get());
        retained.retainAll(next.byPath.keySet());
        checked.set(Collections.unmodifiableSet(retained));
    }

    void project(Snapshot source, Query query) {
        if (!attached || source.revision == 0) return;
        if (source.revision == projectedRevision && query.same(lastQuery)) return;
        lastQuery = query;
        projectedRevision = source.revision;
        long life = lifetime, generation = ++filterGeneration;
        cancel(FILTER, filterWork);
        filtering.set(true);
        try {
            filterWork = FILTER.submit(() -> {
                if (!attached || lifetime != life || filterGeneration != generation) return;
                List<BlueprintFileLoader.Entry> candidates = new ArrayList<>();
                for (BlueprintFileLoader.Entry entry : source.entries) {
                    if (query.group.equals("*") || query.group.equals(entry.getGroup() == null ? "" : entry.getGroup()))
                        candidates.add(entry);
                }
                List<BlueprintFileLoader.Entry> all = BlueprintEntryFilter.apply(candidates, query.search, query.sort);
                int pages = Math.max(1, (int) (((long) all.size() + query.pageSize - 1) / query.pageSize));
                int page = Math.max(0, Math.min(pages - 1, query.page));
                int begin = (int) Math.min(all.size(), (long) page * query.pageSize);
                int end = (int) Math.min(all.size(), (long) begin + query.pageSize);
                View next = new View(source.revision, all.subList(begin, end), all.size(), page, pages);
                ArchitectClientRuntime.postCompletion(() -> {
                    if (!attached || lifetime != life || filterGeneration != generation || snapshot.get() != source) return;
                    view.set(next);
                    filtering.set(false);
                });
            });
        } catch (RejectedExecutionException full) {
            filtering.set(false);
            projectedRevision = -1;
            feedback(true, "qz_architect.placement.files_failed");
        }
    }

    BlueprintFileLoader.Entry selected() { return snapshot.get().byPath.get(focused.get()); }
    boolean ready() { return attached && phase.get() == Phase.READY && !stale.get(); }
    boolean busy() { return phase.get() == Phase.WRITING; }
    void select(Path path) { focused.set(snapshot.get().byPath.containsKey(identity(path)) ? identity(path) : null); }
    void clearSelection() { checked.set(Collections.emptySet()); }

    void check(Path path, boolean value) {
        Path key = identity(path);
        if (!snapshot.get().byPath.containsKey(key)) return;
        Set<Path> next = new LinkedHashSet<>(checked.get());
        if (value) next.add(key); else next.remove(key);
        checked.set(Collections.unmodifiableSet(next));
    }

    void checkPage(boolean value) {
        if (filtering.get() || view.get().revision != snapshot.get().revision) return;
        Set<Path> next = new LinkedHashSet<>(checked.get());
        if (value) next.addAll(view.get().paths); else next.removeAll(view.get().paths);
        checked.set(Collections.unmodifiableSet(next));
    }

    Request capture(boolean batch) {
        List<Path> paths = new ArrayList<>();
        if (batch) {
            for (Path path : checked.get()) if (snapshot.get().byPath.containsKey(path)) paths.add(path);
        } else if (selected() != null) paths.add(identity(selected().getPath()));
        return new Request(snapshot.get().revision, paths);
    }

    Request failedRequest(Outcome result) {
        List<Path> paths = new ArrayList<>();
        for (Failure failure : result.failures) if (snapshot.get().byPath.containsKey(failure.path)) paths.add(failure.path);
        return new Request(snapshot.get().revision, paths);
    }

    boolean current(Request request) {
        return request != null && ready() && request.revision == snapshot.get().revision && !request.paths.isEmpty()
            && snapshot.get().byPath.keySet().containsAll(request.paths);
    }

    void mutate(Operation operation, Request request, String value, Consumer<Outcome> completed) {
        if (!current(request) || operation != Operation.MOVE && operation != Operation.DELETE && request.paths.size() != 1) {
            feedback(true, "qz_architect.placement.browser.snapshot_changed");
            return;
        }
        long life = lifetime, generation = ++listingGeneration;
        Snapshot source = snapshot.get();
        cancel(FILES, listingWork);
        phase.set(Phase.WRITING);
        stale.set(true);
        try {
            operationWork = FILES.submit(() -> perform(operation, request, value, completed, life, generation, source));
        } catch (RejectedExecutionException full) {
            stale.set(false);
            phase.set(Phase.READY);
            feedback(true, "qz_architect.placement.files_failed");
        }
    }

    private void perform(Operation operation, Request request, String value, Consumer<Outcome> completed,
        long life, long generation, Snapshot source) {
        List<Path> succeeded = new ArrayList<>();
        List<Failure> failures = new ArrayList<>();
        String duplicateLocation = null;
        for (Path path : request.paths) {
            if (!valid(life, generation)) return;
            BlueprintFileLoader.Entry entry = source.byPath.get(path);
            try {
                switch (operation) {
                    case RENAME: store.rename(path, value); break;
                    case DUPLICATE:
                        Path copy = store.duplicate(path);
                        duplicateLocation = BlueprintFileLoader.Entry.locationLabel(entry.getGroup(), copy.getFileName().toString());
                        break;
                    case MOVE: store.move(path, value); break;
                    case DELETE: store.delete(path); break;
                    default: throw new IllegalStateException("未知档案操作");
                }
                succeeded.add(path);
            } catch (IOException | RuntimeException failure) {
                failures.add(new Failure(path, entry.getLocationLabel(), failure));
                QzArchitect.LOG.error("Blueprint library " + operation + " failed: " + path, failure);
            }
        }
        Outcome result = operation == Operation.DUPLICATE && failures.isEmpty()
            ? new Outcome(operation, succeeded.size(), failures, "qz_architect.placement.duplicate.done", duplicateLocation)
            : new Outcome(operation, succeeded.size(), failures, "qz_architect.placement.browser.result_summary", succeeded.size(), failures.size());
        Snapshot refreshed = null;
        try { refreshed = readSnapshot(generation); }
        catch (IOException | RuntimeException failure) { QzArchitect.LOG.error("Could not refresh after a blueprint file operation", failure); }
        Snapshot next = refreshed;
        ArchitectClientRuntime.postCompletion(() -> {
            if (!valid(life, generation)) return;
            Set<Path> retained = new LinkedHashSet<>(checked.get());
            if (operation == Operation.DELETE || operation == Operation.MOVE) retained.removeAll(succeeded);
            checked.set(Collections.unmodifiableSet(retained));
            if ((operation == Operation.DELETE || operation == Operation.MOVE) && succeeded.contains(focused.get())) focused.set(null);
            if (next != null) publish(next); else stale.set(true);
            phase.set(Phase.READY);
            outcome.set(result);
            completed.accept(result);
        });
    }

    void openDirectory() {
        if (!attached) return;
        long life = lifetime;
        try {
            FILES.execute(() -> {
                if (!attached || lifetime != life) return;
                try {
                    Files.createDirectories(loader.getDirectory());
                    if (!Desktop.isDesktopSupported()) throw new IOException("Desktop integration is unavailable");
                    Desktop.getDesktop().open(loader.getDirectory().toFile());
                } catch (IOException | RuntimeException | LinkageError failure) {
                    QzArchitect.LOG.error("Could not open the blueprint directory", failure);
                    ArchitectClientRuntime.postCompletion(() -> {
                        if (attached && lifetime == life) feedback(true, "qz_architect.placement.browser.folder_failed");
                    });
                }
            });
        } catch (RejectedExecutionException full) { feedback(true, "qz_architect.placement.browser.folder_failed"); }
    }

    void feedback(boolean error, String key, Object... arguments) {
        outcome.set(new Outcome(error, key, arguments));
    }

    void externalFeedback(boolean error, String message) {
        // 控制器已本地化的公开反馈作为外部事实保留。
        outcome.set(new Outcome(error, message));
    }

    private boolean valid(long life, long generation) {
        return attached && lifetime == life && listingGeneration == generation;
    }

    private static void cancel(ThreadPoolExecutor worker, Future<?> work) {
        if (work == null) return;
        work.cancel(false);
        if (work instanceof Runnable) worker.remove((Runnable) work);
    }
}
