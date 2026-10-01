package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.execution.WorkAdvance;
import club.heiqi.qz_architect.blueprint.job.BlueprintJob;
import club.heiqi.qz_architect.blueprint.job.BlueprintJobBoard;
import club.heiqi.qz_architect.blueprint.job.CaptureOptions;
import club.heiqi.qz_architect.blueprint.job.CaptureRequest;
import club.heiqi.qz_architect.blueprint.job.ControlReceipt;
import club.heiqi.qz_architect.blueprint.job.EventSubscription;
import club.heiqi.qz_architect.blueprint.job.JobControl;
import club.heiqi.qz_architect.blueprint.job.JobDriver;
import club.heiqi.qz_architect.blueprint.job.JobHandle;
import club.heiqi.qz_architect.blueprint.job.JobSnapshot;
import club.heiqi.qz_architect.blueprint.job.JobState;
import club.heiqi.qz_architect.blueprint.job.PlacementRequest;
import club.heiqi.qz_architect.blueprint.job.SubmissionResult;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyStage;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.CaptureJob;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Completion;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Environment;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Result;

/**
 * <b>真实捕获作业的端到端防线</b>——本类的存在理由是独立审查实测出的一条硬事实：
 * S9-1 的回归（成功路径 {@code ENCODING -> DONE} 被迁移矩阵拒绝、异常被 {@code step()} 的 catch 吞成
 * CAPTURE_FAILED、蓝图一行字节都不产出）在<b>全仓 329 个用例下全绿漏过</b>。原因是当时作业直接摸
 * {@code WorldServer}，仓内没有任何用例能驱动它；只有仓库外的探针（Unsafe 造 MC 空壳）看得见。
 *
 * <p>把世界依赖收成 {@link Environment} 端口后，本类<b>不碰任何 MC 类</b>即可推着真实的
 * {@link CaptureJob} 走完「扫描 → 逐格编码 → 收尾 → 终态」，并把回报的字节用生产解码器读回来。
 * 于是「接线把成功路径打断」这类回归会当场失败，而不再需要外部探针。</p>
 *
 * <p><b>覆盖面与边界（如实声明）</b>：覆盖状态迁移、终态、区块可用性分支、取消分支、作用域失败分支、
 * QZBP 字节产出与解码、以及「阶段相关」的区块可用性（扫描通过后编码期丢失）；<b>不覆盖</b>
 * {@code ServerBlueprintCaptureManager.submit} 的玩家/世界作用域校验与
 * 平台端口实现（{@code environmentFor}）——那部分由同包的 {@code CapturePlatformWiringTest} 用 MC 空壳覆盖。世界读取内容由桩来源给出
 * （全空气 cell），因此本类也不校验真实方块/TE 的采集口径。</p>
 */
public class CaptureJobTest {

    /** 与内置原版创建贡献者同形的稠密来源：只吃 header，不碰世界。 */
    private static final class StubEnvironment implements Environment {
            public club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules recoveryRules() {
                return club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules();
            }

        private boolean providerAvailable = true;
        /** true = 世界里本来就有需要的区块（旧用例的「已加载」口径）。 */
        private boolean chunksPreloaded = true;
        /** 「就是拿不到」的区块：加载调用返回了，但它依然不可读。 */
        private final Set<Long> unreachableChunks = new HashSet<Long>();
        /** true = 磁盘上已有这一列（走读盘）；false = 需要生成（走生成路径，吃 maxGeneratedChunks 限额）。 */
        private boolean alreadyGenerated = true;
        private final Set<Long> loadedByJob = new HashSet<Long>();
        /** 被作业标记卸载的列：三条收尾路径是否真的释放，全靠它断言（第 78 路 F78-4）。 */
        private final List<Long> unloadCalls = new ArrayList<Long>();
        /** 真正发起过的区块加载：同一列被加载多次就是「中途释放过」的证据（第 78 路 M1）。 */
        private final List<Long> loadCalls = new ArrayList<Long>();
        private int sourceReads;
        private BlueprintState observedState = BlueprintState.empty();
        private final Thread owner = Thread.currentThread();
        private Runnable afterSourceRead;
        private Status scopeFailure;
        private BlueprintHeader sourceHeader;

        @Override
        public Status scopeFailure() {
            return scopeFailure;
        }

        @Override
        public ChunkSupplyPlatform chunkSupplyPlatform() {
            return platform;
        }

