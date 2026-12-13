package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import club.heiqi.qz_architect.core.construction.InventoryConstruction;
import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionOrder;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/**
 * 后台按施工顺序直接准备正式主体，省去全图现场扫描、逐格磁盘索引与二次排序。
 * 主体之后按有界步骤分类附加资料，来源备份只提供凭据，独立内容才计入未完成；现场由宿主读取。
 */
public final class ConstructionBackend implements BuildJob.Backend {

    private static final int MAXIMUM_ROWS = 4096;
    private final InstanceFacts facts;
    private final BlueprintLibrary library;
    private final ContentRegistry<ConstructionData.Capability> registry;
    private final ConstructionOrder order;
    private final long cellBytes;
    private final Set<String> supportingAttachments;
    private final ConstructionData.Interpreter interpreter;
    private final java.util.function.Consumer<String> contentLog;
    private final java.util.Map<String, Long> contentGaps = new java.util.LinkedHashMap<>();
    private long explained, otherGaps;
    private boolean reported;
    private volatile boolean completionBlocked;
    private Runnable wake = () -> {};
    private Path completionPath;
    private CompletionPages completions, contentCompletions, entityCompletions;
    private long entityCursor;
    private final EntityTargetPreparation entityPreparation = new EntityTargetPreparation();
    private final InventoryPreparation attachmentPreparation = new InventoryPreparation();
    private ConstructionData.Target attachmentTarget;
    private ContentRecord attachmentSource, attachmentProjection;
    private long attachmentSourceBytes, attachmentProjectionBytes;
    private BodyReader body;
    private Path card;
    private BasicFileAttributes version;
    private List<ConstructionData.Target> candidates = Collections.emptyList();
    private int cursor;
    private final ConstructionPreparation preparation = new ConstructionPreparation();
    private long ordinal, rows, bodyRows, visitedCells;
    private BodyReader.AttachmentScanCursor attachments;
    private RecordRef attachment;
    private boolean bodyDone, exhausted;
    private volatile boolean cancelled;

    public ConstructionBackend(InstanceFacts facts, BlueprintLibrary library,
        ContentRegistry<ConstructionData.Capability> registry, long cellBytes, Set<String> supportingAttachments) {
        this(facts, library, registry, cellBytes, supportingAttachments, null, message -> {});
    }

    public ConstructionBackend(InstanceFacts facts, BlueprintLibrary library,
        ContentRegistry<ConstructionData.Capability> registry, long cellBytes, Set<String> supportingAttachments,
        ConstructionData.Interpreter interpreter, java.util.function.Consumer<String> contentLog) {
        // 旧入口也固定完整能力后派生目标视图，避免空解释器绕过初装选择。
        ConstructionData.Interpreter fixed = interpreter == null ? ContentSemantics.snapshot() : interpreter;
        this.interpreter = fixed.forProjection(facts).forConstruction(facts.construction.initialContents);
        this.contentLog = contentLog;
        if (cellBytes <= 0) throw new IllegalArgumentException("现场值的内存上界必须为正数");
        // 宿主逐项执行，现场峰值按本批实际最大成员数计算；普通格位不承担64成员的最坏成本。
        this.cellBytes = cellBytes;
        this.facts = facts;
        this.library = library;
        this.registry = registry;
        this.supportingAttachments = Collections.unmodifiableSet(new java.util.HashSet<>(supportingAttachments));
        order = new ConstructionOrder(facts);
    }

    public ConstructionBackend completionPath(Path path) {
        completionPath = path;
        return this;
    }

    @Override
    public boolean ready() { return !completionBlocked; }

    @Override
    public void onReady(Runnable wake) { this.wake = wake; }

    @Override
    public void checkpoint() throws IOException {
        if (completions != null) completions.checkpoint();
        if (contentCompletions != null) contentCompletions.checkpoint();
        if (entityCompletions != null) entityCompletions.checkpoint();
    }

    private void active() {
        if (cancelled) throw new java.util.concurrent.CancellationException("实例后台已停止");
    }

    @Override
    public void cancel() {
        cancelled = true;
    }

    @Override
    public long rows() {
        return rows;
    }

