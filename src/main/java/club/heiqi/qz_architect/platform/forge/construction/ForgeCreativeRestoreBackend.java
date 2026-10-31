package club.heiqi.qz_architect.platform.forge.construction;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import club.heiqi.qz_architect.core.construction.ConstructionFailure;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import club.heiqi.qz_architect.core.construction.ConstructionSliceSpool;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Diagnostic;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Stage;
import club.heiqi.qz_architect.core.construction.ConstructionUnits;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.content.ContentComponent;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.ValueCodec;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/**
 * 后台顺序整理附件索引，正文按当前单元解码，后续阶段清单随方块流生成。
 * 局部错误记录并跳过；文件版本变化或清单 I/O 失败时结束作业。
 */
final class ForgeCreativeRestoreBackend implements CreativeRestoreJob.Backend {

    private static final int[] PHASES = { 0, 1, 3, 4, 2 };
    private static final Stage[] STAGES = { Stage.BLOCKS, Stage.TILE_ENTITIES, Stage.LIGHTING, Stage.NOTIFICATIONS,
        Stage.ENTITIES };
    private final InstanceFacts facts;
    private final BlueprintLibrary library;
    private final ForgeCreativeRestoreWorld world;
    private final ConstructionUnits units;
    private final ForgeSemanticRestore semantics = new ForgeSemanticRestore();
    private ForgeConstructionAttachments attachments;
    private ForgeConstructionAttachments.Unit unit;
    private String attachmentDiagnostic = "";
    private final List<Work> prepared = new ArrayList<>();
    private long preparedBytes;
    private final ForgeMetadataStorage metadataStorage = new ForgeMetadataStorage();
    private final int height;
    private final ConstructionSliceSpool[] spools = new ConstructionSliceSpool[6];
    private final Path[] paths = new Path[6], indexes = new Path[6];
    private Path card, directory;
    private BasicFileAttributes version;
    private BodyReader reader;
    private volatile boolean cancelled;
    private volatile long errors, total;
    private volatile Diagnostic firstProblem;
    private long chunkNotReady;
    private volatile Stage currentStage = Stage.PREPARING;
    private int stage, outstanding;
    private boolean blocksEnded;
    private long entityOrdinal, lightX, lightZ, minLightX, minLightZ, maxLightX, maxLightZ;
    private long[] deferred;
    private CellRead reading;
    private UnitProjection projection;
    // prepared 由当前 preparing 槽持有；发布后 Work 转由对应批次的 Completion 持有。
    private boolean lightsEnded;

    ForgeCreativeRestoreBackend(InstanceFacts facts, BlueprintLibrary library, ForgeCreativeRestoreWorld world) {
        this.facts = facts;
        this.library = library;
        this.world = world;
        height = world.height();
        units = new ConstructionUnits(facts);
    }

    private void check() {
        if (cancelled) throw new java.util.concurrent.CancellationException("创造恢复已取消");
    }

    @Override
    public void cancel() {
        cancelled = true;
    }

    @Override
    public Stage stage() {
        return currentStage;
    }

    @Override
    public String diagnostics() {
        return attachmentDiagnostic;
    }

    @Override
    public long total() {
        return total;
    }

    @Override
    public long errors() {
        return errors;
    }

    @Override
    public Diagnostic firstProblem() {
        return firstProblem;
    }

    @Override
    public synchronized void problem(Throwable error) {
        errors = Math.incrementExact(errors);
        if (firstProblem == null) firstProblem = Diagnostic.exception(Diagnostic.Kind.ITEM, "", error);
        Throwable cause = error instanceof ForgeConstructionChunks.ChunkNotReadyException ? error : error.getCause();
        // 区块就绪缺口按类型汇总；伴随资源清理异常时记录完整堆栈。
        if (cause instanceof ForgeConstructionChunks.ChunkNotReadyException && error.getSuppressed().length == 0
            && cause.getSuppressed().length == 0) {
            chunkNotReady = Math.incrementExact(chunkNotReady);
            if (chunkNotReady == 1) ServerRuntime.LOG.warn(
                "创造复原动作区块尚未就绪 instance=" + facts.id
                    + "；同类日志按作业汇总，保留错误计数；首次动作："
                    + error.getMessage()
                    + "；"
                    + cause.getMessage());
            return;
        }
        // 前瞻时后台 stage 可能领先宿主；动作错误自身已携带真实 phase 与坐标。
        if (errors <= 32) ServerRuntime.LOG.error("创造复原项目缺口或异常 instance=" + facts.id + " errors=" + errors, error);
    }