        /**
         * 桩平台：把「区块可读性」变成可编排的开关。
         *
         * <p>批次 157 之前这里是 {@code chunkExists} 一个方法，「区块不在」就等于作业失败；现在区块可用性
         * 归供给层管，作业只负责「拿不到就报哪一块」。所以桩要能表达两种现实：{@code chunksPreloaded}
         * （世界里本来就有）与 {@code unreachableChunks}（怎么调用都拿不到）。</p>
         */
        private final ChunkSupplyPlatform platform = new ChunkSupplyPlatform() {

            /** 共享持有记账（与生产平台同语义，F4）：只有租约加载的列、最后一个持有者释放才可标记卸载。 */
            private final java.util.Map<Long, Integer> holders = new java.util.HashMap<Long, Integer>();
            private final java.util.Set<Long> loadedByLease = new java.util.HashSet<Long>();

            @Override
            public boolean providerAvailable() {
                return providerAvailable;
            }

            @Override
            public boolean loaded(int chunkX, int chunkZ) {
                long key = key(chunkX, chunkZ);
                if (unreachableChunks.contains(Long.valueOf(key))) {
                    return false;
                }
                return loadedByJob.contains(Long.valueOf(key)) || chunksPreloaded;
            }

            @Override
            public boolean generated(int chunkX, int chunkZ) {
                // 默认按「磁盘已生成」处理：生成路径由 ChunkSupplyTest 覆盖，作业侧用例不该被迫走它。
                // 需要走生成路径的用例把 alreadyGenerated 置假——否则「生成计数增长」这条读数
                // 在作业层永远观察不到（阶段读数的唯一可见后果就是它）
                return alreadyGenerated;
            }

            @Override
            public void load(int chunkX, int chunkZ) {
                loadCalls.add(Long.valueOf(key(chunkX, chunkZ)));
                loadedByJob.add(Long.valueOf(key(chunkX, chunkZ)));
            }

            @Override
            public void retain(int chunkX, int chunkZ, boolean loadedByThisHolder) {
                Long key = Long.valueOf(key(chunkX, chunkZ));
                Integer current = holders.get(key);
                holders.put(key, Integer.valueOf((current == null ? 0 : current.intValue()) + 1));
                if (loadedByThisHolder) {
                    loadedByLease.add(key);
                }
            }

            @Override
            public boolean releaseRetained(int chunkX, int chunkZ) {
                Long key = Long.valueOf(key(chunkX, chunkZ));
                Integer current = holders.get(key);
                if (current == null) {
                    return false;
                }
                if (current.intValue() > 1) {
                    holders.put(key, Integer.valueOf(current.intValue() - 1));
                    return false;
                }
                holders.remove(key);
                return loadedByLease.remove(key);
            }

            @Override
            public void markUnload(int chunkX, int chunkZ) {
                unloadCalls.add(Long.valueOf(key(chunkX, chunkZ)));
            }

            @Override
            public int residentChunks() {
                return loadedByJob.size();
            }
        };

        @Override
        public club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource source(BlueprintHeader header) {
            sourceHeader = header;
            return club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> {
                org.junit.Assert.assertSame("世界观察不得下放worker", owner, Thread.currentThread());
                sourceReads++;
                if (afterSourceRead != null) afterSourceRead.run();
                return observedState;
            });
        }

        private java.nio.file.Path shardDirectory;
        private java.nio.file.Path publishedTemporaryFile;
        private final List<byte[]> publishedFrames = new ArrayList<byte[]>();
        private int publications;
        private boolean rejectPublication;

        @Override
        public void publish(ShardStore shards) throws IOException {
            publications++;
            publishedTemporaryFile = shards.file();
            if (rejectPublication) throw new IOException("Publication rejected");
            for (int i = 0; i < shards.shardCount(); i++) publishedFrames.add(shards.readShardFrame(i));
        }

