package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.network.ObservationDelta;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.qz_architect.server.ObservationInvalidation;

/**
 * 客户端持久投影观察管理器。
 *
 * <p>它只接收服务端授权的 readout 与逐格 delta。多个授权投影可以同时保留；选中 id 只供控制台/HUD
 * 使用，不会从集合中删除其他投影，也不会在这里改变执行目标。</p>
 */
public final class ProjectionObservationClient {

    /** 聚合逐格事实的总 cell 上限；超出的授权仍保留公开 AABB/摘要，但只走 coarse fallback。 */
    public static final long MAX_AUTHORIZED_CELLS = 4L * ProjectionTargetView.MAX_CELLS;

    private final Map<Long, ProjectionTargetView> views = new LinkedHashMap<Long, ProjectionTargetView>();
    private List<ProjectionTargetView> visibleSnapshot = Collections.emptyList();
    private final Set<Long> authorizedProjectionIds = new HashSet<Long>();
    private final ProjectionInvalidationQueue invalidations;
    private long selectedProjectionId;
    private boolean released;

    public ProjectionObservationClient() { this(512); }
    public ProjectionObservationClient(int invalidationCapacity) {
        invalidations = new ProjectionInvalidationQueue(invalidationCapacity);
    }

    public boolean apply(ProjectionReadout readout, ObservationDelta delta) {
        if (released || readout == null || delta == null || !readout.getObservation().isPresent()) { return false; }
        long id = readout.getId();
        if (!authorizedProjectionIds.contains(Long.valueOf(id))) {
            return false;
        }
        ProjectionTargetView view = views.get(id);
        if (view == null || !sameBox(view.getReadout(), readout)
            || view.getReadout().getObservation().getTargetGeneration() != readout.getObservation().getTargetGeneration()
            || view.getReadout().getObservation().getRuleGeneration() != readout.getObservation().getRuleGeneration()) {
            return false;
        }
        view.apply(readout, delta);
        return view.wasLastApplyAccepted();
    }

    public boolean accept(ProjectionReadout readout, ObservationDelta delta) { return apply(readout, delta); }

    /** 存在性可被进度缓存保护；观察授权与事实页只来自被采纳的原始清单。 */
    public void updateView(View effectiveView, View receivedView) {
        if (released) { return; }
        if (receivedView != null && receivedView.isObservationAuthorization()) {
            Map<Long, ProjectionReadout> metadata = new LinkedHashMap<Long, ProjectionReadout>();
            if (effectiveView != null) {
                for (ProjectionReadout row : effectiveView.getProjections()) { metadata.put(Long.valueOf(row.getId()), row); }
            }
            List<ProjectionReadout> authorized = new ArrayList<ProjectionReadout>();
            for (ProjectionReadout row : receivedView.getProjections()) {
                if (row.getObservation().isPresent() && sameBox(row, metadata.get(Long.valueOf(row.getId())))) { authorized.add(row); }
            }
            updateAuthorizedView(new View(authorized, receivedView.getRevision(), true));
        }
        updatePublicView(effectiveView);
    }

    /** 同步当前授权清单；摘要本身只建立 UNOBSERVED，不生成逐格结论。 */
    private void updatePublicView(View nextView) {
        if (released || nextView == null) { return; }
        Set<Long> present = new HashSet<Long>();
        for (ProjectionReadout metadata : nextView.getProjections()) {
            Long id = Long.valueOf(metadata.getId());
            present.add(id);
            ProjectionTargetView current = views.get(id);
            if (current != null && !sameLayout(current.getReadout(), metadata)) { remove(id.longValue()); }
        }
        for (Long id : new ArrayList<Long>(views.keySet())) {
            if (!present.contains(id)) { remove(id.longValue()); }
        }
    }

    public void updateView(View nextView) {
        updateView(nextView, nextView);
    }

    private void updateAuthorizedView(View nextView) {
        if (released) { return; }
        Set<Long> authorized = new HashSet<Long>();
        if (nextView != null) {
            for (ProjectionReadout readout : nextView.getProjections()) {
                if (!readout.getObservation().isPresent()) { continue; }
                if (observeReadout(readout)) {
                    authorized.add(Long.valueOf(readout.getId()));
                }
            }
        }
        for (Long id : new ArrayList<Long>(views.keySet())) {
            if (!authorized.contains(id)) { remove(id.longValue()); }
        }
        authorizedProjectionIds.clear();
        authorizedProjectionIds.addAll(authorized);
    }

    public boolean observeReadout(ProjectionReadout readout) {
        if (released || readout == null || !readout.getObservation().isPresent()) { return false; }
        long id = readout.getId();
        ProjectionTargetView view = views.get(id);
        if (view == null || !sameBox(view.getReadout(), readout)) {
            long currentCells = view == null ? 0L : view.cellCount();
            long requestedCells = ProjectionTargetView.estimatedCellCount(readout);
            if (usedCells() - currentCells + requestedCells > MAX_AUTHORIZED_CELLS) {
                return false;
            }
            authorizedProjectionIds.add(Long.valueOf(id));
            if (view != null) { view.release(); }
            view = new ProjectionTargetView(readout);
            views.put(id, view);
            visibleSnapshot = null;
        } else {
            authorizedProjectionIds.add(Long.valueOf(id));
        }
        view.observeReadout(readout);
        if (readout.getObservationDelta() != null) { apply(readout, readout.getObservationDelta()); }
        return true;
    }