    @Override
    public long prepare(long available) throws IOException {
        check();
        card = library.file(facts.content.id);
        version = Files.readAttributes(card, BasicFileAttributes.class);
        PngCardReader png = PngCardReader.openStreaming(card, () -> !cancelled);
        try {
            if (!facts.content.equals(png.identity())) throw new IOException("创造恢复蓝图身份冲突");
            reader = new BodyReader(png);
        } catch (IOException | RuntimeException error) {
            try {
                png.close();
            } catch (IOException close) {
                error.addSuppressed(close);
            }
            throw error;
        }
        if (reader.sizeX() != facts.sizeX || reader.sizeY() != facts.sizeY || reader.sizeZ() != facts.sizeZ)
            throw new IOException("实例与来源尺寸不符");
        long[] a = facts.transform.cell(0, 0, 0),
            b = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
        minLightX = Math.floorDiv(Math.min(a[0], b[0]), 16);
        maxLightX = Math.floorDiv(Math.max(a[0], b[0]), 16);
        minLightZ = Math.floorDiv(Math.min(a[2], b[2]), 16);
        maxLightZ = Math.floorDiv(Math.max(a[2], b[2]), 16);
        lightX = minLightX;
        lightZ = minLightZ;
        unchanged();
        return 0;
    }

    private void unchanged() throws IOException {
        check();
        BasicFileAttributes now = Files.readAttributes(card, BasicFileAttributes.class);
        if (!now.isRegularFile() || now.size() != version.size()
            || !now.lastModifiedTime()
                .equals(version.lastModifiedTime())
            || !Objects.equals(now.fileKey(), version.fileKey())) throw new IOException("恢复期间蓝图来源已变化");
    }

