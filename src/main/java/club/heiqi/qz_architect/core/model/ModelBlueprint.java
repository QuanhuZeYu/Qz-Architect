package club.heiqi.qz_architect.core.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.capture.ContentAssembler;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.library.BlueprintKind;
import club.heiqi.qz_architect.core.library.BlueprintJob;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.storage.binary.BodyWriter;

/** 固定一次编译的几何、素材和来源。只在图库后台展开当前页，取消和失败不发布半张卡。 */
public final class ModelBlueprint implements BlueprintJob {

    private static final int PAGE = BodyWriter.PAGE_SIZE;
    private final Geometry geometry;
    private final Bounds bounds;
    private final Interpretation[] palette;
    private final RecordRef[][] materials;
    private final Function<BlueprintIdentity, Path> files;
    private final List<Path> archives;
    private final String preserved;
    private final Predicate<String> transparent;
    private ModelFiles dependencies;
    private final UUID owner;
    private final String name;
    private boolean pathProjection;
    private final ModelRecipe recipe;
    private Path directory;
    private BodyWriter writer;
    private ContentAssembler entries;
    private ModelSources sources;
    private BlueprintLibrary.Publication publication;
    private RecordRef preserve;
    private RecordRef[] page;
    private int x, y, z, cursor;
    private boolean occupied;
    private volatile long written;
    private volatile boolean cancelled;

    public ModelBlueprint(UUID owner, String name, Geometry geometry, Interpretation[] palette,
        Function<BlueprintIdentity, Path> files, List<Path> archives, String preserved, Predicate<String> transparent) {
        this(owner, name, geometry, palette, files, archives, preserved, transparent, null);
    }

    public ModelBlueprint(UUID owner, String name, Geometry geometry, Interpretation[] palette,
        Function<BlueprintIdentity, Path> files, List<Path> archives, String preserved, Predicate<String> transparent,
        ModelRecipe recipe) {
        this.recipe = recipe;
        this.preserved = java.util.Objects.requireNonNull(preserved);
        this.transparent = java.util.Objects.requireNonNull(transparent);
        this.geometry = geometry;
        this.archives = new java.util.ArrayList<>(archives);
        this.palette = palette.clone();
        materials = new RecordRef[palette.length][8];
        this.files = files;
        bounds = geometry.bounds;
        this.owner = owner;
        this.name = name;
    }

    /** 现场绘制的私有投影只保留路径用途，不附带可编辑源图。 */
    public ModelBlueprint pathProjection() {
        if (recipe != null || writer != null) throw new IllegalStateException("仅可在生成无源图的投影前标记路径");
        pathProjection = true;
        return this;
    }

    private CaptureRequest request() {
        String origin = pathProjection ? BlueprintKind.PATH_PROJECTION : BlueprintKind.LEGACY_MODEL;
        if (recipe != null) origin = BlueprintKind.modelSource(recipe.pathBased());
        return new CaptureRequest(owner, origin, name, 0, 0, 0, bounds.sizeX() - 1, bounds.sizeY() - 1,
            bounds.sizeZ() - 1);
    }

    public void cancel() {
        cancelled = true;
    }

    public boolean cancelled() {
        return cancelled;
    }

    public int percent() {
        return (int) (written * 100.0 / bounds.volume());
    }

    public BlueprintIdentity published() {
        return publication == null ? null : publication.publishedIdentity();
    }

    public BlueprintIdentity advance(BlueprintIndex index, long deadline, BooleanSupplier active) throws IOException {
        if (writer == null) {
            directory = Files.createTempDirectory(index.directory(), ".model-");
            writer = new BodyWriter(directory, bounds.sizeX(), bounds.sizeY(), bounds.sizeZ());
            entries = new ContentAssembler(writer);
            dependencies = new ModelFiles(files, archives, active);
            sources = new ModelSources(dependencies, active, transparent);
            sources.target(geometry);
            sources.palette(palette);
        }
        while (x < bounds.sizeX()) {
            if (!active.getAsBoolean() || System.nanoTime() >= deadline) return null;
            if (!writePage(deadline, active)) return null;
        }
        if (!occupied) throw new IOException("当前选择没有方块");
        if (entries != null) {
            entries.finish();
            entries = null;
            sources.close();
            sources = null;
        }
        if (publication == null) {
            Path body = writer.finish(deadline, active);
            if (body == null) return null;
            // 与正文一起暂存并原子发布，避免只有可放置成品、没有节点源图。
            publication = new BlueprintLibrary(index).beginPublish(body, request(), recipe == null ? null : recipe.encode());
        }
        return publication.advance(deadline, active);
    }

    private RecordRef cell(int i, int j, int k) throws IOException {
        Voxel voxel = geometry.at(bounds.minX + i, bounds.minY + j, bounds.minZ + k, sources);
        if (voxel == null) {
            if (preserve == null) preserve = entries.content(preserved, SemanticValue.properties());
            return preserve;
        }
        occupied = true;
        if (voxel.card != null) return sources.write(entries, voxel, i, j, k);
        if (voxel.material >= palette.length || palette[voxel.material] == null) {
            throw new IOException("未选择材料槽 " + voxel.material + " 的方块");
        }
        int pose = voxel.turns + (voxel.mirror ? 4 : 0);
        RecordRef[] variants = materials[voxel.material];
        if (variants[pose] == null) {
            Interpretation material = palette[voxel.material];
            variants[pose] = pose == 0 ? entries.content(material.identity, material.localState)
                : sources.material(entries, voxel, material.identity, material.localState);
        }
        return variants[pose];
    }

    private boolean writePage(long deadline, BooleanSupplier active) throws IOException {
        int dx = Math.min(PAGE, bounds.sizeX() - x);
        int dy = Math.min(PAGE, bounds.sizeY() - y);
        int dz = Math.min(PAGE, bounds.sizeZ() - z);
        if (page == null) page = new RecordRef[dx * dy * dz];
        while (cursor < page.length) {
            if ((cursor & 15) == 0 && (!active.getAsBoolean() || System.nanoTime() >= deadline)) return false;
            page[cursor] = cell(x + cursor / (dy * dz), y + cursor / dz % dy, z + cursor % dz);
            cursor++;
        }
        entries.page(x / PAGE, y / PAGE, z / PAGE, page);
        written += page.length;
        page = null;
        cursor = 0;
        z += dz;
        if (z == bounds.sizeZ()) {
            z = 0;
            y += dy;
            if (y == bounds.sizeY()) {
                y = 0;
                x += dx;
            }
        }
        return true;
    }

    @Override
    public void close() throws IOException {
        try (BodyWriter body = writer; BlueprintLibrary.Publication card = publication;
            ModelFiles assets = dependencies; ModelSources inputs = sources) {
            if (entries != null) entries.discard();
        } finally {
            if (directory != null) CaptureJob.deleteTemporary(directory);
        }
    }
}
