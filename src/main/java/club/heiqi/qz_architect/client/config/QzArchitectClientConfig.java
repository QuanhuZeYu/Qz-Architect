package club.heiqi.qz_architect.client.config;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.qz_architect.client.ui.ClientState;
import club.heiqi.qz_architect.integration.ConfigDiskRepair;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.hud.SceneHudPlacement;

/**
 * 独立客户端偏好文档权威，不写服务端限额文件。preInit 首次加载后，文件 I/O 全部交给有界单工作器。
 * 页面/快捷修改在客户端域捕获文档与候选，持久化成功再回原域一次发布快照和失效信号。
 * 单在途门禁覆盖保存及重载；页面关闭或取消 future 都不撤销已经确认的磁盘事务。
 */
public final class QzArchitectClientConfig {
    public static final String YAML_FILE_NAME = "qz_architect_client.yaml";
    private static final ClientState<Integer> REVISION = ClientState.create(Integer.valueOf(0));
    private static final Snapshot DEFAULTS = new Snapshot(ConfigDocument.defaults(QzArchitectClientConfigSchema.SCHEMA));
    private static final ThreadPoolExecutor IO = createExecutor();
    private static volatile State state;
    private static volatile boolean welcomeShownThisSession;
    private static Pending pending;
    private static boolean requiresReload;
    private static int revision;

    private QzArchitectClientConfig() {}

    /** 同路径幂等；偏好恢复失败只记录错误并使用内置默认，不中断客户端。 */
    public static synchronized ConfigDocument bootstrap(File configDir) {
        Objects.requireNonNull(configDir, "configDir");
        File yaml = new File(configDir, YAML_FILE_NAME);
        if (state != null) {
            if (samePath(state.yaml, yaml)) {
                return state.document;
            }
            throw new IllegalStateException("客户端偏好已经初始化于 " + state.yaml + "，不能改为 " + yaml);
        }
        try {
            Files.createDirectories(configDir.toPath());
            ConfigDocument loaded = ConfigDiskRepair.loadOrRecover(yaml, QzArchitectClientConfigSchema.SCHEMA);
            ArchitectClientRuntime.execute(() -> {
                state = new State(yaml, loaded);
                notifyChanged();
            });
            QzArchitect.LOG.info("已加载客户端偏好：{}", yaml.getAbsolutePath());
            return loaded;
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("客户端偏好加载/恢复失败，本次使用内置默认；原文件及损坏备份不清理：{}",
                yaml.getAbsolutePath(), failure);
            return null;
        }
    }

    public static ConfigDocument document() {
        State current = state;
        return current == null ? null : current.document;
    }

    public static File yamlFile() {
        State current = state;
        return current == null ? null : current.yaml;
    }

    /** 取消页面编辑：以当前已提交文档重置草稿；不写文件，不把旧 baseline 回滚进权威。 */
    public static ConfigDocument revert() {
        return requireState().document;
    }

