package club.heiqi.qz_architect.core.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.library.BlueprintJob;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.model.ModelRecipe.Material;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.BodyWriter;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardRewriter;

/** 直接修改成品的建材表。只转写匹配的独立条目，空间、实体、附件和未匹配记录保持原样。 */
public final class MaterialEdit implements BlueprintJob {
    public static final class Change {
        final Material from;
        final Material to;

        public Change(Interpretation from, Interpretation to) {
            this.from = independent(from);
            this.to = independent(to);
            if (matches(this.to)) throw new IllegalArgumentException("请选择不同的建材");
        }

        private static Material independent(Interpretation block) {
            if (block == null || !block.semanticComplete || block.tileEntity || block.dependent
                || block.hasCompanion || !block.problem.isEmpty()) throw new IllegalArgumentException("请选择独立建材");
            return new Material(block.identity, block.localState);
        }

        boolean matches(Material value) {
            return from.identity.equals(value.identity) && ModelSources.sameMaterialState(from.state, value.state);
        }
    }

    private final BlueprintSummary source;
    private final List<Change> changes = new ArrayList<>();
    private final String copyName;
    private final boolean[] found;
    private BlueprintIndex.Revision version;
    private PngCardRewriter.RewriteSession check;
    private BodyReader reader;
    private BodyWriter writer;
    private Path directory;
    private byte[] recipe;
    private long record, page;
    private BlueprintLibrary.Publication publication;
    private volatile boolean cancelled, unknown;
    private volatile int percent;

    /** copyName 为空引用时更新原图，否则使用独立名称另存。 */
    public MaterialEdit(BlueprintSummary source, List<Change> changes, String copyName) {
        this.source = source;
        this.copyName = copyName;
        if (copyName != null && (copyName.trim().isEmpty() || copyName.length() > 4096)) {
            throw new IllegalArgumentException("副本名称为空或过长");
        }
        if (changes.isEmpty()) throw new IllegalArgumentException("请选择要替换的建材");
        if (source.editable() && changes.size() > ModelRecipe.MAX_SLOTS) {
            throw new IllegalArgumentException("换材项超过可编辑模型的材料表容量");
        }
        for (Change change : changes) {
            for (Change existing : this.changes) {
                if (existing.matches(change.from)) throw new IllegalArgumentException("同一种建材只能指定一个去向");
            }
            this.changes.add(change);
        }
        found = new boolean[changes.size()];
    }

    @Override
    public BlueprintIdentity revising() {
        return copyName == null ? source.identity : null;
    }

    @Override
    public BlueprintIdentity advance(BlueprintIndex index, long deadline, BooleanSupplier active) throws IOException {
        if (version == null) {
            version = index.revision(source.identity);
            check = PngCardRewriter.beginVerify(version.file(), source.identity, active);
        }
        if (check != null) {
            if (!check.advance(deadline)) return null;
            check.close();
            check = null;
            if (source.editable()) {
                ModelRecipe author = ModelRecipe.open(version.file(), source.identity, active);
                recipe = author.replaced(new ModelCard(source), changes).encode();
            }
            reader = PngCardReader.openBody(version.file(), source.identity, active, 256);
            directory = Files.createTempDirectory(index.directory(), ".materials-");
            writer = new BodyWriter(directory, reader.sizeX(), reader.sizeY(), reader.sizeZ());
        }
        if (reader != null) {
            while (record < reader.recordCount()) {
                if (!active.getAsBoolean() || System.nanoTime() >= deadline) return null;
                reader.copyRecord(record, writer, this::replace);
                record++;
            }
            while (page < reader.pageCount()) {
                if (!active.getAsBoolean() || System.nanoTime() >= deadline) return null;
                reader.copyPage(page, writer);
                page++;
                percent = (int) (90.0 * page / reader.pageCount());
            }
            for (boolean hit : found) {
                if (!hit) throw new IOException("原建材已变化，请重新打开蓝图");
            }
            reader.close();
            reader = null;
        }
        if (publication == null) {
            Path body = writer.finish(deadline, active);
            if (body == null) return null;
            String name = copyName == null ? source.name : copyName.trim();
            CaptureRequest request = new CaptureRequest(source.owner, source.world, name, 0, 0, 0,
                source.sizeX - 1, source.sizeY - 1, source.sizeZ - 1);
            BlueprintLibrary library = new BlueprintLibrary(index);
            publication = copyName == null ? library.beginRevision(body, request, recipe, version)
                : library.beginPublish(body, request, recipe);
            percent = 95;
        }
        try {
            BlueprintIdentity saved = publication.advance(deadline, active);
            if (saved != null) percent = 100;
            return saved;
        } catch (PngCardRewriter.PublicationUnknown error) {
            unknown = true;
            throw error;
        }
    }

    private ContentRecord replace(ContentRecord original) {
        for (int i = 0; i < changes.size(); i++) {
            Change change = changes.get(i);
            if (change.from.identity.equals(original.contract)
                && ModelSources.sameMaterialState(change.from.state, original.value)) {
                found[i] = true;
                return new ContentRecord(original.ref, change.to.identity, change.to.state);
            }
        }
        return original;
    }

    @Override
    public void cancel() {
        cancelled = true;
    }

    @Override
    public boolean cancelled() {
        return cancelled;
    }

    @Override
    public int percent() {
        return percent;
    }

    @Override
    public BlueprintIdentity published() {
        return publication == null ? null : publication.publishedIdentity();
    }

    @Override
    public boolean unknown() {
        return unknown;
    }

    @Override
    public void close() throws IOException {
        try (PngCardRewriter.RewriteSession verify = check; BodyReader input = reader;
            BodyWriter output = writer; BlueprintLibrary.Publication card = publication) {
            // 校验、读取、转写和发布都由这一项变更持有。
        } finally {
            if (directory != null) CaptureJob.deleteTemporary(directory);
        }
    }
}
