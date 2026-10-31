package club.heiqi.qz_architect.platform.forge;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 元信息沿原格式有界续读与续写；一个不可变实例版本贯穿宿主发布及后台保存。 */
final class SingleplayerBlueprintStore {

    private static final int MAGIC = 0x515A5350, CONFIG = 0x515a4346, TRACKING = 0x515a5452, ROWS_PER_STEP = 32;
    private static final Map<Path, SingleplayerBlueprintStore> OWNERS = new HashMap<>();
    private final Path file;
    private volatile boolean closed, replaced, uncertain;
    private Map<UUID, StoredState> storedStates = Collections.emptyMap();

    private enum StoredType {
        SURVIVAL,
        CREATIVE
    }

    private enum StoredPhase {
        ADJUSTING,
        FIXED
    }

    private enum StoredScan {
        NOT_REQUESTED,
        AWAITING_IMPLEMENTATION,
        STOPPED,
        RUNNING,
        COMPLETE,
        FAILED,
        STOPPING
    }

    /** 既有扫描字段按 ID 原样保留，不进入当前实例事实或业务裁决。 */
    private static final class StoredState {

        static final StoredState DEFAULT = new StoredState(
            StoredType.CREATIVE,
            StoredPhase.ADJUSTING,
            StoredScan.NOT_REQUESTED);
        final StoredType type;
        final StoredPhase phase;
        final StoredScan scan;

        StoredState(StoredType type, StoredPhase phase, StoredScan scan) {
            if ((phase == StoredPhase.ADJUSTING) != (scan == StoredScan.NOT_REQUESTED))
                throw new IllegalArgumentException("实例阶段与扫描记录矛盾");
            this.type = type;
            this.phase = phase;
            this.scan = scan;
        }
    }

    SingleplayerBlueprintStore(Path root) {
        file = root.toAbsolutePath()
            .normalize()
            .resolve("singleplayer-instances.dat");
        synchronized (OWNERS) {
            SingleplayerBlueprintStore previous = OWNERS.put(file, this);
            if (previous != null) previous.replaced = true;
        }
    }

    private void checkActive() throws IOException {
        if (uncertain) throw new IOException("实例保存结果未知，已停止后续存档操作");
        if (closed || replaced
            || Thread.currentThread()
                .isInterrupted())
            throw new IOException("单人实例会话已关闭或被替换");
    }

    private void requireOwner() throws IOException {
        checkActive();
        if (OWNERS.get(file) != this) throw new IOException("单人实例发布权已失效");
    }

    LoadSession beginLoad() throws IOException {
        checkActive();
        return new LoadSession();
    }

    SaveSession beginSave(InstanceSnapshot values) throws IOException {
        checkActive();
        return new SaveSession(java.util.Objects.requireNonNull(values));
    }

    final class LoadSession implements Closeable {

        private DataInputStream input;
        private InstanceSnapshot values = InstanceSnapshot.empty(), result;
        private Map<UUID, StoredState> states = new HashMap<>();
        private Iterator<InstanceFacts> configurations;
        private int phase, count, read, configured, tracked;
        private volatile boolean cancelled;
        private boolean ended;

        void cancel() {
            cancelled = true;
        }

        InstanceSnapshot result() {
            return result;
        }

        long completedRows() {
            return (long) read + configured + tracked;
        }

        long totalRows() {
            return result != null ? completedRows() : (long) count * 3;
        }

        private void check() throws IOException {
            checkActive();
            if (cancelled) throw new IOException("实例读取已取消");
        }