    /**
     * 在客户端域复制并冻结 updates，旧 baseline 显式失败；future 正常完成时文件、文档和偏好均已发布。
     * 失败通过 future 暴露，UI 应保留草稿。回调默认在发布域中完成，调用方仍可按页面生命周期投递自己的 UI 更新。
     */
    public static CompletableFuture<ConfigDocument> commit(ConfigDocument expectedBaseline,
            Map<ConfigKey<?>, ?> updates) {
        CompletableFuture<ConfigDocument> result = new CompletableFuture<ConfigDocument>();
        ArchitectClientRuntime.execute(() -> {
            try {
                ArchitectClientRuntime.domain().checkWrite();
                State previous = requireState();
                if (expectedBaseline != null && previous.document != expectedBaseline) {
                    throw new IllegalStateException("偏好已由其它入口修改，请重新载入草稿后保存");
                }
                Map<ConfigKey<?>, Object> copied = new LinkedHashMap<ConfigKey<?>, Object>();
                copied.putAll(Objects.requireNonNull(updates, "updates"));
                ConfigDocument candidate = previous.document.withAll(copied);
                QzArchitectClientConfigSchema.validateUpdates(candidate, copied.keySet());
                boolean resetWelcome = Boolean.FALSE.equals(copied.get(QzArchitectClientConfigSchema.WELCOME_SHOWN_KEY));
                begin(new Pending(previous, candidate, false, resetWelcome, result));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    /** 运行中严格读取；坏文件不静默重建，失败保留当前权威与运行态。 */
    public static CompletableFuture<ConfigDocument> reload() {
        CompletableFuture<ConfigDocument> result = new CompletableFuture<ConfigDocument>();
        ArchitectClientRuntime.execute(() -> {
            try {
                ArchitectClientRuntime.domain().checkWrite();
                begin(new Pending(requireState(), null, true, true, result));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    /** 已提交位置值；HUD 在 preferenceRevision 依赖下读取即可响应保存/重载，无逐帧文件读取。 */
    public static SceneHudPlacement hudPlacement(String hudId) {
        SceneHudPlacement defaults = hudDefaultPlacement(hudId);
        State current = state;
        return current == null ? defaults : current.document.get(QzArchitectClientConfigSchema.HUD_PLACEMENTS_KEY).get(hudId);
    }

    /** 恢复默认草稿使用同一声明真源；此方法不保存、不改变当前已提交布局。 */
    public static SceneHudPlacement hudDefaultPlacement(String hudId) {
        SceneHudPlacement defaults = QzArchitectClientConfigSchema.DEFAULT_HUD_PLACEMENTS.get(hudId);
        if (defaults == null) {
            throw new IllegalArgumentException("未知 HUD 标识：" + hudId);
        }
        return defaults;
    }

    /** 合并已知 HUD 的位置草稿后与普通偏好共用一条事务；失败不改变任一已提交位置。 */
    public static CompletableFuture<ConfigDocument> commitHudPlacements(Map<String, SceneHudPlacement> updates) {
        CompletableFuture<ConfigDocument> result = new CompletableFuture<ConfigDocument>();
        ArchitectClientRuntime.execute(() -> {
            try {
                ArchitectClientRuntime.domain().checkWrite();
                State previous = requireState();
                Map<String, SceneHudPlacement> merged = new LinkedHashMap<String, SceneHudPlacement>(
                    previous.document.get(QzArchitectClientConfigSchema.HUD_PLACEMENTS_KEY));
                for (Map.Entry<String, SceneHudPlacement> entry : Objects.requireNonNull(updates, "updates").entrySet()) {
                    if (!QzArchitectClientConfigSchema.DEFAULT_HUD_PLACEMENTS.containsKey(entry.getKey())) {
                        throw new IllegalArgumentException("未知 HUD 标识：" + entry.getKey());
                    }
                    merged.put(entry.getKey(), Objects.requireNonNull(entry.getValue(), "HUD 位置"));
                }
                commit(previous.document, Collections.<ConfigKey<?>, Object>singletonMap(
                    QzArchitectClientConfigSchema.HUD_PLACEMENTS_KEY, merged))
                    .whenComplete((saved, failure) -> {
                        if (failure == null) {
                            result.complete(saved);
                        } else {
                            result.completeExceptionally(failure);
                        }
                    });
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private static synchronized void begin(Pending operation) {
        if (pending != null) {
            throw new IllegalStateException("已有偏好保存/重载正在进行，请等待完成");
        }
        if (requiresReload && !operation.reload) {
            throw new IllegalStateException("上次磁盘提交未能发布到客户端，请先重新载入");
        }
        pending = operation;
        try {
            IO.execute(() -> run(operation));
        } catch (RuntimeException failure) {
            pending = null;
            throw failure;
        }
    }

    private static void run(Pending operation) {
        ConfigDocument loaded = operation.candidate;
        Throwable error = null;
        boolean persisted = false;
        try {
            if (operation.reload) {
                loaded = ConfigDocument.read(QzArchitectClientConfigSchema.SCHEMA, operation.previous.yaml.toPath());
            } else {
                ConfigDiskRepair.writeAtomically(operation.previous.yaml.toPath(), loaded);
                persisted = true;
            }
        } catch (IOException | RuntimeException failure) {
            error = failure;
        }
        ConfigDocument completed = loaded;
        Throwable failure = error;
        boolean diskCommitted = persisted;
        try {
            ArchitectClientRuntime.postCompletion(() -> finish(operation, completed, failure));
        } catch (RuntimeException dispatchFailure) {
            // 共享队列拒绝时必须显式报告已落盘但未发布，并阻止下一次旧快照覆盖该文件。
            synchronized (QzArchitectClientConfig.class) {
                if (pending == operation) {
                    pending = null;
                    requiresReload |= diskCommitted;
                }
            }
            if (failure != null) {
                dispatchFailure.addSuppressed(failure);
            }
            operation.result.completeExceptionally(new IllegalStateException(diskCommitted
                ? "偏好已写盘但客户端发布失败，请重新载入" : "偏好操作完成后无法回到客户端域", dispatchFailure));
            QzArchitect.LOG.error("客户端偏好完成事件发布失败", dispatchFailure);
        }
    }

    private static void finish(Pending operation, ConfigDocument completed, Throwable failure) {
        Throwable completionFailure = failure;
        synchronized (QzArchitectClientConfig.class) {
            if (pending != operation) {
                completionFailure = new IllegalStateException("偏好操作代际已经失效，请重新载入");
            } else {
                pending = null;
                if (completionFailure == null && state != operation.previous) {
                    requiresReload = true;
                    completionFailure = new IllegalStateException("偏好权威已变化，磁盘结果需要重新载入");
                }
                if (completionFailure == null) {
                    state = new State(operation.previous.yaml, completed);
                    requiresReload = false;
                    if (operation.resetWelcome) {
                        welcomeShownThisSession = false;
                    }
                }
            }
        }
        // 锁外完成 future，外部回调不得持有配置事务锁；先发布整份值再推进失效。
        if (completionFailure != null) {
            operation.result.completeExceptionally(completionFailure);
        } else {
            notifyChanged();
            operation.result.complete(completed);
        }
    }

    public static ReadableSignal<Integer> preferenceRevision() { return REVISION; }
    public static boolean followPlacementCamera() { return snapshot().followPlacementCamera; }
    public static int blueprintOutlineWidth() { return snapshot().blueprintOutlineWidth; }
    public static float blueprintHologramOpacity() { return snapshot().blueprintHologramOpacity; }
    public static int projectionMarkerDetailCells() { return snapshot().projectionMarkerDetailCells; }
    public static int projectionModelCells() { return snapshot().projectionModelCells; }
    public static boolean showCaptureHud() { return snapshot().showCaptureHud; }
    public static boolean showToasts() { return snapshot().showToasts; }
    public static boolean welcomeShown() { return welcomeShownThisSession || snapshot().welcomeShown; }
    public static int moveStepDefault() { return snapshot().moveStep; }
    public static int angleStepDefault() { return snapshot().angleStep; }
    public static int maxBlueprintBytes() { return snapshot().maxBlueprintBytes; }

    /** 保持“保存成功才改运行态”；异步结果为 false 表示失败，不能把排队成功冒充持久化成功。 */
    public static CompletableFuture<Boolean> setFollowPlacementCamera(boolean enabled) {
        return commit(null, Collections.<ConfigKey<?>, Object>singletonMap(
            QzArchitectClientConfigSchema.FOLLOW_PLACEMENT_CAMERA_KEY, Boolean.valueOf(enabled)))
            .handle((saved, failure) -> {
                if (failure != null) {
                    QzArchitect.LOG.warn("视角随动偏好保存失败，保留原值", failure);
                    return Boolean.FALSE;
                }
                return Boolean.TRUE;
            });
    }

    public static ShardRetryPolicy shardRetryPolicy() {
        Snapshot current = snapshot();
        return ShardRetryPolicy.of(current.shardMaxAttempts, current.shardBackoffMillis, current.shardTimeoutMillis);
    }

    /** 当前会话先抑制重复提示，后台保存失败只让下次启动再提示，不打断游戏。 */
    public static void markWelcomeShown() {
        ArchitectClientRuntime.execute(() -> {
            ArchitectClientRuntime.domain().checkWrite();
            if (welcomeShown()) {
                return;
            }
            welcomeShownThisSession = true;
            notifyChanged();
            if (state == null) {
                return;
            }
            commit(null, Collections.<ConfigKey<?>, Object>singletonMap(
                QzArchitectClientConfigSchema.WELCOME_SHOWN_KEY, Boolean.TRUE))
                .whenComplete((saved, failure) -> {
                    if (failure != null) {
                        QzArchitect.LOG.warn("一次性捕获提示标记未能持久化，本次会话仍不重复显示", failure);
                    }
                });
        });
    }

    private static Snapshot snapshot() {
        State current = state;
        return current == null ? DEFAULTS : current.snapshot;
    }

    private static void notifyChanged() {
        revision++;
        try {
            REVISION.set(Integer.valueOf(revision));
        } catch (RuntimeException observerFailure) {
            QzArchitect.LOG.error("偏好快照已发布，但失效通知观察者失败", observerFailure);
        }
    }

    private static State requireState() {
        State current = state;
        if (current == null) {
            throw new IllegalStateException("客户端偏好权威不可用");
        }
        return current;
    }

    private static ThreadPoolExecutor createExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(1), task -> {
                Thread worker = new Thread(task, "qz-architect-client-config");
                worker.setDaemon(true);
                return worker;
            }, new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private static boolean samePath(File first, File second) {
        try {
            return first.getCanonicalFile().equals(second.getCanonicalFile());
        } catch (IOException failure) {
            return first.getAbsolutePath().equals(second.getAbsolutePath());
        }
    }

    private static int intOrDefault(ConfigDocument document, ConfigKey<Long> key) {
        Long value = document.get(key);
        QzArchitectClientConfigSchema.Range range = QzArchitectClientConfigSchema.rangeOfPath(key.name());
        if (range == null || !range.contains(value.longValue())) {
            QzArchitect.LOG.warn("客户端偏好 {} 的值 {} 超出范围，逐键回落默认 {}",
                key.name(), value, key.defaultValue());
            return key.defaultValue().intValue();
        }
        return value.intValue();
    }

    /** 单份有界派生快照：每次文档发布重建一次，让高频业务 getter 跳过范围检查和重复告警。 */
    private static final class Snapshot {
        final boolean followPlacementCamera;
        final int blueprintOutlineWidth;
        final float blueprintHologramOpacity;
        final int projectionMarkerDetailCells;
        final int projectionModelCells;
        final boolean showCaptureHud;
        final boolean showToasts;
        final boolean welcomeShown;
        final int moveStep;
        final int angleStep;
        final int maxBlueprintBytes;
        final int shardMaxAttempts;
        final long shardBackoffMillis;
        final long shardTimeoutMillis;

        Snapshot(ConfigDocument document) {
            followPlacementCamera = document.get(QzArchitectClientConfigSchema.FOLLOW_PLACEMENT_CAMERA_KEY).booleanValue();
            blueprintOutlineWidth = intOrDefault(document, QzArchitectClientConfigSchema.BLUEPRINT_OUTLINE_WIDTH_KEY);
            blueprintHologramOpacity = intOrDefault(document, QzArchitectClientConfigSchema.BLUEPRINT_HOLOGRAM_OPACITY_KEY) / 100.0F;
            projectionMarkerDetailCells = intOrDefault(document, QzArchitectClientConfigSchema.PROJECTION_MARKER_DETAIL_CELLS_KEY);
            projectionModelCells = intOrDefault(document, QzArchitectClientConfigSchema.PROJECTION_MODEL_CELLS_KEY);
            showCaptureHud = document.get(QzArchitectClientConfigSchema.SHOW_CAPTURE_HUD_KEY).booleanValue();
            showToasts = document.get(QzArchitectClientConfigSchema.SHOW_TOASTS_KEY).booleanValue();
            welcomeShown = document.get(QzArchitectClientConfigSchema.WELCOME_SHOWN_KEY).booleanValue();
            moveStep = intOrDefault(document, QzArchitectClientConfigSchema.DEFAULT_MOVE_STEP_KEY);
            angleStep = intOrDefault(document, QzArchitectClientConfigSchema.DEFAULT_ANGLE_STEP_KEY);
            maxBlueprintBytes = intOrDefault(document, QzArchitectClientConfigSchema.MAX_BLUEPRINT_BYTES_KEY);
            shardMaxAttempts = intOrDefault(document, QzArchitectClientConfigSchema.SHARD_MAX_ATTEMPTS_KEY);
            shardBackoffMillis = intOrDefault(document, QzArchitectClientConfigSchema.SHARD_BACKOFF_MILLIS_KEY);
            shardTimeoutMillis = intOrDefault(document, QzArchitectClientConfigSchema.SHARD_TIMEOUT_MILLIS_KEY);
        }
    }

    private static final class State {
        final File yaml;
        final ConfigDocument document;
        final Snapshot snapshot;

        State(File yaml, ConfigDocument document) {
            this.yaml = yaml;
            this.document = document;
            this.snapshot = new Snapshot(document);
        }
    }

    /** 对象身份就是一次操作的代际令牌，禁止旧工作结果覆盖后续权威。 */
    private static final class Pending {
        final State previous;
        final ConfigDocument candidate;
        final boolean reload;
        final boolean resetWelcome;
        final CompletableFuture<ConfigDocument> result;

        Pending(State previous, ConfigDocument candidate, boolean reload, boolean resetWelcome,
                CompletableFuture<ConfigDocument> result) {
            this.previous = previous;
            this.candidate = candidate;
            this.reload = reload;
            this.resetWelcome = resetWelcome;
            this.result = result;
        }
    }
}