    public ProjectionTargetView view(long projectionId) { return views.get(projectionId); }

    public long usedCells() {
        long total = 0L;
        for (ProjectionTargetView view : views.values()) { total += view.cellCount(); }
        return total;
    }
    public Collection<ProjectionTargetView> views() { return visibleViews(); }
    /** 集合成员不变时复用只读快照；行内事实仍由目标对象的修订号驱动。 */
    public List<ProjectionTargetView> visibleViews() {
        if (visibleSnapshot == null) {
            visibleSnapshot = Collections.unmodifiableList(new ArrayList<>(views.values()));
        }
        return visibleSnapshot;
    }
    public int size() { return views.size(); }

    public void select(long projectionId) {
        selectedProjectionId = projectionId > 0L && views.containsKey(projectionId) ? projectionId : 0L;
    }
    public long selectedProjectionId() { return selectedProjectionId; }

    public boolean enqueue(ObservationInvalidation invalidation) {
        if (released || invalidation == null) { return false; }
        ProjectionTargetView view = views.get(invalidation.getProjectionId());
        if (view == null || !view.acceptsInvalidation(invalidation)) return false;
        view.invalidateSummary(invalidation);
        return invalidations.enqueue(invalidation);
    }
    public int pendingInvalidations() { return invalidations.size(); }

    /** @return 本次处理的失效事件数；每次事件只影响自身投影。 */
    public int drain(int limit) {
        if (released || limit < 0) { return 0; }
        int processed = 0;
        for (ObservationInvalidation invalidation : invalidations.drain(limit)) {
            ProjectionTargetView view = views.get(invalidation.getProjectionId());
            if (view != null) { view.invalidate(invalidation); }
            processed++;
        }
        for (Map.Entry<Long, ObservationInvalidation> overflow : invalidations.drainOverflowedInvalidations().entrySet()) {
            ProjectionTargetView view = views.get(overflow.getKey());
            if (view != null) { view.markUnobservedThrough(overflow.getValue()); }
            processed++;
        }
        int maintenanceBudget = Math.max(0, limit - processed);
        if (maintenanceBudget > 0) {
            for (ProjectionTargetView view : views.values()) {
                if (maintenanceBudget <= 0) break;
                int used = view.maintainInvalidation(maintenanceBudget);
                processed += used;
                maintenanceBudget -= used;
            }
        }
        return processed;
    }

    public void remove(long projectionId) {
        invalidations.removeProjection(projectionId);
        authorizedProjectionIds.remove(Long.valueOf(projectionId));
        ProjectionTargetView view = views.remove(projectionId);
        if (view != null) {
            visibleSnapshot = null;
            view.release();
        }
        if (selectedProjectionId == projectionId) { selectedProjectionId = 0L; }
    }

    public void reset() {
        for (ProjectionTargetView view : views.values()) { view.release(); }
        views.clear();
        visibleSnapshot = Collections.emptyList();
        authorizedProjectionIds.clear();
        selectedProjectionId = 0L;
        invalidations.reset();
        released = false;
    }

    public void release() {
        if (released) { return; }
        released = true;
        for (ProjectionTargetView view : views.values()) { view.release(); }
        views.clear();
        visibleSnapshot = Collections.emptyList();
        authorizedProjectionIds.clear();
        selectedProjectionId = 0L;
        invalidations.release();
    }

    public boolean isReleased() { return released; }

    private static boolean sameBox(ProjectionReadout first, ProjectionReadout second) {
        return sameLayout(first, second) && first != null && second != null
            && first.getObservation().getConnectionEpoch() == second.getObservation().getConnectionEpoch()
            && first.getBlueprintDigest().equals(second.getBlueprintDigest());
    }

    private static boolean sameLayout(ProjectionReadout first, ProjectionReadout second) {
        if (first == null || second == null || first.getBox() == null || second.getBox() == null) {
            return first == second || first != null && second != null && first.getBox() == second.getBox();
        }
        return first.getDimension() == second.getDimension()
            && first.getTransform().equals(second.getTransform())
            && first.getOriginX() == second.getOriginX() && first.getOriginY() == second.getOriginY()
            && first.getOriginZ() == second.getOriginZ()
            && first.getBox().getMinX() == second.getBox().getMinX()
            && first.getBox().getMinY() == second.getBox().getMinY()
            && first.getBox().getMinZ() == second.getBox().getMinZ()
            && first.getBox().getMaxX() == second.getBox().getMaxX()
            && first.getBox().getMaxY() == second.getBox().getMaxY()
            && first.getBox().getMaxZ() == second.getBox().getMaxZ();
    }
}