    @Override
    public void open() throws IOException {
        active();
        card = library.file(facts.content.id);
        version = Files.readAttributes(card, BasicFileAttributes.class);
        body = PngCardReader.openBody(card, facts.content, () -> {
            active();
            return true;
        }, 256);
        if (body.sizeX() != facts.sizeX || body.sizeY() != facts.sizeY || body.sizeZ() != facts.sizeZ)
            throw new IOException("建造蓝图尺寸不匹配");
        bodyRows = Math.multiplyExact(Math.multiplyExact(facts.sizeX, facts.sizeY), facts.sizeZ);
        rows = Math.addExact(bodyRows, body.entityCount());
        attachments = body.scanAttachments();
        if (completionPath != null) {
            Runnable released = () -> { completionBlocked = false; wake.run(); };
            completions = new CompletionPages(completionPath, facts, true, released);
            contentCompletions = CompletionPages.contents(CompletionPages.contentsFile(completionPath), facts, true, released);
        }
        unchanged();
    }

    private void unchanged() throws IOException {
        active();
        BasicFileAttributes now = Files.readAttributes(card, BasicFileAttributes.class);
        if (!now.isRegularFile() || now.size() != version.size()
            || !now.lastModifiedTime()
                .equals(version.lastModifiedTime())
            || !Objects.equals(now.fileKey(), version.fileKey())) throw new IOException("建造期间蓝图来源已变化");
    }

    private boolean candidates() throws IOException {
        if (cursor < candidates.size()) return true;
        ConstructionOrder.Box box = order.nextOrdered(MAXIMUM_ROWS);
        if (box == null) {
            bodyDone = true;
            return false;
        }
        List<ConstructionData.Target> next = new ArrayList<>();
        body.readCellRefs(
            box.low[0],
            box.low[1],
            box.low[2],
            box.high[0],
            box.high[1],
            box.high[2],
            (x, y, z, ref) -> next.add(new ConstructionData.Target(x, y, z, ref)));
        // 行中只有一个局部轴变化；页枚举沿局部正向，镜像后反转即为世界次轴正向。
        if (next.size() > 1) {
            ConstructionData.Target a = next.get(0), b = next.get(next.size() - 1);
            int third = (facts.construction.axis.ordinal() + 2) % 3;
            if (facts.transform.cell(a.x, a.y, a.z)[third] > facts.transform.cell(b.x, b.y, b.z)[third])
                Collections.reverse(next);
        }
        candidates = next;
        cursor = 0;
        return true;
    }

