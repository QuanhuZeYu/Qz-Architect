package club.heiqi.qz_architect.client.placement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.render.GhostRenderContext;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;

/** 持久投影的模型工作集；编辑会话结束不结束它，授权和可见域决定其生命周期。 */
@SideOnly(Side.CLIENT)
public final class ProjectionGhostPreviews {

    private final ProjectionBlueprintSources sources;
    private final BlueprintFileLoader files;
    private final Map<ProjectionTargetView, Entry> byTarget = new IdentityHashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final Set<ProjectionTargetView> wanted = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<String> digests = new HashSet<>();
    private WorldClient world;
    private int cursor;
    private long selectedId;

    public ProjectionGhostPreviews(ProjectionBlueprintSources sources, BlueprintFileLoader files) {
        this.sources = sources;
        this.files = files;
    }

    /** 每 tick 更新工作集与异步来源；不在绘制热路径列举文件或解析注册表。 */
    public void update(Minecraft minecraft, List<ProjectionTargetView> views, long selected) {
        if (world != minecraft.theWorld) {
            release();
            world = minecraft.theWorld;
        }
        selectedId = selected;
        wanted.clear();
        digests.clear();
        if (world != null && minecraft.thePlayer != null) collectVisible(minecraft, views);
        prune();
        sources.retain(digests);
        sources.advance();
        if (wanted.isEmpty()) return;
        MinecraftContentRules rules = MinecraftContributions.current();
        // 先处理当前选中项，其余按已有工作集轮转，避免每次固定首项独占来源读取。
        for (ProjectionTargetView target : wanted) {
            if (target.getProjectionId() == selected) ensure(target, minecraft, rules);
        }
        int count = views.size();
        for (int i = 0; i < count; i++) {
            ProjectionTargetView target = views.get((cursor + i) % count);
            if (wanted.contains(target) && target.getProjectionId() != selected) ensure(target, minecraft, rules);
        }
    }
    private void collectVisible(Minecraft minecraft, List<ProjectionTargetView> views) {
        double reach = ProjectionVisibility.reachOf(minecraft.gameSettings.renderDistanceChunks);
        long remaining = QzArchitectClientConfig.projectionModelCells();
        for (int priority = 0; priority < 2; priority++) {
            for (int i = 0; i < views.size(); i++) {
                ProjectionTargetView target = views.get(i);
                if ((target.getProjectionId() == selectedId) != (priority == 0)) continue;
                ProjectionReadout readout = target.getReadout();
                if (!visible(minecraft, target, readout, reach) || target.getCellCount() > remaining) continue;
                remaining -= target.getCellCount();
                wanted.add(target);
                digests.add(readout.getBlueprintDigest());
            }
        }
    }

    private boolean visible(Minecraft minecraft, ProjectionTargetView target, ProjectionReadout readout, double reach) {
        return !target.isReleased() && target.isAuthorized() && target.getCellCount() > 0
            && readout != null && readout.getBox() != null && !readout.getBlueprintDigest().isEmpty()
            && readout.getDimension() == world.provider.dimensionId
            && ProjectionVisibility.withinReach(readout.getBox(), minecraft.thePlayer.posX,
                minecraft.thePlayer.posY, minecraft.thePlayer.posZ, reach);
    }