    private int[] position(long x, long y, long z) throws IOException {
        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000 || y < 0 || y >= height)
            throw new IOException("创造恢复坐标超出世界范围：" + x + "," + y + "," + z);
        return new int[] { Math.toIntExact(x), Math.toIntExact(y), Math.toIntExact(z) };
    }

    private void ensureDirectory() throws IOException {
        if (directory == null) directory = Files.createTempDirectory("qz-creative-");
    }

    private static final class NeedsBytes extends IOException {

        final long minimum;

        NeedsBytes(long minimum) {
            this.minimum = minimum;
        }
    }

    /** 独立2MiB引用缓存，只跨当前16³单元复用；不保留正文或解释结果。 */
    private final class UnitProjection {

        private static final long LIMIT = 2L * 1024 * 1024;
        private final long[] low = new long[3], high = new long[3];
        private final int ny, nz;
        private final RecordRef[] leaves = new RecordRef[4096];
        private final java.util.Set<RecordRef> roots = new java.util.HashSet<>();
        private long bytes = 512L + 4096L * 8;

        UnitProjection(ConstructionUnits.Unit bounds) {
            long[] a = facts.transform.inverseCell(bounds.low[0], bounds.low[1], bounds.low[2]);
            long[] b = facts.transform.inverseCell(bounds.high[0], bounds.high[1], bounds.high[2]);
            for (int axis = 0; axis < 3; axis++) {
                low[axis] = Math.min(a[axis], b[axis]);
                high[axis] = Math.max(a[axis], b[axis]);
                if (high[axis] - low[axis] >= 16) throw new IllegalStateException("建造单元投影超过16格");
            }
            ny = Math.toIntExact(high[1] - low[1] + 1);
            nz = Math.toIntExact(high[2] - low[2] + 1);
        }

        boolean contains(ContentComponent part) {
            return part.x >= low[0] && part.x <= high[0]
                && part.y >= low[1]
                && part.y <= high[1]
                && part.z >= low[2]
                && part.z <= high[2];
        }

        private int key(long x, long y, long z) {
            return Math.toIntExact(((x - low[0]) * ny + y - low[1]) * nz + z - low[2]);
        }

        boolean completed(RecordRef root) {
            return roots.contains(root);
        }

        RecordRef at(long[] local) throws IOException {
            RecordRef ref = leaves[key(local[0], local[1], local[2])];
            if (ref == null) throw new IOException("组合未声明当前格位");
            return ref;
        }

        private void charge(long more) throws CreativeRestoreJob.CapabilityGap {
            if (more > LIMIT - bytes) throw new CreativeRestoreJob.CapabilityGap("当前单元组成引用超过有界缓存工作集");
            bytes += more;
        }

        void accept(ContentComponent part, ContentRecord record) throws IOException {
            if (ContentRecord.COMPOSITE.equals(record.ref.partition)) return;
            int key = key(part.x, part.y, part.z);
            RecordRef previous = leaves[key];
            if (previous != null) {
                if (!previous.equals(record.ref)) throw new IOException("当前单元组成格位重复");
                return;
            }
            charge(128L + 2L * record.ref.partition.length());
            leaves[key] = record.ref;
        }

        void completedRoot(RecordRef root) throws CreativeRestoreJob.CapabilityGap {
            if (!roots.contains(root)) {
                charge(128L + 2L * root.partition.length());
                roots.add(root);
            }
        }

        void close() {
            java.util.Arrays.fill(leaves, null);
            roots.clear();
        }
    }

    private void clearProjection() {
        if (projection != null) {
            projection.close();
            projection = null;
        }
    }

    private void clearReading() {
        if (reading != null) {
            reading.close();
            reading = null;
        }
    }

    private final class CellRead implements AutoCloseable {

        final int[] worldPosition;
        final long[] local;
        final club.heiqi.qz_architect.core.content.RecordRef ref;
        ContentRecord content;
        ContentSemantics.Cursor selector;
        boolean leafResolved;
        final java.util.BitSet projectedCells = new java.util.BitSet(4096);
        final ForgeCreativeRestoreContent.Attachments parts = new ForgeCreativeRestoreContent.Attachments();

        CellRead(long[] point) throws IOException {
            worldPosition = position(point[0], point[1], point[2]);
            local = facts.transform.inverseCell(point[0], point[1], point[2]);
            final club.heiqi.qz_architect.core.content.RecordRef[] found = { null };
            reader.readCellRefs(
                local[0],
                local[1],
                local[2],
                local[0],
                local[1],
                local[2],
                (x, y, z, value) -> found[0] = value);
            ref = found[0];
        }

        @Override
        public void close() {
            if (selector != null) {
                selector.close();
                selector = null;
            }
            content = null;
        }
    }

    /** 正文、附件和编码工作区均在解码前准入，缺额度只保留引用与元数据游标。 */
    private Work cell(long[] point, long deadline, long workspaceLimit) throws IOException {
        if (reading == null) reading = new CellRead(point);
        long annex = unit.memoryBytes(point, deadline);
        if (annex < 0) {
            currentStage = Stage.INDEXING_ATTACHMENTS;
            return null;
        }
        RecordRef input = reading.leafResolved ? reading.content.ref
            : projection != null && projection.completed(reading.ref) ? projection.at(reading.local) : reading.ref;
        long overhead = Math.addExact(4096, Math.multiplyExact(2, annex));
        long minimum = Math.addExact(overhead, Math.multiplyExact(2, reader.recordMemoryBytes(input)));
        if (minimum > workspaceLimit) throw new NeedsBytes(minimum);
        if (reading.content == null) reading.content = reader.recordForBudget(input);
        if (projection != null && projection.completed(reading.ref)) reading.leafResolved = true;
        if (ContentRecord.COMPOSITE.equals(reading.ref.partition) && !reading.leafResolved) {
            if (projection == null) projection = new UnitProjection(unit.bounds);
            if (!projection.completed(reading.ref)) {
                if (reading.selector == null) reading.selector = ContentSemantics.snapshot()
                    .components(reader, reading.content, projection::contains);
                boolean complete = reading.selector
                    .advance(deadline, 512, (workspaceLimit - overhead) / 2, (part, record) -> {
                        if (!ContentRecord.COMPOSITE.equals(record.ref.partition)) {
                            int key = projection.key(part.x, part.y, part.z);
                            if (reading.projectedCells.get(key)) throw new IOException("组合重复组成格位");
                            reading.projectedCells.set(key);
                        }
                        projection.accept(part, record);
                    });
                long required = Math.addExact(
                    overhead,
                    Math.multiplyExact(2, Math.max(reading.selector.minimumBytes(), reading.selector.retainedBytes())));
                if (required > workspaceLimit) throw new NeedsBytes(required);
                if (!complete) return null;
                reading.selector.close();
                reading.selector = null;
                projection.completedRoot(reading.ref);
            }
            RecordRef leaf = projection.at(reading.local);
            reading.content = null;
            minimum = Math.addExact(overhead, Math.multiplyExact(2, reader.recordMemoryBytes(leaf)));
            if (minimum > workspaceLimit) throw new NeedsBytes(minimum);
            reading.content = reader.record(leaf);
            reading.leafResolved = true;
        }
        if (!unit.read(point, reading.parts, deadline)) {
            currentStage = Stage.INDEXING_ATTACHMENTS;
            return null;
        }
        CellRead result = reading;
        reading = null;
        int[] p = result.worldPosition;
        long[] local = result.local;
        ForgeCreativeRestoreContent.Cell cell = ForgeCreativeRestoreContent
            .cell(reader, local[0], local[1], local[2], result.content, result.parts);
        // 正式内容及来源上下文随共同解释结果传递；宿主只验证最终安装身份。
        cell = semantics
            .transform(reader, local[0], local[1], local[2], result.content, cell, facts.transform, workspaceLimit);
        Block block;
        try {
            block = ForgeCreativeRestoreWorld.block(cell.identity);
            metadataStorage.require(cell.identity, cell.metadata);
        } catch (IOException gap) {
            throw new CreativeRestoreJob.CapabilityGap("目标宿主无法安装内容：" + cell.identity, gap);
        }
        if (cell.tag != null) {
            if (!block.hasTileEntity(cell.metadata))
                throw new CreativeRestoreJob.CapabilityGap("目标方块没有来源TE所需能力：" + cell.identity);
            if (!cell.tag.hasKey("id", 8)) throw new IOException("原始TE缺少类型");
            cell.tag.setInteger("x", p[0]);
            cell.tag.setInteger("y", p[1]);
            cell.tag.setInteger("z", p[2]);
        }
        // 附件能力与主体独立反馈，首条契约及计数有界保留，不能把未恢复的扩展当作完整成功。
        String attachmentProblem = result.parts.problem();
        if (attachmentProblem != null) problem(new CreativeRestoreJob.CapabilityGap(
            attachmentProblem + " 蓝图格位=" + local[0] + "," + local[1] + "," + local[2]
                + " 世界格位=" + p[0] + "," + p[1] + "," + p[2]));
        return new Work(0, p[0], p[1], p[2], cell.identity, cell.metadata, cell.tag, cell.tag != null);
    }

    private Work entity(ContentRecord record) throws IOException {
        check();
        NBTTagCompound tag = ForgeCreativeRestoreContent.entity(record, facts.transform);
        tag.setInteger("Dimension", facts.dimension);
        if (tag.hasKey("Riding") || tag.hasKey("Leash"))
            throw new CreativeRestoreJob.CapabilityGap("实体关系来源尚无完整恢复能力：" + record.ref);
        // 共同语义入口已经完成位置、姿态及锚点变换；这里只验证宿主最终输出，不再次解释或变换。
        NBTTagList position = tag.getTagList("Pos", 6);
        if (position.tagCount() != 3) throw new IOException("实体目标Pos缺失");
        double[] target = { position.func_150309_d(0), position.func_150309_d(1), position.func_150309_d(2) };
        if (!Double.isFinite(target[0]) || !Double.isFinite(target[1])
            || !Double.isFinite(target[2])
            || target[0] < -30000000
            || target[0] >= 30000000
            || target[2] < -30000000
            || target[2] >= 30000000
            || target[1] < 0
            || target[1] >= height) throw new IOException("实体恢复坐标越界");
        return new Work(
            2,
            (int) Math.floor(target[0]),
            (int) Math.floor(target[1]),
            (int) Math.floor(target[2]),
            "",
            0,
            tag,
            true);
    }

    private static long charge(long length) {
        return Math.addExact(1024, Math.multiplyExact(length, 12));
    }

    private final class Work {

        final int phase, x, y, z, metadata;
        final String identity;
        final NBTTagCompound tag;
        final boolean tile;
        boolean applied;

        Work(int phase, int x, int y, int z, String identity, int metadata, NBTTagCompound tag, boolean tile) {
            this.phase = phase;
            this.x = x;
            this.y = y;
            this.z = z;
            this.identity = identity;
            this.metadata = metadata;
            this.tag = tag;
            this.tile = tile;
        }

        byte[] encode() throws IOException {
            byte[] nbt = tag == null ? null : NbtSnapshot.encode(tag);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeInt(x);
            data.writeInt(y);
            data.writeInt(z);
            data.writeUTF(identity);
            data.writeInt(metadata);
            data.writeBoolean(tile);
            data.writeInt(nbt == null ? 0 : nbt.length);
            if (nbt != null) data.write(nbt);
            data.flush();
            byte[] payload = bytes.toByteArray();
            if (payload.length > ValueCodec.MAX_BYTES) throw new IOException("单条创造恢复资料超过片段上限");
            return payload;
        }

        CreativeRestoreJob.Operation operation() {
            return new CreativeRestoreJob.Operation() {

                private boolean validated;

                @Override
                public boolean prepare(long deadline) throws IOException {
                    if (validated) return world.prepare(phase, x, y, z, deadline);
                    try {
                        // 该边界只验证工厂与来源，不执行正式写入。
                        if (phase == 0) {
                            if (tag != null) world.apply(6, x, y, z, identity, metadata, tag);
                            else if (ForgeCreativeRestoreWorld.block(identity)
                                .hasTileEntity(metadata)) world.apply(6, x, y, z, identity, metadata, null);
                        } else if (phase == 2) preflightEntity(tag.getString("id"));
                    } catch (IOException error) {
                        throw new CreativeRestoreJob.CapabilityGap(
                            "恢复能力缺口 phase=" + phase + " block=" + identity + " @ " + x + "," + y + "," + z,
                            error);
                    }
                    validated = true;
                    return world.prepare(phase, x, y, z, deadline);
                }

                @Override
                public void apply() throws IOException {
                    try {
                        world.apply(
                            phase,
                            x,
                            y,
                            z,
                            identity,
                            metadata,
                            tag != null ? tag : tile ? new NBTTagCompound() : null);
                        applied = true;
                    } catch (ConstructionFailure failure) {
                        throw failure;
                    } catch (IOException | RuntimeException error) {
                        throw new IOException(
                            "恢复动作结果未知 phase=" + phase + " block=" + identity + " @ " + x + "," + y + "," + z,
                            error);
                    }
                }

                @Override
                public int phase() {
                    return phase;
                }
            };
        }
    }

    private void preflightEntity(String identity) throws IOException {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("id", identity);
        world.apply(6, 0, 0, 0, "entity", 0, tag);
    }

    private void append(int phase, byte[] payload) throws IOException {
        ensureDirectory();
        if (spools[phase] == null) {
            paths[phase] = directory.resolve(phase + ".work");
            indexes[phase] = directory.resolve(phase + ".heads");
            // 来源已按建造顺序读取，后续阶段使用单链清单和固定规模索引。
            spools[phase] = new ConstructionSliceSpool(
                paths[phase],
                indexes[phase],
                1,
                ValueCodec.MAX_BYTES,
                this::check);
        }
        spools[phase].append(0, payload);
        total = Math.incrementExact(total);
    }

    private Work decode(int phase, byte[] payload) throws IOException {
        DataInputStream data = new DataInputStream(new ByteArrayInputStream(payload));
        int x = data.readInt(), y = data.readInt(), z = data.readInt();
        String identity = data.readUTF();
        int metadata = data.readInt();
        boolean tile = data.readBoolean();
        int length = data.readInt();
        if (length < 0 || length > data.available()) throw new IOException("恢复NBT长度非法");
        NBTTagCompound tag = null;
        if (length != 0) {
            byte[] nbt = new byte[length];
            data.readFully(nbt);
            tag = NbtSnapshot.decode(nbt);
        }
        if (data.available() != 0) throw new IOException("恢复清单有尾随字段");
        return new Work(phase, x, y, z, identity, metadata, tag, tile);
    }

    private CreativeRestoreJob.Operation rejected(int phase, String message) {
        return new CreativeRestoreJob.Operation() {

            @Override
            public boolean prepare(long deadline) throws IOException {
                throw new CreativeRestoreJob.CapabilityGap(message);
            }

            @Override
            public void apply() {}

            @Override
            public int phase() {
                return phase;
            }
        };
    }

    /** 后台串行拥有每批游标；宿主 flush 后重新提交任务，才读取 Work.applied。 */
    private final class BatchCompletion implements CreativeRestoreJob.Completion {

        private final List<Work> work;
        private int cursor;
        private boolean done;

        BatchCompletion(List<Work> work) {
            this.work = work;
            outstanding++;
        }

        @Override
        public boolean complete(long workNanos) throws IOException {
            if (done) return true;
            long deadline = System.nanoTime() + workNanos;
            boolean attempted = false;
            while (cursor < work.size() && (!attempted || System.nanoTime() < deadline)) {
                attempted = true;
                check();
                Work item = work.get(cursor);
                if (item.phase == 0 && item.applied) {
                    if (item.tile) append(1, item.encode());
                    byte[] location = new Work(4, item.x, item.y, item.z, item.identity, item.metadata, null, item.tile)
                        .encode();
                    append(4, location);
                }
                work.set(cursor++, null);
            }
            if (cursor < work.size()) return false;
            work.clear();
            done = true;
            outstanding--;
            return true;
        }
    }

    private CreativeRestoreJob.Next empty(long minimum, boolean exhausted, boolean blockedOnAck) {
        return new CreativeRestoreJob.Next(
            java.util.Collections.emptyList(),
            minimum,
            exhausted,
            0,
            blockedOnAck,
            null);
    }

    private CreativeRestoreJob.Next publish(List<CreativeRestoreJob.Operation> operations, List<Work> work,
        long occupied) {
        return new CreativeRestoreJob.Next(operations, 512, false, occupied, false, new BatchCompletion(work));
    }

    @Override
    public CreativeRestoreJob.Next next(long available, long limit, long workNanos) throws IOException {
        // 后台从实际执行时起算调用方本次响应预算的时长。
        long deadline = System.nanoTime() + workNanos;
        unchanged();
        if (attachments == null) {
            ensureDirectory();
            attachments = new ForgeConstructionAttachments(facts, reader, directory, this::check);
        }
        List<CreativeRestoreJob.Operation> operations = new ArrayList<>();
        List<Work> batchWork = new ArrayList<>();
        long occupied = 0, minimum = 512;
        boolean attempted = false;
        if (stage == 0) {
            CreativeRestoreJob.Next next = nextUnit(available, limit, deadline);
            if (next != null) return next;
            attempted = true;
        }
        while (stage < PHASES.length && occupied < available && (!attempted || System.nanoTime() < deadline)) {
            attempted = true;
            check();
            int phase = PHASES[stage];
            Work work;
            byte[] payload;
            long workCharge;
            if (phase == 3) {
                if (lightsEnded) {
                    if (!operations.isEmpty()) break;
                    if (outstanding != 0) return empty(512, false, true);
                    stage++;
                    continue;
                }
                work = new Work(3, Math.toIntExact(lightX * 16), 0, Math.toIntExact(lightZ * 16), "", 0, null, false);
                payload = work.encode();
                if (charge(payload.length) > limit) {
                    if (available - occupied < 512) {
                        minimum = 512;
                        break;
                    }
                    operations.add(rejected(phase, "光照动作超过当前快照额度 @ " + lightX + "," + lightZ));
                    occupied += 512;
                    advanceLight();
                    continue;
                }
                if (charge(payload.length) > available - occupied) {
                    minimum = charge(payload.length);
                    break;
                }
                advanceLight();
                workCharge = charge(payload.length);
            } else if (phase == 2) {
                if (entityOrdinal == reader.entityCount()) {
                    if (!operations.isEmpty()) break;
                    if (outstanding != 0) return empty(512, false, true);
                    stage++;
                    continue;
                }
                long admission = Math.addExact(
                    4096,
                    Math.multiplyExact(2, reader.recordMemoryBytes(reader.entityReference(entityOrdinal))));
                if (admission > limit) {
                    problem(new CreativeRestoreJob.CapabilityGap("单条实体工作集超过快照额度 ordinal=" + entityOrdinal));
                    entityOrdinal++;
                    continue;
                }
                if (admission > available - occupied) {
                    minimum = admission;
                    break;
                }
                try {
                    work = entity(reader.entity(entityOrdinal));
                    payload = work.encode();
                } catch (CreativeRestoreJob.CapabilityGap gap) {
                    problem(gap);
                    entityOrdinal++;
                    continue;
                } catch (IOException | RuntimeException error) {
                    check();
                    throw new IOException("实体来源准备失败 ordinal=" + entityOrdinal, error);
                }
                long charged = charge(payload.length);
                if (charged > limit) throw new IOException("实体编码超出解码前声明的工作集 ordinal=" + entityOrdinal);
                if (charged > available - occupied) throw new IOException("实体编码结果超过解码前预留");
                entityOrdinal++;
                total = Math.incrementExact(total);
                workCharge = charged;
            } else {
                ConstructionSliceSpool spool = spools[phase];
                int length = spool == null ? -1 : spool.nextLength();
                if (length < 0) {
                    if (!operations.isEmpty()) break;
                    if (outstanding != 0) return empty(512, false, true);
                    if (spool != null) spool.close();
                    stage++;
                    continue;
                }
                if (charge(length) > limit) {
                    if (available - occupied < 512) {
                        minimum = 512;
                        break;
                    }
                    spool.read();
                    operations.add(rejected(phase, "后续动作超过当前快照额度 phase=" + phase));
                    occupied += 512;
                    continue;
                }
                if (charge(length) > available - occupied) {
                    minimum = charge(length);
                    break;
                }
                work = decode(phase, spool.read());
                workCharge = charge(length);
            }
            // 同批跨单元时由 Operation.prepare 按截止时间先刷新旧单元；不缓存未计费的下一单元动作。
            operations.add(work.operation());
            batchWork.add(work);
            occupied += workCharge;
        }
        unchanged();
        currentStage = stage < STAGES.length ? STAGES[stage] : Stage.CLOSING;
        return operations.isEmpty() ? empty(minimum, stage == PHASES.length, false)
            : publish(operations, batchWork, occupied);
    }

    private void advanceLight() {
        if (lightZ < maxLightZ) lightZ++;
        else {
            lightZ = minLightZ;
            if (lightX < maxLightX) lightX++;
            else lightsEnded = true;
        }
        total = Math.incrementExact(total);
    }

    /** 方块阶段独占当前单元与解码工作区；返回 null 表示全部单元已确认，可继续后续阶段。 */
    private CreativeRestoreJob.Next nextUnit(long available, long limit, long deadline) throws IOException {
        long minimum = 512;
        boolean attempted = false;
        while (available > 0 && (!attempted || System.nanoTime() < deadline)) {
            attempted = true;
            check();
            if (unit == null) {
                ConstructionUnits.Unit bounds = blocksEnded ? null : units.next();
                if (bounds == null) {
                    blocksEnded = true;
                    if (!prepared.isEmpty()) return publishUnit();
                    if (outstanding != 0) return empty(512, false, true);
                    for (ConstructionSliceSpool spool : spools) if (spool != null) spool.seal(true);
                    stage++;
                    return null;
                }
                unit = attachments.open(bounds);
            }
            long[] point = deferred == null ? unit.bounds.next() : deferred;
            deferred = null;
            if (point == null) {
                try {
                    unit.close();
                } finally {
                    unit = null;
                    clearProjection();
                }
                if (!prepared.isEmpty()) return publishUnit();
                continue;
            }
            Work work;
            byte[] payload;
            try {
                work = cell(point, deadline, available - preparedBytes);
                if (work == null) {
                    deferred = point;
                    break;
                }
                payload = work.encode();
            } catch (NeedsBytes needed) {
                clearReading();
                unit.restartRead();
                deferred = point;
                if (needed.minimum > limit) {
                    clearReading();
                    deferred = null;
                    problem(new CreativeRestoreJob.CapabilityGap("单格恢复工作集超过当前快照额度，需要=" + needed.minimum));
                    continue;
                }
                if (!prepared.isEmpty()) return publishUnit();
                minimum = needed.minimum;
                break;
            } catch (CreativeRestoreJob.CapabilityGap gap) {
                clearReading();
                unit.restartRead();
                problem(gap);
                continue;
            } catch (IOException | RuntimeException error) {
                clearReading();
                check();
                throw new IOException("来源格位准备失败 @ " + point[0] + "," + point[1] + "," + point[2], error);
            }
            long charged = charge(payload.length);
            if (charged > available - preparedBytes)
                throw new IOException("恢复编码结果超过解码前预留，需要=" + charged + " 剩余=" + (available - preparedBytes));
            prepared.add(work);
            preparedBytes += charged;
            total = Math.incrementExact(total);
        }
        unchanged();
        currentStage = Stage.BLOCKS;
        return empty(minimum, false, false);
    }

    /** 完整单元或已达额度的部分交接宿主，当前解码工作区由后台继续独占。 */
    private CreativeRestoreJob.Next publishUnit() throws IOException {
        unchanged();
        List<CreativeRestoreJob.Operation> result = new ArrayList<>(prepared.size());
        List<Work> work = new ArrayList<>(prepared);
        for (Work item : work) result.add(item.operation());
        long bytes = preparedBytes;
        prepared.clear();
        preparedBytes = 0;
        currentStage = Stage.BLOCKS;
        return publish(result, work, bytes);
    }

    private synchronized void summarizeChunkNotReady() {
        if (chunkNotReady == 0) return;
        ServerRuntime.LOG
            .warn("创造复原动作区块未就绪汇总 instance=" + facts.id + " count=" + chunkNotReady + " totalErrors=" + errors);
        chunkNotReady = 0;
    }

    @Override
    public void close() throws IOException {
        summarizeChunkNotReady();
        clearReading();
        clearProjection();
        prepared.clear();
        preparedBytes = 0;
        IOException failure = null;
        if (unit != null) try {
            unit.close();
        } catch (IOException error) {
            failure = error;
        } finally {
            unit = null;
        }
        for (int i = 0; i < spools.length; i++) if (spools[i] != null) try {
            spools[i].close();
        } catch (IOException error) {
            failure = merge(failure, error);
        } finally {
            spools[i] = null;
        }
        if (attachments != null) try {
            attachments.close();
        } catch (IOException error) {
            failure = merge(failure, error);
        } finally {
            attachmentDiagnostic = attachments.diagnostic();
            attachments = null;
        }
        if (reader != null) try {
            reader.close();
        } catch (IOException error) {
            failure = merge(failure, error);
        } finally {
            reader = null;
        }
        for (Path path : paths) if (path != null) try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            failure = merge(failure, error);
        }
        for (Path path : indexes) if (path != null) try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            failure = merge(failure, error);
        }
        if (directory != null) try {
            Files.deleteIfExists(directory);
        } catch (IOException error) {
            failure = merge(failure, error);
        }
        if (failure != null) throw failure;
    }

    private static IOException merge(IOException first, IOException next) {
        if (first == null) return next;
        first.addSuppressed(next);
        return first;
    }
}