    @Override
    public BuildJob.Segment next(long available, long workNanos) throws IOException {
        unchanged();
        long deadline = System.nanoTime() + workNanos, bytes = 0, minimum = 512;
        long worldBytes = Math.multiplyExact(cellBytes, 3L);
        long pageBytes = completions == null ? 0 : Math.multiplyExact(CompletionPages.CACHE_BYTES, 2L);
        if (bodyDone) return supplementary(available, deadline);
        List<BuildJob.Work> selected = new ArrayList<>();
        while (selected.size() < MAXIMUM_ROWS) {
            active();
            if (!candidates()) break;
            ConstructionData.Target candidate = candidates.get(cursor);
            // 共享工作区每片预留一次；解码阶段也保留此前已选项目的现场峰值。
            long progressBytes = completions == null ? 0 : CompletionPages.workBytes(candidate);
            long remaining = Math.max(0, available - bytes - worldBytes - pageBytes - progressBytes);
            ConstructionData.Prepared prepared = preparation.prepare(
                body,
                candidate,
                remaining,
                ConstructionPreparation.TARGET_BYTES,
                interpreter,
                facts.transform,
                deadline);
            minimum = Math.addExact(Math.addExact(worldBytes, pageBytes),
                Math.addExact(progressBytes, prepared.minimum));
            if (prepared.targets.isEmpty()) {
                if (selected.isEmpty()) bytes = prepared.bytes;
                else preparation.clear();
                break;
            }
            ConstructionData.Target target = prepared.targets.get(0);
            progressBytes = completions == null ? 0 : CompletionPages.workBytes(target);
            long nextWorldBytes = Math.max(worldBytes, Math.multiplyExact(cellBytes, target.members.size() + 3L));
            minimum = Math.addExact(Math.addExact(nextWorldBytes, pageBytes),
                Math.addExact(progressBytes, prepared.minimum));
            long needed = Math.addExact(Math.addExact(nextWorldBytes, pageBytes),
                Math.addExact(bytes, Math.addExact(prepared.bytes, progressBytes)));
            if (needed > available) break;
            worldBytes = nextWorldBytes;
            ConstructionData.Target contentOwner = atCandidate(target, candidate);
            // 普通库存已由目标用途剔除；所属内容保留的滤芯等配置实物仍须沿共同阶段付料安装。
            ContentRecord inventory = InventoryConstruction.inline(contentOwner);
            long contentBytes = inventory == null ? 0 : Math.addExact(InventoryConstruction.workBytes(inventory),
                contentCompletions == null ? 0 : CompletionPages.workBytes(contentOwner));
            minimum = Math.addExact(minimum, contentBytes);
            if (Math.addExact(needed, contentBytes) > available) break;
            ContentRecord content = target.content;
            ConstructionData.Interpretation interpretation = target.interpretation;
            ConstructionData.Capability capability = registry
                .find(interpretation == null ? content.contract : interpretation.identity);
            completionBlocked = completions != null;
            BuildJob.Completion completion = completions == null ? null : completions.pin(target);
            if (completions != null && completion == null) break;
            BuildJob.Completion contentCompletion = contentCompletions == null || inventory == null ? null : contentCompletions.pin(InventoryConstruction.target(contentOwner, inventory));
            if (contentCompletions != null && inventory != null && contentCompletion == null) {
                if (completion != null) completion.close();
                break;
            }
            completionBlocked = false;
            if (interpretation != null) {
                String problem = interpretation.problem;
                if (problem.isEmpty() && interpretation.hasCompanion && target.members.size() != 2)
                    problem = "安装组成缺少实际捕获成员";
                if (problem.isEmpty()) explained = Math.incrementExact(explained);
                else {
                    String key = interpretation.identity + " / " + problem;
                    if (contentGaps.containsKey(key) || contentGaps.size() < 32)
                        contentGaps.put(key, Math.incrementExact(contentGaps.getOrDefault(key, 0L)));
                    else otherGaps = Math.incrementExact(otherGaps);
                }
            }
            selected.add(
                new BuildJob.Work(
                    ordinal,
                    target,
                    content,
                    capability instanceof ConstructionCapability ? (ConstructionCapability) capability : null,
                    Math.addExact(prepared.bytes, progressBytes),
                    completion));
            ordinal = Math.incrementExact(ordinal);
            bytes = Math.addExact(bytes, Math.addExact(prepared.bytes, progressBytes));
            if (inventory != null) {
                selected.add(new BuildJob.Work(ordinal++, InventoryConstruction.target(contentOwner, inventory), inventory,
                    inventoryCapability(), contentBytes, contentCompletion));
                rows = Math.incrementExact(rows);
                bytes = Math.addExact(bytes, contentBytes);
            }
            visitedCells = Math.incrementExact(visitedCells);
            cursor++;
            if (System.nanoTime() >= deadline) break;
        }
        if (bodyDone && visitedCells != bodyRows) throw new IOException("生存建造格位没有覆盖完整蓝图");
        if (!selected.isEmpty()) bytes = Math.addExact(bytes, Math.addExact(worldBytes, pageBytes));
        unchanged();
        return new BuildJob.Segment(selected, bytes, minimum, false, rows, 0, 0);
    }

    private ConstructionCapability inventoryCapability() {
        ConstructionData.Capability capability = registry.find(InventoryConstruction.CONTRACT);
        return capability instanceof ConstructionCapability ? (ConstructionCapability) capability : null;
    }

    private static ConstructionData.Target atCandidate(ConstructionData.Target target, ConstructionData.Target candidate) {
        if (target.x == candidate.x && target.y == candidate.y && target.z == candidate.z) return target;
        for (ConstructionData.Target member : target.members)
            if (member.x == candidate.x && member.y == candidate.y && member.z == candidate.z) return member;
        throw new IllegalStateException("目标准备丢失来源格位");
    }

