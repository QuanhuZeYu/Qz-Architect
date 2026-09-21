package club.heiqi.qz_architect.integration.minecraft;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.server.RollbackNotice;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/**
 * <b>作业结果告知</b>的世界存档级存储（Q17 泛化后与 {@link RollbackNotice} 同名的唯一读写链）。
 *
 * <p><b>为什么是独立文件而不是 {@code WorldSavedData}</b>：独立文件在写入当刻即落盘，不依赖随后是否
 * 真的走到世界保存（{@code MinecraftServer.stopServer} 里的 {@code saveAllWorlds} 可能因异常、
 * {@code deleteWorldAndStopServer} 等路径被跳过），也不依赖 {@code MapStorage} 的装载、脏标记与存档
 * 格式。代价是多一份自有文件——这是本仓可接受的取舍。</p>
 *
 * <p>已核实的顺序（mc 1.7.10 {@code MinecraftServer}）：{@code handleServerStopping()}（run() 的
 * try 段末尾）<b>早于</b> {@code stopServer()}（finally）里的 {@code saveAllWorlds()}。也就是说停机
 * 回滚发生在世界保存<b>之前</b>，回滚结果会被随后那次保存写盘——留痕里说「已回滚」与磁盘结果一致。</p>
 *
 * <p>路径：{@code <worldDirectory>/qz_architect/rollback-notices.nbt}。目录取自作业所在世界的
 * {@code ISaveHandler#getWorldDirectory()}：1.7.10 里所有维度共用同一个 saveHandler，因此作业发生在
 * 哪个维度、玩家登录时从哪个维度读，都是同一份文件。</p>
 *
 * <p>读取失败按「没有告知」处理并记 WARN——通知是尽力而为的补充信息，不能因为它的存储损坏而挡住
 * 玩家登录。当前格式单一：每条必须显式带 kind / operation / phase，缺必需字段或 kind 未知码一律跳过该条，
 * <b>不做旧 {@code incomplete} 布尔的兼容读</b>。</p>
 */
public final class RollbackNoticeStore {

    private static final String DIRECTORY_NAME = "qz_architect";
    private static final String FILE_NAME = "rollback-notices.nbt";
    private static final String TAG_NOTICES = "notices";
    private static final String TAG_PLAYER = "player";
    private static final String TAG_DIMENSION = "dimension";
    private static final String TAG_MIN_X = "minX";
    private static final String TAG_MIN_Y = "minY";
    private static final String TAG_MIN_Z = "minZ";
    private static final String TAG_MAX_X = "maxX";
    private static final String TAG_MAX_Y = "maxY";
    private static final String TAG_MAX_Z = "maxZ";
    private static final String TAG_RESTORED = "restored";
    /** 世界处置结论的显式码；缺它就是旧载体，跳过而不是猜。 */
    private static final String TAG_KIND = "kind";
    private static final String TAG_OPERATION = "operation";
    private static final String TAG_PHASE = "phase";
    private static final String TAG_STORAGE_FAILURE = "storageFailure";
    private static final String TAG_TIME = "time";

    private RollbackNoticeStore() {}

    /** @return 当前留痕（不可变）；无文件或读取失败时为空列表 */
    public static List<RollbackNotice> read(File worldDirectory) {
        Path file = fileOf(worldDirectory);
        if (file == null) {
            QzArchitect.LOG.warn("Blueprint rollback notices have no world directory to read from");
            return Collections.emptyList();
        }
        if (!Files.isRegularFile(file)) {
            return Collections.emptyList();
        }
        try {
            NBTTagCompound root = CompressedStreamTools.read(file.toFile());
            return decode(root);
        } catch (IOException | RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Could not read blueprint rollback notices from " + file, failure);
            quarantine(file);
            return Collections.emptyList();
        }
    }

    /**
     * 把读不动的留痕文件改名隔离。
     *
     * <p>与配置层的坏 YAML 恢复链同风格：既然已经降级为「无留痕」，就不能让损坏文件留在原位——
     * 否则每次登录都会重读同一个坏文件、刷同一条 WARN，而它永远不会被修复。</p>
     */
    private static void quarantine(Path file) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        try {
            Files.move(
                file,
                file.resolveSibling(FILE_NAME + ".broken-" + stamp),
                StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Could not quarantine the unreadable rollback notice file " + file, failure);
        }
    }