        /** null 表示未完成；调用方将续片排到工作者队尾，结束和异常均在同一工作者关闭。 */
        InstanceSnapshot advance(long deadline) throws IOException {
            if (result != null) return result;
            if (ended) throw new IOException("实例读取已关闭");
            try {
                check();
                int rows = 0;
                while (rows < ROWS_PER_STEP && System.nanoTime() < deadline) {
                    check();
                    if (phase == 0) {
                        if (!Files.exists(file)) return finish();
                        input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)));
                        if (input.readInt() != MAGIC || input.readInt() != 1) throw new IOException("单人实例文件格式无效");
                        count = input.readInt();
                        if (count < 0) throw new IOException("单人实例数量无效");
                        phase = 1;
                    } else if (phase == 1) {
                        if (read < count) {
                            readFact();
                            read++;
                            rows++;
                        } else {
                            int marker = input.read();
                            if (marker == -1) return finish();
                            if (marker != 0x51 || input.readUnsignedByte() != 0x5a
                                || input.readUnsignedByte() != 0x43
                                || input.readUnsignedByte() != 0x46) throw new IOException("单人实例配置尾段无效");
                            if (input.readInt() != count) throw new IOException("实例配置数量不一致");
                            configurations = values.iterator();
                            phase = 2;
                        }
                    } else if (phase == 2) {
                        if (configurations.hasNext()) {
                            InstanceFacts facts = configurations.next();
                            if (!uuid(input).equals(facts.id)) throw new IOException("实例配置身份不一致");
                            club.heiqi.qz_architect.core.construction.ConstructionConfig config = new club.heiqi.qz_architect.core.construction.ConstructionConfig(
                                SpatialTransform.Axis.valueOf(input.readUTF()),
                                input.readBoolean(),
                                input.readBoolean(),
                                input.readBoolean(),
                                input.readBoolean());
                            values = values.replace(
                                new InstanceFacts(
                                    facts.id,
                                    facts.owner,
                                    facts.content,
                                    facts.dimension,
                                    facts.sizeX,
                                    facts.sizeY,
                                    facts.sizeZ,
                                    facts.revision,
                                    facts.transform,
                                    facts.display,
                                    facts.opacity,
                                    facts.contentProblem,
                                    config));
                            configured++;
                            rows++;
                        } else {
                            int marker = input.read();
                            if (marker == -1) return finish();
                            if (marker != 0x51 || input.readUnsignedByte() != 0x5a
                                || input.readUnsignedByte() != 0x54
                                || input.readUnsignedByte() != 0x52
                                || input.readInt() != count) throw new IOException("实例追踪尾段无效");
                            configurations = values.iterator();
                            phase = 3;
                        }
                    } else if (configurations.hasNext()) {
                        InstanceFacts facts = configurations.next();
                        if (!uuid(input).equals(facts.id)) throw new IOException("实例追踪身份不一致");
                        values = values.replace(new InstanceFacts(facts.id, facts.owner, facts.content, facts.dimension,
                            facts.sizeX, facts.sizeY, facts.sizeZ, facts.revision, facts.transform, facts.display,
                            facts.opacity, facts.contentProblem, facts.construction.withTracking(
                                club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.valueOf(input.readUTF()))));
                        tracked++;
                        rows++;
                    } else {
                        if (input.read() != -1) throw new IOException("单人实例文件存在多余数据");
                        return finish();
                    }
                }
                return null;
            } catch (IllegalArgumentException error) {
                IOException failure = new IOException("单人实例事实损坏 row=" + read + " config=" + configured, error);
                discard(failure);
                throw failure;
            } catch (IOException | RuntimeException | Error error) {
                discard(error);
                throw error;
            }
        }

        private void readFact() throws IOException {
            UUID id = uuid(input), owner = uuid(input), contentId = uuid(input);
            byte[] hash = new byte[32];
            input.readFully(hash);
            int dimension = input.readInt();
            long sx = input.readLong(), sy = input.readLong(), sz = input.readLong(), revision = input.readLong();
            StoredState stored = new StoredState(
                StoredType.valueOf(input.readUTF()),
                StoredPhase.valueOf(input.readUTF()),
                StoredScan.valueOf(input.readUTF()));
            long x = input.readLong(), y = input.readLong(), z = input.readLong();
            int[] basis = { input.readInt(), input.readInt(), input.readInt() };
            InstanceFacts.Display display = InstanceFacts.Display.valueOf(input.readUTF());
            float opacity = input.readFloat();
            String problem = input.readBoolean() ? input.readUTF() : null;
            values = values.append(
                new InstanceFacts(
                    id,
                    owner,
                    new BlueprintIdentity(contentId, hash),
                    dimension,
                    sx,
                    sy,
                    sz,
                    revision,
                    SpatialTransform.restore(sx, sy, sz, x, y, z, basis),
                    display,
                    opacity,
                    problem));
            states.put(id, stored);
        }

        private InstanceSnapshot finish() throws IOException {
            check();
            synchronized (OWNERS) {
                requireOwner();
                storedStates = Collections.unmodifiableMap(states);
                result = values;
            }
            close();
            return result;
        }

        private void discard(Throwable error) {
            try {
                close();
            } catch (IOException cleanup) {
                error.addSuppressed(cleanup);
            }
        }

        @Override
        public void close() throws IOException {
            if (ended) return;
            ended = true;
            cancelled = true;
            try {
                if (input != null) input.close();
            } finally {
                input = null;
                configurations = null;
                values = InstanceSnapshot.empty();
                states = null;
            }
        }
    }

    final class SaveSession implements Closeable {

        private final InstanceSnapshot values;
        // 原记录状态已不可变，保存按当前实例过滤迭代，复用该视图而不复制整份兼容字段。
        private Map<UUID, StoredState> previous = storedStates;
        private Iterator<InstanceFacts> rows;
        private Path staged;
        private FileOutputStream bytes;
        private DataOutputStream output;
        private int phase, written, configured, tracked;
        private volatile boolean cancelled;
        private boolean ended, published, publicationAttempted, unknown;

        private SaveSession(InstanceSnapshot values) {
            this.values = values;
        }

        void cancel() {
            cancelled = true;
        }

        boolean published() {
            return published;
        }

        boolean unknown() {
            return unknown;
        }

        long completedRows() {
            return (long) written + configured + tracked;
        }

        long totalRows() {
            return (long) values.size() * 3;
        }

        private void check() throws IOException {
            checkActive();
            if (cancelled) throw new IOException("实例保存已取消");
        }

        /** 每片只写有界记录，发布成功先记录；后续收尾异常通过 published 保留确定事实。 */
        boolean advance(long deadline) throws IOException {
            if (published) return true;
            if (ended) throw new IOException("实例保存已关闭");
            try {
                check();
                int steps = 0;
                while (steps < ROWS_PER_STEP && System.nanoTime() < deadline) {
                    check();
                    if (phase == 0) {
                        Files.createDirectories(file.getParent());
                        staged = Files.createTempFile(file.getParent(), ".singleplayer-instances-", ".tmp");
                        bytes = new FileOutputStream(staged.toFile());
                        output = new DataOutputStream(new BufferedOutputStream(bytes));
                        output.writeInt(MAGIC);
                        output.writeInt(1);
                        output.writeInt(values.size());
                        rows = values.iterator();
                        phase = 1;
                    } else if (phase == 1) {
                        if (rows.hasNext()) {
                            writeFact(rows.next());
                            written++;
                            steps++;
                        } else {
                            output.writeInt(CONFIG);
                            output.writeInt(values.size());
                            rows = values.iterator();
                            phase = 2;
                        }
                    } else if (phase == 2) {
                        if (rows.hasNext()) {
                            InstanceFacts facts = rows.next();
                            uuid(output, facts.id);
                            output.writeUTF(facts.construction.axis.name());
                            output.writeBoolean(facts.construction.reverse);
                            output.writeBoolean(facts.construction.chunkSlices);
                            output.writeBoolean(facts.construction.force);
                            output.writeBoolean(facts.construction.retainConnections);
                            configured++;
                            steps++;
                        } else {
                            output.writeInt(TRACKING);
                            output.writeInt(values.size());
                            rows = values.iterator();
                            phase = 3;
                        }
                    } else if (phase == 3) {
                        if (rows.hasNext()) {
                            InstanceFacts facts = rows.next();
                            uuid(output, facts.id);
                            output.writeUTF(facts.construction.tracking.name());
                            tracked++;
                            steps++;
                        } else {
                            output.flush();
                            bytes.getFD()
                                .sync();
                            closeStreams();
                            phase = 4;
                        }
                    } else {
                        synchronized (OWNERS) {
                            requireOwner();
                            check();
                            publicationAttempted = true;
                            Files.move(
                                staged,
                                file,
                                StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING);
                            published = true;
                        }
                        close();
                        return true;
                    }
                }
                return false;
            } catch (IOException | RuntimeException | Error error) {
                if (publicationAttempted && !published) {
                    unknown = true;
                    uncertain = true;
                }
                try {
                    close();
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
        }

        private void writeFact(InstanceFacts facts) throws IOException {
            uuid(output, facts.id);
            uuid(output, facts.owner);
            uuid(output, facts.content.id);
            output.write(facts.content.hash());
            output.writeInt(facts.dimension);
            output.writeLong(facts.sizeX);
            output.writeLong(facts.sizeY);
            output.writeLong(facts.sizeZ);
            output.writeLong(facts.revision);
            StoredState stored = previous.getOrDefault(facts.id, StoredState.DEFAULT);
            output.writeUTF(stored.type.name());
            output.writeUTF(stored.phase.name());
            output.writeUTF(stored.scan.name());
            for (SpatialTransform.Axis axis : SpatialTransform.Axis.values())
                output.writeLong(facts.transform.anchor(axis));
            for (int axis : facts.transform.basis()) output.writeInt(axis);
            output.writeUTF(facts.display.name());
            output.writeFloat(facts.opacity);
            output.writeBoolean(facts.contentProblem != null);
            if (facts.contentProblem != null) output.writeUTF(facts.contentProblem);
        }

        private void closeStreams() throws IOException {
            try {
                if (output != null) output.close();
                else if (bytes != null) bytes.close();
            } finally {
                output = null;
                bytes = null;
            }
        }

        @Override
        public void close() throws IOException {
            if (ended) return;
            ended = true;
            cancelled = true;
            IOException failure = null;
            try {
                closeStreams();
            } catch (IOException error) {
                failure = error;
            }
            try {
                if (staged != null) Files.deleteIfExists(staged);
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            } finally {
                rows = null;
                previous = null;
            }
            if (failure != null) throw failure;
        }
    }

    void close() {
        synchronized (OWNERS) {
            closed = true;
            if (OWNERS.get(file) == this) OWNERS.remove(file);
        }
    }

    private static UUID uuid(DataInputStream input) throws IOException {
        return new UUID(input.readLong(), input.readLong());
    }

    private static void uuid(DataOutputStream output, UUID id) throws IOException {
        output.writeLong(id.getMostSignificantBits());
        output.writeLong(id.getLeastSignificantBits());
    }
}