    private BuildJob.Segment supplementary(long available, long deadline) throws IOException {
        long skipped = 0, references = 0, minimum = 512;
        do {
            active();
            if (attachment == null) {
                boolean done = attachments.advance(1, (x, y, z, id) -> {
                    attachment = new RecordRef(ContentRecord.ANNEX, id);
                    attachmentTarget = new ConstructionData.Target(x, y, z, attachment);
                });
                if (attachment == null && done) {
                    return entities(available, deadline, skipped, references);
                }
            }
            // 先按固定输入语义识别正式附件；初装开关只决定是否安装，不决定附件是否受支持。
            if (attachmentSource == null) {
                minimum = Math.addExact(attachmentBytes(), body.recordMemoryBytes(attachment));
                if (minimum > available || System.nanoTime() >= deadline) break;
                attachmentSource = body.attachmentRecord(attachment.id, attachmentTarget.x, attachmentTarget.y, attachmentTarget.z);
                attachmentSourceBytes = ConstructionPreparation.recordBytes(attachmentSource);
            }
            String contract = attachmentSource.contract;
            if (attachmentProjection == null) {
                long projectionBytes = interpreter.interpretationBytes(attachmentSource);
                minimum = Math.addExact(attachmentBytes(), projectionBytes);
                if (minimum > available || System.nanoTime() >= deadline) break;
                attachmentProjection = interpreter.project(attachmentSource, null);
                attachmentProjectionBytes = attachmentProjection == attachmentSource ? 0
                    : ConstructionPreparation.recordBytes(attachmentProjection);
                if (attachmentProjectionBytes > projectionBytes) {
                    throw new IllegalStateException("库存附件投影超过声明上界");
                }
            }
            ContentRecord annex = attachmentProjection;
            boolean inventory = annex != null && InventoryConstruction.CONTRACT.equals(annex.contract);
            if (inventory && facts.construction.initialContents.inventory && inventoryCapability() != null) {
                long workspace = Math.addExact(Math.multiplyExact(cellBytes, 3L),
                    contentCompletions == null ? 0 : Math.multiplyExact(CompletionPages.CACHE_BYTES, 2L));
                long sourceBytes = Math.addExact(attachmentSourceBytes, attachmentProjectionBytes);
                ConstructionData.Prepared prepared = attachmentPreparation.prepare(body, annex,
                    attachmentTarget.x, attachmentTarget.y, attachmentTarget.z,
                    Math.max(0, available - workspace - sourceBytes), interpreter, facts.transform, deadline);
                minimum = Math.addExact(workspace, Math.addExact(sourceBytes, prepared.minimum));
                if (prepared.targets.isEmpty() || minimum > available) {
                    unchanged();
                    return new BuildJob.Segment(Collections.emptyList(), Math.addExact(sourceBytes, prepared.bytes),
                        minimum, false, rows, skipped, references);
                }
                ConstructionData.Target target = prepared.targets.get(0);
                ContentRecord content = target.content;
                long progressBytes = contentCompletions == null ? 0 : CompletionPages.workBytes(target);
                minimum = Math.addExact(minimum, progressBytes);
                if (minimum > available) break;
                completionBlocked = contentCompletions != null;
                BuildJob.Completion completion = contentCompletions == null ? null : contentCompletions.pin(target);
                if (contentCompletions != null && completion == null) break;
                completionBlocked = false;
                long held = Math.addExact(Math.addExact(workspace, prepared.bytes), Math.addExact(sourceBytes, progressBytes));
                BuildJob.Work item = new BuildJob.Work(ordinal++, target, content, inventoryCapability(), held, completion);
                rows = Math.incrementExact(rows);
                attachmentPreparation.clear();
                clearAttachment();
                attachment = null;
                attachmentTarget = null;
                unchanged();
                return new BuildJob.Segment(Collections.singletonList(item), held, minimum, false, rows, skipped, references);
            }
            boolean supporting = inventory ? !facts.construction.initialContents.inventory
                : ContentRecord.ANNEX.equals(attachment.partition) && supportingAttachments.contains(contract);
            clearAttachment();
            attachment = null;
            attachmentTarget = null;
            if (supporting) references = Math.incrementExact(references);
            else {
                rows = Math.incrementExact(rows);
                skipped = Math.incrementExact(skipped);
            }
        } while (System.nanoTime() < deadline);
        unchanged();
        return new BuildJob.Segment(Collections.emptyList(), attachmentBytes(), minimum, exhausted, rows, skipped, references);
    }

    private long attachmentBytes() {
        return Math.addExact(attachmentPreparation.retainedBytes(),
            Math.addExact(attachmentSourceBytes, attachmentProjectionBytes));
    }

    private void clearAttachment() {
        attachmentSource = null;
        attachmentProjection = null;
        attachmentSourceBytes = 0;
        attachmentProjectionBytes = 0;
    }