    /**
     * 追加一条留痕。
     *
     * @return 是否写盘成功
     */
    public static boolean append(File worldDirectory, RollbackNotice notice) {
        List<RollbackNotice> notices = new ArrayList<RollbackNotice>(read(worldDirectory));
        notices.add(notice);
        return write(worldDirectory, notices);
    }

    /**
     * 取走该玩家名下的全部留痕（并从存储中移除）。
     *
     * @return 该玩家的留痕；无则空列表
     */
    public static List<RollbackNotice> drainFor(File worldDirectory, String playerName) {
        List<RollbackNotice> notices = new ArrayList<RollbackNotice>(read(worldDirectory));
        if (notices.isEmpty()) {
            return Collections.emptyList();
        }
        List<RollbackNotice> matched = new ArrayList<RollbackNotice>();
        List<RollbackNotice> remaining = new ArrayList<RollbackNotice>(notices.size());
        for (RollbackNotice notice : notices) {
            if (notice.getPlayerName().equalsIgnoreCase(playerName)) {
                matched.add(notice);
            } else {
                remaining.add(notice);
            }
        }
        if (matched.isEmpty()) {
            return Collections.emptyList();
        }
        // 先摘除再告知：告知只是入队一条聊天消息、几乎不可能失败，而「已经看过却每次登录再报一次」
        // 会变成噪音。代价有二，都如实认下：① 摘除之后告知若失败，这次播报就丢了（at-most-once）；
        // ② 摘除本身若写盘失败（只记 WARN），留痕仍在盘上，下次登录会再播报一次。
        if (remaining.isEmpty()) {
            delete(worldDirectory);
        } else {
            write(worldDirectory, remaining);
        }
        return Collections.unmodifiableList(matched);
    }

    /** @return 是否写盘成功 */
    public static boolean write(File worldDirectory, List<RollbackNotice> notices) {
        Path file = fileOf(worldDirectory);
        if (file == null) {
            QzArchitect.LOG.warn("Blueprint rollback notices have no world directory to write to");
            return false;
        }
        try {
            Path directory = file.getParent();
            Files.createDirectories(directory);
            NBTTagCompound root = new NBTTagCompound();
            NBTTagList list = new NBTTagList();
            for (RollbackNotice notice : notices) {
                list.appendTag(encode(notice));
            }
            root.setTag(TAG_NOTICES, list);
            // 原子替换：先写同目录临时文件再 move，避免停机途中留下半截 NBT。
            Path temporary = directory.resolve(FILE_NAME + ".tmp");
            boolean moved = false;
            try {
                CompressedStreamTools.write(root, temporary.toFile());
                moveReplacing(temporary, file);
                moved = true;
                return true;
            } finally {
                if (!moved) {
                    try {
                        Files.deleteIfExists(temporary);
                    } catch (IOException | RuntimeException ignored) {
                        // 写失败本身仍是权威结论（外层 catch 会记 WARN），清理失败不再覆盖它。
                    }
                }
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Could not write blueprint rollback notices to " + file, failure);
            return false;
        }
    }

    /** 原子替换；平台不支持原子移动时退回普通替换（与 {@code AtomicBlueprintStore} 同款）。 */
    private static void moveReplacing(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException failure) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void delete(File worldDirectory) {
        Path file = fileOf(worldDirectory);
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException failure) {
            QzArchitect.LOG.warn("Could not delete blueprint rollback notices at " + file, failure);
        }
    }

    /**
     * 按显式码找 {@link RunPhase}。
     *
     * <p>{@code RunPhase.decode} 是协议包内部可见，这里按"码是唯一依据"扫描一遍；未知码抛
     * {@link IllegalArgumentException}，由调用方按单条坏跳过。</p>
     */
    private static RunPhase runPhaseOf(int code) {
        for (RunPhase phase : RunPhase.values()) {
            if (phase.getCode() == code) {
                return phase;
            }
        }
        throw new IllegalArgumentException("Unknown projection run phase: " + code);
    }