    private void prune() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry entry = entries.get(i);
            if (wanted.contains(entry.target)) continue;
            entry.release();
            byTarget.remove(entry.target);
            entries.remove(i);
        }
    }

    private void ensure(ProjectionTargetView target, Minecraft minecraft, MinecraftContentRules rules) {
        Entry entry = byTarget.get(target);
        if (entry == null) {
            entry = new Entry(target);
            byTarget.put(target, entry);
            entries.add(entry);
        }
        // current() 每次返回新的规则包装器；只有 owner 发布的新 RuleSnapshot 才使模型和失败缓存换代。
        if (entry.source != null && (entry.source.getRules().snapshot() != rules.snapshot()
            || !entry.source.acceptsProjectionTarget(target))) {
            entry.release();
            entry.failed = false;
        }
        if (entry.rules == null || entry.rules.snapshot() != rules.snapshot()) {
            entry.failed = false;
            entry.rules = rules;
        }
        if (entry.failed) return;
        String digest = target.getReadout().getBlueprintDigest();
        Blueprint original = sources.find(digest);
        if (original == null) {
            if (sources.state(digest) == ProjectionBlueprintSources.State.IDLE) {
                sources.request(files, ClientDecodePolicies.localRead(minecraft.isSingleplayer()), digest,
                    QzArchitectClientConfig.maxBlueprintBytes());
            }
            return;
        }
        try {
            if (entry.preview == null) {
                entry.source = new ProjectionPreviewSource(original, digest, rules, target);
                entry.preview = new PlacementGhostPreview(entry.source);
                entry.preview.setAuthoritativeTargetView(target);
                QzArchitect.LOG.info("已接通持久投影模型：projection={} digest={}", target.getProjectionId(), digest);
            }
            entry.preview.syncAuthoritativeChanges();
        } catch (java.io.IOException | RuntimeException | LinkageError failure) {
            entry.fail(failure);
        }
    }

    public void scan(WorldClient current, long deadlineNanos) {
        if (current != world) return;
        int count = entries.size();
        for (int i = 0; i < count && System.nanoTime() - deadlineNanos < 0L; i++) {
            Entry entry = entries.get((cursor + i) % count);
            if (entry.preview == null || entry.failed) continue;
            try {
                entry.preview.scanUntil(current, deadlineNanos);
            } catch (RuntimeException | LinkageError failure) {
                entry.fail(failure);
            }
        }
    }

    /** 编译按共享截止时间推进；已编译模型在所有帧提交，与轮转编译起点无关。 */
    public void render(double x, double y, double z, int atlas, long deadlineNanos, PlacementGhostPreview editing) {
        prepareModels(deadlineNanos);
        for (int i = 0; i < entries.size(); i++) entries.get(i).drawn = false;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.target.getProjectionId() == selectedId) draw(entry, x, y, z, atlas, editing);
        }
        int count = entries.size();
        for (int i = 0; i < count; i++) {
            // 显示胜者按稳定工作集顺序决定；只有编译预算轮转，避免重叠模型每帧交换。
            Entry entry = entries.get(i);
            if (entry.target.getProjectionId() != selectedId) draw(entry, x, y, z, atlas, editing);
        }
        if (count > 0) cursor = (cursor + 1) % count;
    }

    private void prepareModels(long deadlineNanos) {
        // 入包任务可能在 tick 后、绘制前采纳 delta；必须在 marker 破坏性消费 dirty 前采样。
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.preview != null && !entry.failed) entry.preview.syncAuthoritativeChanges();
        }
        int compiling = entries.size();
        for (int i = 0; i < compiling && System.nanoTime() - deadlineNanos < 0L; i++) {
            Entry entry = entries.get((cursor + i) % compiling);
            if (entry.preview == null || entry.failed) continue;
            try {
                entry.preview.compileUntil(deadlineNanos);
            } catch (RuntimeException | LinkageError failure) {
                entry.fail(failure);
            }
        }
    }

    private void draw(Entry entry, double x, double y, double z, int atlas, PlacementGhostPreview editing) {
        if (entry.preview == null || entry.failed || entry.target.isReleased() || atlas <= 0
            || QzArchitectClientConfig.blueprintHologramOpacity() <= 0.0F
            || editing != null && editing.getAuthoritativeTargetView() == entry.target || overlapsDrawn(entry)) return;
        try {
            entry.preview.render(x, y, z, atlas, GhostRenderContext.fixedFunction());
            entry.drawn = true;
        } catch (RuntimeException | LinkageError failure) {
            entry.fail(failure);
        }
    }

    private boolean overlapsDrawn(Entry next) {
        RegionBounds box = next.source.getBounds();
        for (int i = 0; i < entries.size(); i++) {
            Entry previous = entries.get(i);
            if (!previous.drawn) continue;
            RegionBounds other = previous.source.getBounds();
            if (box.minX() <= other.maxX() && box.maxX() >= other.minX()
                && box.minY() <= other.maxY() && box.maxY() >= other.minY()
                && box.minZ() <= other.maxZ() && box.maxZ() >= other.minZ()) return true;
        }
        return false;
    }

    public PlacementGhostPreview modelFor(ProjectionTargetView target) {
        Entry entry = byTarget.get(target);
        return entry == null || entry.failed ? null : entry.preview;
    }

    public void invalidateModels() {
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            entry.failed = false;
            if (entry.preview != null) entry.preview.invalidateModels();
        }
    }

    /** 只释放本工作集的 GPU；来源由控制器在断线时清理，待授权移交不因换一个编辑会话丢失。 */
    public void release() {
        for (int i = 0; i < entries.size(); i++) entries.get(i).release();
        entries.clear();
        byTarget.clear();
        wanted.clear();
        digests.clear();
        cursor = 0;
    }

    private static final class Entry {
        final ProjectionTargetView target;
        ProjectionPreviewSource source;
        PlacementGhostPreview preview;
        MinecraftContentRules rules;
        boolean failed;
        boolean drawn;

        Entry(ProjectionTargetView target) { this.target = target; }

        void fail(Throwable failure) {
            QzArchitect.LOG.error("持久投影模型显示失败，保留范围和状态：projection=" + target.getProjectionId(), failure);
            release();
            failed = true;
        }

        void release() {
            if (preview != null) preview.dispose();
            preview = null;
            source = null;
            drawn = false;
        }
    }
}