    private BuildJob.Segment entities(long available, long deadline, long skipped, long references) throws IOException {
        if (entityCursor == body.entityCount()) {
            exhausted = true;
            return new BuildJob.Segment(Collections.emptyList(), 0, 0, true, rows, skipped, references);
        }
        long workspace = Math.addExact(Math.multiplyExact(cellBytes, 3L),
            completionPath == null ? 512L : Math.addExact(Math.multiplyExact(CompletionPages.CACHE_BYTES, 2L), 512L));
        if (available < 512 || System.nanoTime() >= deadline)
            return new BuildJob.Segment(Collections.emptyList(), entityPreparation.retainedBytes(),
                Math.addExact(workspace, Math.max(512, entityPreparation.retainedBytes())), false, rows, skipped, references);
        // 顺序索引只交引用；正文、解释和重复查询由同一准备器事前准入并跨片持有。
        RecordRef ref = body.entityReference(entityCursor);
        ConstructionData.Prepared prepared = entityPreparation.prepare(body, ref, Math.max(0, available - workspace),
            ConstructionPreparation.TARGET_BYTES, interpreter, facts.transform, deadline);
        long minimum = Math.addExact(workspace, prepared.minimum);
        if (prepared.targets.isEmpty())
            return new BuildJob.Segment(Collections.emptyList(), prepared.bytes, minimum, false, rows, skipped, references);
        ConstructionData.Target target = prepared.targets.get(0);
        body.validateEntityReference(entityCursor, target.content);
        // 内嵌库存只复制小型包装，但其现场规范化工作区也在包装创建前取得额度。
        InventoryConstruction.InlineContents inline = InventoryConstruction.selectInline(target);
        long inventoryBound = inline == null ? 0 : inline.workBound();
        minimum = Math.addExact(Math.addExact(workspace, prepared.bytes), inventoryBound);
        if (minimum > available || System.nanoTime() >= deadline)
            return new BuildJob.Segment(Collections.emptyList(), prepared.bytes, minimum, false, rows, skipped, references);
        ContentRecord inventory = inline == null ? null : inline.record();
        long contentBytes = inventory == null ? 0 : InventoryConstruction.workBytes(inventory);
        if (contentBytes > inventoryBound) throw new IllegalStateException("实体库存工作区超过事前报价");
        long required = Math.addExact(Math.addExact(workspace, prepared.bytes), contentBytes);
        if (completionPath != null && entityCompletions == null)
            entityCompletions = CompletionPages.entities(CompletionPages.entitiesFile(completionPath), facts, body.recordCount(), true,
                () -> { completionBlocked = false; wake.run(); });
        completionBlocked = entityCompletions != null;
        BuildJob.Completion completion = entityCompletions == null ? null : entityCompletions.pinEntity(target.ref, CompletionPages.EntityPhase.INSTALLATION);
        if (entityCompletions != null && completion == null)
            return new BuildJob.Segment(Collections.emptyList(), prepared.bytes, minimum, false, rows, skipped, references);
        BuildJob.Completion contents = entityCompletions == null || inventory == null ? null
            : entityCompletions.pinEntity(target.ref, CompletionPages.EntityPhase.CONTENTS);
        if (entityCompletions != null && inventory != null && contents == null) {
            if (completion != null) completion.close();
            return new BuildJob.Segment(Collections.emptyList(), prepared.bytes, minimum, false, rows, skipped, references);
        }
        completionBlocked = false;
        ConstructionData.Capability capability = registry.find(target.interpretation.identity);
        List<BuildJob.Work> work = new ArrayList<>();
        work.add(new BuildJob.Work(ordinal++, target, target.content,
            capability instanceof ConstructionCapability ? (ConstructionCapability) capability : null, required - contentBytes, completion));
        if (inventory != null) {
            work.add(new BuildJob.Work(ordinal++, InventoryConstruction.target(target, inventory), inventory, inventoryCapability(), contentBytes, contents));
            rows = Math.incrementExact(rows);
        }
        // 批次接收目标后才转移所有权；等待额度或完成页期间保留同一目标，不重读正文。
        entityPreparation.clear();
        entityCursor++;
        unchanged();
        return new BuildJob.Segment(work, required, required, false, rows, skipped, references);
    }

    @Override
    public void close() throws IOException {
        preparation.clear();
        attachmentPreparation.clear();
        clearAttachment();
        attachment = null;
        attachmentTarget = null;
        entityPreparation.clear();
        candidates = Collections.emptyList();
        cursor = 0;
        try {
            try {
                if (completions != null) completions.close();
            } finally {
                completions = null;
                try { if (contentCompletions != null) contentCompletions.close(); }
                finally {
                    contentCompletions = null;
                    try { if (entityCompletions != null) entityCompletions.close(); }
                    finally { entityCompletions = null; if (body != null) body.close(); }
                }
            }
        } finally {
            body = null;
            if (!reported && interpreter != null) {
                reported = true;
                contentLog.accept(
                    "instance=" + facts.id
                        + " observed="
                        + ordinal
                        + " explained="
                        + explained
                        + " gaps="
                        + contentGaps
                        + " otherGaps="
                        + otherGaps);
            }
        }
    }
}