        @Override
        public java.nio.file.Path shardDirectory() {
            if (shardDirectory == null) {
                try {
                    shardDirectory = java.nio.file.Files.createTempDirectory("qz-capture-shards");
                } catch (IOException failure) {
                    throw new IllegalStateException("Could not create a shard directory for the stub", failure);
                }
            }
            return shardDirectory;
        }
    }

    private static final class Recorder implements Completion {

        private Result result;
        private int calls;

        @Override
        public void complete(Result result) {
            this.result = result;
            calls++;
        }
    }

    /**
     * <b>成功路径必须真的产出字节</b>——S9-1 回归的定点防线。
     *
     * <p>把 {@code CaptureJob.finish} 里那次 {@code lifecycle.finish(...)} 换回直接
     * {@code advanceTo(DONE/FAILED)}（即 87418c3 的写法），本用例会以
     * {@code CAPTURE_FAILED / qzbp=null} 失败——独立审查已用真实生产类端到端验证过同一变异。</p>
     */
    @Test
    public void savedUnsupportedObservationsArePublishedWithBoundedDiagnosticsWithoutReadingWorldAgain() throws Exception {
        StubEnvironment environment = new StubEnvironment();
        environment.observedState = BlueprintState.content(
            new club.heiqi.qz_architect.blueprint.model.SchemaRef(ContentId.parse("fixture:observed"), 0),
            ContentId.parse("fixture:unrecoverable"), new ContentId[0],
            new club.heiqi.qz_architect.blueprint.model.StateValue[0]);
        Recorder recorder = new Recorder();
        int size = 3;
        CaptureJob job = new CaptureJob(request(size), 64, () -> false, recorder, environment);
        drive(job);
        long volume = Math.multiplyExact(Math.multiplyExact((long) size, size), size);
        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        assertEquals("只读最初观察；保存后检查不得再次访问世界", volume, environment.sourceReads);
        assertEquals(volume, recorder.result.getRecoveryAffectedPositions());
        assertEquals(club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings.MAX_SAMPLES,
            recorder.result.getRecoveryDiagnostics().size());
        assertEquals(1, environment.publications);
        Blueprint decoded = QzbpCodec.read(new ByteArrayInputStream(assemble(recorder.result, environment)),
            BlueprintDecodePolicy.permissive());
        assertEquals(environment.observedState, decoded.getCell(0).getState(0, 0, 0));
    }

    @Test
    public void cancellationDuringSavedRecoveryInspectionClosesArchiveBeforeDeletingStore() throws Exception {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        CaptureJob job = new CaptureJob(request(16), 64, () -> cancelled.get(), recorder, environment);
        java.lang.reflect.Field recovery = CaptureJob.class.getDeclaredField("recovery");
        recovery.setAccessible(true);
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        while (recovery.get(job) == null && !job.stage().isTerminal() && System.nanoTime() < deadline) {
            job.step(PlacementJobTest.tickBudget());
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
        }
        assertNotNull("确实在已保存、尚未发布时取消", recovery.get(job));
        java.lang.reflect.Field shards = CaptureJob.class.getDeclaredField("shards");
        shards.setAccessible(true);
        java.nio.file.Path archive = ((ShardStore) shards.get(job)).file();
        assertTrue(java.nio.file.Files.exists(archive));
        cancelled.set(true);
        drive(job);
        assertEquals(JobState.Lifecycle.CANCELLED, job.stage());
        assertEquals(0, environment.publications);
        assertEquals("取消沿既有撤销通道收口", 0, recorder.calls);
        assertFalse("关闭检查句柄后才能删除临时存储", java.nio.file.Files.exists(archive));
    }

    @Test
    public void realJobProducesDecodableBlueprintAndEndsDone() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);

        drive(job);

        assertEquals("真实作业必须以 DONE 终结", JobState.Lifecycle.SUCCEEDED, job.stage());
        assertEquals("完成回调必须恰好触发一次", 1, recorder.calls);
        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        byte[] qzbp = assemble(recorder.result, environment);
        assertNotNull("成功回执必须带蓝图字节", qzbp);
        assertNotNull("创建扩展点必须收到作业构造的 header", environment.sourceHeader);

        Blueprint decoded = QzbpCodec.read(new ByteArrayInputStream(qzbp), BlueprintDecodePolicy.permissive());
        assertEquals("解码尺寸必须与请求一致", 16L, decoded.getHeader().getSizeX());
        assertEquals("16 立方体恰是一个 cell", 1L, decoded.getCellCount());
    }

    /**
     * 世界最小角远离原点的捕获必须成功（回归防线）。
     *
     * <p>观察作用域是<b>蓝图局部坐标</b>：{@code CellCapture} 的 nextX/Y/Z 落在 DenseBlueprintCellSource
     * 的零起点坐标系里，平台平移只发生在 {@code LocalToWorld} 一处。若拿请求的世界最小角当作用域，
     * 任何非零 min 的选区都会在首个位置 {@code (0,0,0)} 被判越界，整次捕获以 CAPTURE_FAILED 终结。
     * 此前所有成功路径用例都从世界原点开始（min=0 时两者恰好重合），这条路径因此零覆盖。</p>
     */
    @Test
    public void captureSucceedsWhenTheWorldSelectionIsAwayFromTheOrigin() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(offsetRequest(), 64, () -> false, recorder, environment);

        drive(job);

        assertEquals("世界坐标不得参与观察作用域判定", JobState.Lifecycle.SUCCEEDED, job.stage());
        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        Blueprint decoded = QzbpCodec.read(new ByteArrayInputStream(assemble(recorder.result, environment)),
            BlueprintDecodePolicy.permissive());
        assertEquals(16L, decoded.getHeader().getSizeX());
    }

    /**
     * <b>编码期区块丢失必须被发现</b>——逐格推进时每格都复查区块。
     *
     * <p>为什么单列：桩此前只能表达「全局可用／不可用」，扫描期一旦通过就再没机会表达「之后才丢失」；
     * 独立审查实测把 {@code cellChunksLoaded} 改成恒真后全仓用例零反应，而真实后果是「捕获到一半区块被
     * 卸载会静默产出残缺蓝图」。本条靠<b>在两次 step 之间改变桩状态</b>表达阶段相关的世界状态。</p>
     */
    /**
     * <b>片路径产出的字节必须能被生产解码器读回</b>（S7-2a 的接线判据）。
     *
     * <p>整份字节 = QZBP header + 全部 cell 编码；片路径只承载 cell 部分。这里把 header 与各片载荷按序
     * 拼起来交给 {@code QzbpCodec.read}，断言尺寸与 cell 数一致——「分片不改变数据」的<b>逐字节</b>等价由
     * {@code ShardStoreTest#shardsReassembleByteForByte} 持有（S7-3 退役整份路径后，本类不再做逐字节比较；
     * 第 65 路 R65-O3 订正了这条与实现分叉的文案）。</p>
     */
    @Test
    public void shardBytesMatchTheWholeBlueprintCellRegion() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(32), 3, () -> false, recorder, environment);

        drive(job);

        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        assertEquals("完整 cell 分片应全部进入发布端", 3, environment.publishedFrames.size());
        Blueprint decoded = QzbpCodec.read(new ByteArrayInputStream(assemble(recorder.result, environment)),
            BlueprintDecodePolicy.permissive());
        assertEquals(32L, decoded.getHeader().getSizeX());
        assertEquals(8L, decoded.getCellCount());
        assertFalse("发布后临时文件由作业关闭", java.nio.file.Files.exists(environment.publishedTemporaryFile));
    }

    @Test
    public void chunkLostDuringEncodingIsDetected() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);

        job.step(PlacementJobTest.tickBudget());
        assertEquals("第一 tick 就进编码（不再预扫全选区区块）", JobState.Lifecycle.RUNNING, job.stage());

        // 编码期这一格要读的区块变得拿不到：供给层重试耗尽后才失败，且失败必须带位置与精确原因
        environment.unreachableChunks.add(Long.valueOf(key(0, 0)));
        drive(job);

        assertEquals(JobState.Lifecycle.FAILED, job.stage());
        assertEquals(Status.CHUNK_READ_FAILED, recorder.result.getStatus());
        assertEquals("失败必须带定位载荷", ResultDetail.Kind.POSITION, recorder.result.getDetail().getKind());
        assertEquals("定位必须指向卡住的那一块", 8, recorder.result.getDetail().getX());
        assertTrue("不得发布残缺蓝图", environment.publishedFrames.isEmpty());
    }

    /**
     * <b>一格跨到相邻区块时，两块都必须查</b>——区域起点不对齐 16 时 cell 的世界范围会跨块。
     *
     * <p>为什么单列：独立审查实测，把 {@code cellChunksLoaded} 的范围末端从 {@code EDGE - 1} 改成
     * {@code EDGE - 2}（差一格）后，全仓用例零反应——真实后果是「跨出去那块区块丢了也不报错」，
     * 回执 SUCCESS、世界照读 4096 格，产出残缺蓝图。此前所有用例都只用 {@code min=(0,0,0)} 的 16³ 请求，
     * 永远落在同一区块内，这个边界从未被走到。</p>
     *
     * <p>同时钉住<b>读世界的顺序</b>：区块没确认之前不得向来源取 cell（独立审查的对应变异「先读世界、
     * 后查区块」会让丢失区块那一 tick 照样读满 4096 格——客户端注释早已写明对缺失区块读取会创建空 chunk
     * 并污染 chunkMapping）。</p>
     */
    @Test
    public void cellSpanningTwoChunksChecksBothAndReadsOnlyAfterwards() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(unalignedRequest(), 64, () -> false, recorder, environment);

        job.step(PlacementJobTest.tickBudget());
        assertEquals("第一 tick 就进编码（不再预扫全选区区块）", JobState.Lifecycle.RUNNING, job.stage());

        // 只让「跨出去的那一块」拿不到：正确的范围检查会登记它，少查一格的实现登记不到
        environment.unreachableChunks.add(Long.valueOf(key(1, 1)));
        int readsBefore = environment.sourceReads;
        drive(job);

        assertEquals(JobState.Lifecycle.FAILED, job.stage());
        assertEquals(Status.CHUNK_READ_FAILED, recorder.result.getStatus());
        assertEquals("失败位置必须指向跨出去的那一块（X）",
            1 * CubicCell.EDGE + CubicCell.EDGE / 2, recorder.result.getDetail().getX());
        assertEquals("失败位置必须指向跨出去的那一块（Z）",
            1 * CubicCell.EDGE + CubicCell.EDGE / 2, recorder.result.getDetail().getZ());
        assertEquals("区块确认不了就绝不能读世界", readsBefore, environment.sourceReads);
        assertTrue("不得发布残缺蓝图", environment.publishedFrames.isEmpty());
    }

    /**
     * <b>起点一侧的区块边界同样必须查</b>——末端补齐之后，起点一侧仍是无防线的同类回归。
     *
     * <p>独立审查用镜像用例证明：请求 {@code min=(15,0,15)} size 16 时起点格横跨区块 0/1，把起点世界坐标
     * 多推一格（{@code localMinX + 1L}）就会漏掉区块 0——缺失它照样读世界、继续编码，回执还是 SUCCESS。
     * 与末端那条合起来，cell 世界范围的两端才都被钉住。</p>
     */
    @Test
    public void cellSpanStartChunkIsCheckedDuringEncoding() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(startAlignedRequest(), 64, () -> false, recorder, environment);

        job.step(PlacementJobTest.tickBudget());
        assertEquals("第一 tick 就进编码（不再预扫全选区区块）", JobState.Lifecycle.RUNNING, job.stage());

        environment.unreachableChunks.add(Long.valueOf(key(0, 0)));
        int readsBefore = environment.sourceReads;
        drive(job);

        assertEquals(JobState.Lifecycle.FAILED, job.stage());
        assertEquals(Status.CHUNK_READ_FAILED, recorder.result.getStatus());
        assertEquals("失败位置必须指向起点一侧的区块 0",
            0 * CubicCell.EDGE + CubicCell.EDGE / 2, recorder.result.getDetail().getX());
        assertEquals("区块确认不了就绝不能读世界", readsBefore, environment.sourceReads);
        assertTrue("不得发布残缺蓝图", environment.publishedFrames.isEmpty());
    }

    /** 起点落在区块边界的 16³ 请求：世界范围 15..30，起点格横跨区块 0 与 1。 */
    private static Request startAlignedRequest() {
        return new Request(
            4L,
            0,
            15,
            0,
            15,
            30,
            15,
            30,
            "qz_architect:capture_job_start_aligned",
            "capture-job-start-aligned",
            0L,
            0L,
            0L);
    }

    /**
     * 区块<b>就是拿不到</b>：重试耗尽后以 {@code CHUNK_READ_FAILED} 终结，且不产出字节。
     *
     * <p>注意语义变化（批次 157）：旧口径「区块没加载」直接等于作业失败，现在是供给层按需准备、
     * 拿不到才失败，而且失败带原因与坐标——这就是用户 2026-09-19 裁定 ①③ 的落点。</p>
     */
    @Test
    public void unreachableChunkFailsWithoutBytes() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        environment.unreachableChunks.add(Long.valueOf(key(0, 0)));
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);

        drive(job);

        assertEquals(JobState.Lifecycle.FAILED, job.stage());
        assertEquals(Status.CHUNK_READ_FAILED, recorder.result.getStatus());
        assertTrue("失败捕获不得发布片", environment.publishedFrames.isEmpty());
    }

    /**
     * 三条收尾路径都必须释放还持有的区块列。
     *
     * <p>第 78 路 F78-4 实测：把 `releaseActiveColumns()` 从成功路径 / 取消路径 / finish 任意一处删掉，
     * 全仓 643 例零反应——而漏释放意味着那一列不再被标记卸载、会一直留在世界里。缺口成因是两侧用例
     * 互相推诿：本类的桩 `markUnload` 曾经是空实现，而 `ChunkSupplyTest` 只管供给层自己的 release。</p>
     */
    @Test
    public void successAndCancellationBothReleaseTheColumnsStillHeld() throws Exception {
        StubEnvironment success = new StubEnvironment();
        success.chunksPreloaded = false;
        Recorder successRecorder = new Recorder();
        drive(new CaptureJob(request(16), 64, () -> false, successRecorder, success));
        assertEquals(Status.SUCCESS, successRecorder.result.getStatus());
        assertFalse("成功路径不得留下未释放的区块列", success.unloadCalls.isEmpty());

        StubEnvironment cancelled = new StubEnvironment();
        cancelled.chunksPreloaded = false;
        AtomicBoolean cancelledFlag = new AtomicBoolean(false);
        Recorder cancelRecorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> cancelledFlag.get(), cancelRecorder, cancelled);
        job.step(PlacementJobTest.tickBudget());   // 进入编码并登记需求
        job.step(PlacementJobTest.tickBudget());   // 把这一格要用的区块列准备好（此后归本作业持有）
        // 截止时间在首次世界观察后耗尽，确定地停在持有区块的半成品 cell 上。
        CellWorkBudget work = PlacementJobTest.tickBudget();
        java.lang.reflect.Field deadline = CellWorkBudget.class.getDeclaredField("deadline");
        deadline.setAccessible(true);
        cancelled.afterSourceRead = () -> {
            try { deadline.setLong(work, System.nanoTime()); }
            catch (IllegalAccessException failure) { throw new AssertionError(failure); }
        };
        job.step(work);
        assertEquals(1, cancelled.sourceReads);
        assertFalse("应已加载并持有待释放的列", cancelled.loadCalls.isEmpty());
        assertFalse("取消必须发生在终态之前", job.stage().isTerminal());
        cancelledFlag.set(true);
        job.step(PlacementJobTest.tickBudget());

        drive(job);
        assertEquals(JobState.Lifecycle.CANCELLED, job.stage());
        assertFalse("取消路径也必须释放还持有的区块列", cancelled.unloadCalls.isEmpty());
    }

    /**
     * 不再需要的列必须在作业<b>进行中</b>就释放。
     *
     * <p>第 78 路 M1 实测：把差分改成「只登记不释放」之后，`maxResidentChunks=8` 下 16 列的小捕获从
     * 34 tick 成功退化成 196 tick 超时失败——驻留只增不减会把持有限额钉死。Y 方向的格会回到同一批
     * 区块列，所以「中途释放过」的可观察后果就是同一个列被加载不止一次。</p>
     */
    @Test
    public void columnsNoLongerNeededAreReleasedWhileTheJobRuns() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        environment.chunksPreloaded = false;
        Recorder recorder = new Recorder();
        drive(new CaptureJob(request(32), 64, () -> false, recorder, environment));

        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        assertTrue("作业中途必须释放不再需要的列（32³ 只覆盖 4 个区块列，重复加载就是释放真的发生过的证据），"
            + "loadCalls=" + environment.loadCalls.size(), environment.loadCalls.size() > 4);
    }

    /**
     * 真实作业报出的供给读数必须自洽，且随推进变化。
     *
     * <p>这是 HUD 那一行「已加载 / 未加载 / 正在加载 / 共 N 区块列」的<b>唯一来源</b>：读数不自洽
     * （四类之和 ≠ 总数）或永远不动，玩家看到的就是「卡死了」——而供给阶段正是整次捕获最长的一段。
     * 第 78 路 F78-1 的阻塞项就是读数与结论脱节，那次它在屏上的表现正是「全部就绪」而捕获其实已经失败。</p>
     */
    @Test
    public void realJobReportsSelfConsistentSupplyReadouts() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        environment.chunksPreloaded = false;
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(32), 64, () -> false, recorder, environment);

        SupplyProgress first = job.supplyProgress();
        assertEquals("作业刚建好时读数必须已经可用（总数在构造期就由选区算出）", 4L, first.getTotal());
        assertEquals("尚未登记任何需求", 0L, first.getReady());
        assertEquals("尚未登记任何需求", 0L, first.getLoading());
        assertEquals("4 个区块列全都还没轮到", 4L, first.getWaiting());
        assertEquals("还没读过任何一格", 0L, first.getCellsDone());
        assertEquals("选区总格数必须给全（32³ = 8 个 cell）", 8L, first.getCellsTotal());
        assertEquals(SupplyStage.READING_EXISTING, first.getStage());

        long readyBefore = first.getReady();
        for (int tick = 0; tick < 4; tick++) {
            job.step(PlacementJobTest.tickBudget());
        }
        SupplyProgress later = job.supplyProgress();
        assertTrue("推进之后「已加载」必须增长（读数不动 = 玩家看到的卡死）",
            later.getReady() > readyBefore);
        assertEquals("四类读数之和必须恒等于总数（第 77 路 F1 的口径）",
            later.getTotal(), later.getReady() + later.getLoading() + later.getWaiting());
        assertTrue("已读格数不得倒退", later.getCellsDone() >= 0L);

        drive(job);
        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        SupplyProgress done = job.supplyProgress();
        assertEquals("跑完之后每个区块列都必须计进「已加载」", done.getTotal(), done.getReady());
        assertEquals("跑完之后不得再有未轮到 / 正在加载的列", 0L, done.getWaiting() + done.getLoading());
        assertEquals("跑完之后格数必须走满", done.getCellsTotal(), done.getCellsDone());
    }

    /**
     * 生成过地形时阶段必须切到 {@code GENERATING}。
     *
     * <p>这是 A5(c)「当前阶段」的落点：生成新地形在 GTNH 下单区块可能数秒且级联，是玩家唯一会
     * 以为「卡死」的一档；阶段读数停在「读旧区域」会让这个判断失准。</p>
     */
    @Test
    public void stageMovesToGeneratingOnceTerrainIsGenerated() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        environment.chunksPreloaded = false;
        // 磁盘上没有这一列 ⇒ 供给层走生成路径；生成计数随之增长
        environment.alreadyGenerated = false;
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);

        assertEquals(SupplyStage.READING_EXISTING, job.supplyProgress().getStage());
        drive(job);

        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        assertTrue("生成过地形之后必须报「生成新地形」",
            job.supplyProgress().getGeneratedChunks() > 0L);
        assertEquals(SupplyStage.GENERATING, job.supplyProgress().getStage());
    }

    /** 供给层的四种失败原因必须一一映射到四个状态码：漏一个分支就会把原因归错（第 78 路 F78-5）。 */
    @Test
    public void everySupplyFailureMapsToItsOwnStatus() {
        assertEquals(Status.CHUNK_UNLOADED, CaptureJob.chunkFailureStatus(ChunkSupply.Failure.PROVIDER_UNAVAILABLE));
        assertEquals(Status.CHUNK_READ_FAILED, CaptureJob.chunkFailureStatus(ChunkSupply.Failure.READ_FAILED));
        assertEquals(Status.CHUNK_LOAD_TIMEOUT, CaptureJob.chunkFailureStatus(ChunkSupply.Failure.TIMEOUT));
        assertEquals(Status.CHUNK_BUDGET_EXCEEDED, CaptureJob.chunkFailureStatus(ChunkSupply.Failure.BUDGET_EXCEEDED));
    }

    /** 区块提供者缺失：同样落 CHUNK_UNLOADED（与「查询不到区块」区分在端口内部，行为与既有实现一致）。 */
    @Test
    public void missingChunkProviderFailsWithoutBytes() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        environment.providerAvailable = false;
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);

        drive(job);

        assertEquals(JobState.Lifecycle.FAILED, job.stage());
        assertEquals(Status.CHUNK_UNLOADED, recorder.result.getStatus());
    }

    /** 作用域在推进中失效：按端口给出的状态码终结，不吞成通用失败码。 */
    @Test
    public void scopeFailureEndsJobWithThatStatus() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        environment.scopeFailure = Status.WORLD_CHANGED;
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);

        drive(job);

        assertEquals(JobState.Lifecycle.FAILED, job.stage());
        assertEquals(Status.WORLD_CHANGED, recorder.result.getStatus());
    }

    /**
     * 取消：在迁移点受理，ending 于 CANCELLED，且<b>当前不回报终态</b>（completion 不触发）。
     *
     * <p>这条用例把「不回报」钉成<b>已知现状</b>而不是遗漏：协议面的「取消必须回报终态」要与 wire 一起改，
     * 改动时本用例必须一起改——它同时也是那次改动的提醒。</p>
     */
    @Test
    public void cancelIsAcceptedAtTransitionPointAndReportsNothing() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        AtomicBoolean cancelled = new AtomicBoolean(true);
        CaptureJob job = new CaptureJob(request(16), 64, cancelled::get, recorder, environment);

        drive(job);

        drive(job);
        assertEquals(JobState.Lifecycle.CANCELLED, job.stage());
        assertEquals("当前口径：取消不回报终态（留待协议批次）", 0, recorder.calls);
    }

    /** 从发布端收到的片组装，观察回调不持有任何临时存储。 */
    private static byte[] assemble(Result result, StubEnvironment environment) throws IOException {
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        joined.write(result.takeHeaderBytes());
        for (byte[] frame : environment.publishedFrames) joined.write(ShardHeader.payloadOf(frame));
        return joined.toByteArray();
    }

    @Test
    public void observerFailureCannotLeakPublishedTemporaryStorageOrRepeatPublication() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        int[] calls = { 0 };
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, result -> {
            calls[0]++;
            assertEquals(Status.SUCCESS, result.getStatus());
            assertFalse(java.nio.file.Files.exists(environment.publishedTemporaryFile));
            throw new IllegalStateException("Observer rejected notification");
        }, environment);
        drive(job);
        job.step(PlacementJobTest.tickBudget());
        assertEquals(JobState.Lifecycle.SUCCEEDED, job.stage());
        assertEquals(1, calls[0]);
        assertEquals(1, environment.publications);
        assertFalse(java.nio.file.Files.exists(environment.publishedTemporaryFile));
    }

    @Test
    public void publicationFailureIsFailedBeforeObserverAndStillClosesTemporaryStorage() throws IOException {
        StubEnvironment environment = new StubEnvironment();
        environment.rejectPublication = true;
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);
        drive(job);
        job.step(PlacementJobTest.tickBudget());
        assertEquals(JobState.Lifecycle.FAILED, job.stage());
        assertEquals(Status.CAPTURE_FAILED, recorder.result.getStatus());
        assertEquals(1, recorder.calls);
        assertEquals(1, environment.publications);
        assertTrue(environment.publishedFrames.isEmpty());
        assertFalse(java.nio.file.Files.exists(environment.publishedTemporaryFile));
    }

    /** 慢世界读取只耗掉当前一个位置；半个 cell 不能编码或发布，续跑不得重读已完成位置。 */
    @Test
    public void captureResumesInsideCellWithoutPublishingPartialContent() throws Exception {
        StubEnvironment environment = new StubEnvironment();
        environment.chunksPreloaded = false;
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);
        job.step(PlacementJobTest.tickBudget());
        job.step(PlacementJobTest.tickBudget());
        CellWorkBudget work = PlacementJobTest.tickBudget();
        java.lang.reflect.Field deadline = CellWorkBudget.class.getDeclaredField("deadline");
        deadline.setAccessible(true);
        environment.afterSourceRead = () -> {
            try { deadline.setLong(work, System.nanoTime()); }
            catch (IllegalAccessException failure) { throw new AssertionError(failure); }
        };
        job.step(work);
        assertEquals("截止时间耗尽后不得读第二个位置", 1, environment.sourceReads);
        assertEquals("不完整 cell 不计入已编码进度", 0L, job.supplyProgress().getCellsDone());
        assertEquals(0, environment.publications);
        environment.afterSourceRead = null;
        drive(job);
        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        assertEquals("续跑必须从下一位置开始", CubicCell.VOLUME, environment.sourceReads);
        assertEquals(1, environment.publications);
    }

    /** §6.4 公共三能力面：board 提交接纳真实捕获作业，经 JobDriver 推进到终态，快照/订阅同源。 */
    @Test
    public void theJobBoardDrivesARealCaptureThroughItsPublicFaces() throws Exception {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        BlueprintJobBoard board = captureBoard(recorder, environment);
        SubmissionResult submission = board.submitCapture(captureRequest());
        assertTrue("结构合法的捕获提交必须被接纳", submission.accepted());
        JobHandle handle = submission.handle();
        List<JobSnapshot> seen = new ArrayList<JobSnapshot>();
        EventSubscription subscription = handle.subscribe(seen::add);
        assertFalse(subscription.isCancelled());
        assertFalse(handle.snapshot().isTerminal());

        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        while (!handle.snapshot().isTerminal() && System.nanoTime() < deadline) {
            for (JobDriver driver : board.drivers()) {
                driver.advance(PlacementJobTest.tickBudget());
            }
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
        }
        assertTrue("board 面必须把真实作业推到终态", handle.snapshot().isTerminal());
        assertEquals(JobState.Lifecycle.SUCCEEDED, handle.snapshot().lifecycle());
        assertEquals(Status.SUCCESS, recorder.result.getStatus());
        assertTrue("订阅必须收到终态快照", seen.get(seen.size() - 1).isTerminal());
        long previous = Long.MIN_VALUE;
        for (JobSnapshot snapshot : seen) {
            assertTrue("快照水位必须单调前进", snapshot.revision() > previous);
            previous = snapshot.revision();
        }
        assertNotNull("终态登记保留可恢复查询", board.handle(handle.id()));
    }

    /** §6.4 控制面：board 的 CANCEL 请求排队，作业在推进节拍受理并以 CANCELLED 收口。 */
    @Test
    public void theJobBoardCancelRequestReachesARealCaptureJob() throws Exception {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        BlueprintJobBoard board = captureBoard(recorder, environment);
        JobHandle handle = board.submitCapture(captureRequest()).handle();
        assertEquals(ControlReceipt.QUEUED, handle.requestControl(JobControl.CANCEL));

        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        while (!handle.snapshot().isTerminal() && System.nanoTime() < deadline) {
            for (JobDriver driver : board.drivers()) {
                driver.advance(PlacementJobTest.tickBudget());
            }
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
        }
        assertTrue("取消必须收敛到终态", handle.snapshot().isTerminal());
        assertEquals(JobState.Lifecycle.CANCELLED, handle.snapshot().lifecycle());
    }

    /** 推进事实如实上报：首步推进、预算耗尽按等待上报、终态后报计划完成。 */
    @Test
    public void stepReportsAdvanceFactsFaithfully() throws Exception {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);
        WorkAdvance first = job.step(PlacementJobTest.tickBudget());
        assertEquals("首步跨入编码阶段是推进动作", WorkAdvance.Kind.ADVANCED, first.kind());

        CellWorkBudget spent = PlacementJobTest.tickBudget();
        java.lang.reflect.Field deadline = CellWorkBudget.class.getDeclaredField("deadline");
        deadline.setAccessible(true);
        deadline.setLong(spent, System.nanoTime());
        WorkAdvance waiting = job.step(spent);
        assertEquals(WorkAdvance.Kind.WAITING, waiting.kind());
        assertEquals("预算耗尽必须按预算等待上报", WorkAdvance.Wait.BUDGET, waiting.waiting());

        drive(job);
        assertEquals(JobState.Lifecycle.SUCCEEDED, job.stage());
        assertEquals("终态后推进报计划完成", WorkAdvance.Kind.PLAN_COMPLETE,
            job.step(PlacementJobTest.tickBudget()).kind());
    }

    /** 观察失败必须响亮归因（经 CaptureReadPort 回执逐位携带），不吞成空气或空 cell。 */
    @Test
    public void observationFailureIsLoud() throws Exception {
        StubEnvironment environment = new StubEnvironment();
        Recorder recorder = new Recorder();
        CaptureJob job = new CaptureJob(request(16), 64, () -> false, recorder, environment);
        environment.afterSourceRead = () -> {
            throw new IllegalStateException("injected observation failure");
        };
        drive(job);
        assertEquals("观察失败必须按捕获失败收口", JobState.Lifecycle.FAILED, job.stage());
    }

    /** board 面的捕获工厂：测试工厂用与纯值同选区的协议请求；生产翻译属宿主授权入口职责。 */
    private static BlueprintJobBoard captureBoard(Recorder recorder, StubEnvironment environment) {
        return new BlueprintJobBoard(1, new BlueprintJobBoard.JobFactory() {

            @Override
            public BlueprintJob openCapture(CaptureRequest request) {
                try {
                    return new CaptureJob(request(16), 64, () -> false, recorder, environment);
                } catch (IOException failure) {
                    throw new IllegalStateException(failure);
                }
            }

            @Override
            public BlueprintJob openPlacement(PlacementRequest request) {
                throw new UnsupportedOperationException("捕获用例不走放置提交面");
            }
        });
    }

    private static CaptureRequest captureRequest() {
        return new CaptureRequest(
            RegionBounds.at(0, 0, 0, 16, 16, 16),
            0L,
            0L,
            0L,
            new CaptureOptions(ContentId.parse("qz_architect:capture_job_test"), "capture-job-test"));
    }

    /** 推着真实作业跑到终态；上限只用于防止「永远推进不了」把测试挂死。 */
    private static void drive(CaptureJob job) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        while (!job.stage().isTerminal() && System.nanoTime() < deadline) {
            job.step(PlacementJobTest.tickBudget());
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
        }
        assertTrue("异步作业必须在测试期限内收敛", job.stage().isTerminal());
    }

    /** 起点不对齐 16 的 16³ 请求：世界范围 1..16，横跨区块 0 与 1（cell 会跨块）。 */
    private static Request unalignedRequest() {
        return new Request(
            3L,
            0,
            1,
            0,
            1,
            16,
            15,
            16,
            "qz_architect:capture_job_unaligned",
            "capture-job-unaligned",
            0L,
            0L,
            0L);
    }

    private static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xffffffffL);
    }

    /** 世界最小角远离原点的 16³ 请求：局部坐标仍从 0 起（回归防线用）。 */
    private static Request offsetRequest() {
        return new Request(
            5L,
            0,
            100,
            64,
            100,
            115,
            79,
            115,
            "qz_architect:capture_job_offset",
            "capture-job-offset",
            0L,
            0L,
            0L);
    }

    private static Request request(int size) {
        return new Request(
            1L,
            0,
            0,
            0,
            0,
            size - 1,
            size - 1,
            size - 1,
            "qz_architect:capture_job_test",
            "capture-job-test",
            0L,
            0L,
            0L);
    }
}