    private static Path fileOf(File worldDirectory) {
        if (worldDirectory == null) {
            return null;
        }
        return worldDirectory.toPath().resolve(DIRECTORY_NAME).resolve(FILE_NAME);
    }

    private static NBTTagCompound encode(RollbackNotice notice) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString(TAG_PLAYER, notice.getPlayerName());
        tag.setInteger(TAG_DIMENSION, notice.getDimensionId());
        tag.setInteger(TAG_MIN_X, notice.getMinX());
        tag.setInteger(TAG_MIN_Y, notice.getMinY());
        tag.setInteger(TAG_MIN_Z, notice.getMinZ());
        tag.setInteger(TAG_MAX_X, notice.getMaxX());
        tag.setInteger(TAG_MAX_Y, notice.getMaxY());
        tag.setInteger(TAG_MAX_Z, notice.getMaxZ());
        tag.setLong(TAG_RESTORED, notice.getRestoredBlocks());
        // 世界处置与运行事实**显式写出**：kind 码是"这一条到底是什么"的唯一依据，不用裸布尔
        tag.setInteger(TAG_KIND, notice.getKind().getCode());
        tag.setInteger(TAG_OPERATION, notice.getOperation().getCode());
        tag.setInteger(TAG_PHASE, notice.getPhase().getCode());
        if (notice.getStorageFailure() != null) {
            tag.setString(TAG_STORAGE_FAILURE, notice.getStorageFailure());
        }
        tag.setLong(TAG_TIME, notice.getTimestampMillis());
        return tag;
    }

    private static List<RollbackNotice> decode(NBTTagCompound root) {
        if (root == null || !root.hasKey(TAG_NOTICES)) {
            return Collections.emptyList();
        }
        NBTTagList list = root.getTagList(TAG_NOTICES, 10);
        List<RollbackNotice> notices = new ArrayList<RollbackNotice>(list.tagCount());
        for (int index = 0; index < list.tagCount(); index++) {
            NBTTagCompound tag = list.getCompoundTagAt(index);
            if (!tag.hasKey(TAG_PLAYER)) {
                continue;
            }
            // 必需字段校验 + 显式存在标记：kind / operation / phase 缺一不可。旧载体只有裸
            // incomplete 布尔，绝不能因为"缺 kind"就猜成一个新结论——跳过它，让文件保持原样。
            if (!tag.hasKey(TAG_KIND) || !tag.hasKey(TAG_OPERATION) || !tag.hasKey(TAG_PHASE)) {
                QzArchitect.LOG.warn("Skipped a job result notice without an explicit disposition kind"
                    + " (legacy or truncated entry)");
                continue;
            }
            // 单条坏只损失它自己：整份降级为空会在下一次 append（read + add + write）时
            // 连带抹掉同文件里其它有效告知。
            try {
                notices.add(new RollbackNotice(
                    tag.getString(TAG_PLAYER),
                    tag.getInteger(TAG_DIMENSION),
                    tag.getInteger(TAG_MIN_X),
                    tag.getInteger(TAG_MIN_Y),
                    tag.getInteger(TAG_MIN_Z),
                    tag.getInteger(TAG_MAX_X),
                    tag.getInteger(TAG_MAX_Y),
                    tag.getInteger(TAG_MAX_Z),
                    tag.getLong(TAG_RESTORED),
                    RollbackNotice.Kind.fromCode(tag.getInteger(TAG_KIND)),
                    Operation.fromCode(tag.getInteger(TAG_OPERATION)),
                    runPhaseOf(tag.getInteger(TAG_PHASE)),
                    tag.hasKey(TAG_STORAGE_FAILURE) ? tag.getString(TAG_STORAGE_FAILURE) : null,
                    tag.getLong(TAG_TIME)));
            } catch (IOException | RuntimeException failure) {
                QzArchitect.LOG.warn("Skipped a malformed job result notice entry", failure);
            }
        }
        return Collections.unmodifiableList(notices);
    }
}
