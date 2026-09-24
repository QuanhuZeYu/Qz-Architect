# Qz-Architect 服务端放置执行实施计划

> **面向 agent 执行者：** 必需子技能：使用 subagent-driven-development（推荐）或 executing-plans，按任务逐个实施本计划。步骤用复选框（`- [ ]`）语法跟踪。

**目标：** 将服务端蓝图放置改为以 `WorkUnit` 为边界的单 tick 检验+写入连续执行，并以动态时间预算和公平轮转提高持续吞吐。

**架构：** 保留 `ServerProjectionRegistry` 的 Minecraft 主线程世界写入入口，将现有 `BuildJob` 的全量阶段游标重组为 `PlacementSegment` / `WorkUnit` 推进。纯计算、账本文件 IO 和事件投递可以离开主线程；任何世界、区块、方块状态、TileEntity、材料容器或宿主适配器操作都回到 owner 线程。`JobLifecycle` 继续作为唯一生命周期控制面。

**技术栈：** Java 8 bytecode、Forge 1.7.10/GTNH、现有 `blueprint.job` 生命周期、`ExecutionBudget` / `StageExecutor`、QZBP placement ports、JUnit 4、Gradle `build`。

**Spec：** [2026-09-23-qz-architect-placement-design.md](../specs/2026-09-23-qz-architect-placement-design.md)

## Global Constraints

- Minecraft 主线程是唯一世界写入点；多个 Run 可以轮转推进，但世界写入不能并发。
- `WorkUnit` 的检查和写入必须在同一个 Minecraft 主线程 tick 的连续执行区间完成；若当前预算不足，单元不启动。
- 对不可拆且本身超过预算的宿主操作，不能中断或伪造完成；必须记录超预算观测并执行完整单元。
- BUILD 失败、取消、接管和停机保留已经写入的现场，不做世界回滚。
- 后台线程不得访问 Minecraft 世界、区块、方块状态、TileEntity、材料容器或宿主对象。
- `prepared` 账本不等于 Run `committed`；清理失败必须保留责任并进入 `CLOSING`/`cleanupPending`。
- 不改变容器 NBT 门控、QZBP 解码安全边界和已确认捕获规格的公共作业语义。
- 不修改其他未提交工作树改动；只暂存本计划涉及的文件。

## Review Focus

- 预算不足时工作单元不能先扣材料或写入世界；测试必须观察零世界副作用和零材料扣减。
- 一个不可拆 TileEntity/NBT 操作超过预算时必须完整完成并记录超预算，不能被时间截止强行切断。
- 当前世界在执行前发生变化时，WorkUnit 必须重新基于当前观察判定，不能消费跨 tick 的旧预检快照。
- 世界写入中途失败、取消或停机时，已写现场、材料账本、`prepared` 账本和终态回执必须一致，不能伪造全局原子回滚。
- 多 Run 同时推进时必须公平轮转，迟到进度事件不能覆盖终态，且后台回调不能直接改变生命周期。

---

### 任务 1：建立 WorkUnit 原子边界的失败测试

**文件：**
- 修改：`src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java`
- 新建：`src/test/java/club/heiqi/qz_architect/blueprint/placement/WorkUnitAtomicityTest.java`
- 参考：`src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java`、`src/main/java/club/heiqi/qz_architect/blueprint/job/JobLifecycle.java`

**接口：**
- 消费：现有 `BuildJob.step(ExecutionBudget)`、`PlacementWorkPlan`、`PlacementActionPlan`、`JobLifecycle` 和测试中的 `ShellWorld`/`RecordingModeAdapter`。
- 产出：可证明单个 `WorkUnit` 的检查、材料结算、写入、瞬时验证和账本收口在同一 owner 执行区间完成的行为测试；不改变生产接口。

- [ ] **步骤 1：编写会失败的测试**：在 `WorkUnitAtomicityTest` 增加三类行为测试：预算不足时 `world.writeOrder`、材料扣减和账本写入均为零；预算允许时检查回调和首次世界写入之间没有第二次 `step`；写入失败时已写现场与材料结算记录一致。沿用现有测试替身，不引入生产 Mock 接缝。
- [ ] **步骤 2：运行测试，确认它失败**：运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.placement.WorkUnitAtomicityTest --tests club.heiqi.qz_architect.server.PlacementJobTest`；预期新断言在现有跨阶段推进路径上失败。
- [ ] **步骤 3：暂不修改生产实现**：把失败输出和当前阶段边界记录在测试方法名与断言中，作为后续任务的红灯基线。
- [ ] **步骤 4：重新运行并保存红灯证据**：确认失败来自阶段跨 tick 或半完成路径，而不是测试构造错误。
- [ ] **步骤 5：Commit**：提交仅包含测试基线，提交信息使用 `test: lock placement WorkUnit atomicity boundary`。

### 任务 2：实现确定性 WorkUnit 动作计划与动态成本估计

**文件：**
- 新建：`src/main/java/club/heiqi/qz_architect/blueprint/placement/WorkUnitPlan.java`
- 新建：`src/main/java/club/heiqi/qz_architect/blueprint/placement/WorkUnitCostModel.java`
- 读取：`src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementActionPlan.java`，复用现有动作分类，不改变其公共语义。
- 新建：`src/test/java/club/heiqi/qz_architect/blueprint/placement/WorkUnitPlanTest.java`

**接口：**
- 消费：现有 `WorldSegment`/`SegmentGrid` 的确定性 cell 顺序、`PlacementActionPlan` 动作分类和 `ExecutionBudget` 的时间单位。
- 产出：`WorkUnitPlan` 提供有序动作、目标范围、预计成本和不可拆标记；`WorkUnitCostModel` 提供 `estimate(plan)`、`observe(plan, elapsedNanos)` 和有界历史估计。

- [ ] **步骤 1：编写会失败的测试**：测试相同输入产生相同动作顺序；WorkUnit 不跨 Segment；空气清理、普通方块、组合方块和 TileEntity/NBT 动作不会被拆成违反原子边界的多个计划；无历史数据使用保守估计；观测窗口有界且不会改变动作顺序。
- [ ] **步骤 2：运行测试，确认它失败**：运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.placement.WorkUnitPlanTest`；预期类型或实现尚不存在而失败。
- [ ] **步骤 3：实现最小纯 Java 计划和成本模型**：只处理蓝图/动作数据，不导入 `net.minecraft`；成本模型只决定是否启动和如何切分，不替代当前世界观察。
- [ ] **步骤 4：运行测试，确认通过**：重复同一命令，并额外运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.placement.PlacementPrimitivesTest`。
- [ ] **步骤 5：Commit**：提交计划与成本模型及其行为测试，提交信息使用 `feat: add deterministic placement WorkUnit planning`。

### 任务 3：接通单 tick 检验与写入连续执行

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java` 中现有 `BuildJob` 的阶段推进、材料扣减、世界写入和 `VERIFY` 路径。
- 修改：`src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftPlacementWorldBridge.java`，只复用或补齐已有世界写入端口，不把世界对象带入 `blueprint/**`。
- 修改：`src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java`、`src/test/java/club/heiqi/qz_architect/server/PlacementPlatformWiringTest.java`。

**接口：**
- 消费：任务 2 的 `WorkUnitPlan`/`WorkUnitCostModel`，现有 `PlacementObservationPort`、`PlacementPreparationPort`、`StateInstallPort`、`PropertyRestorePort`、`ComponentApplyPort`、`TargetProbePort`、`PlacementModeAdapter` 和 `MaterialBuffer`。
- 产出：`BuildJob.step(ExecutionBudget)` 在 owner 线程内一次消费并收口一个完整 WorkUnit；预算不足返回未启动；完成后只发布一个一致的进度/账本事实。

- [ ] **步骤 1：扩展失败测试**：在 `PlacementJobTest` 固定检查顺序为当前世界读取→材料准备→首个写入→metadata/NBT→瞬时验证→账本收口；增加预算不足零副作用、写入失败保留现场和 VERIFY warning 不退款测试。
- [ ] **步骤 2：运行测试，确认失败**：运行 `gradlew.bat test --tests club.heiqi.qz_architect.server.PlacementJobTest --tests club.heiqi.qz_architect.server.PlacementPlatformWiringTest`；记录旧阶段游标导致的失败。
- [ ] **步骤 3：实现连续 WorkUnit 执行**：将旧的跨 tick `PREFLIGHT`/`APPLY` 边界收拢到同一 owner 调用；在首个世界副作用前完成账本准备和材料扣减；任何异常都通过既有 `JobLifecycle` 责任路径收口。
- [ ] **步骤 4：运行定点测试**：重复上述命令，确认所有 WorkUnit 行为测试通过，并检查 `blueprint/**` 仍无 Minecraft 依赖。
- [ ] **步骤 5：Commit**：提交单 tick WorkUnit 接入，提交信息使用 `feat: fuse placement preflight and apply per work unit`。

### 任务 4：实现动态时间预算与多 Run 公平轮转

**文件：**
- 新建：`src/main/java/club/heiqi/qz_architect/server/PlacementRunScheduler.java`
- 修改：`src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java` 的 tick 调度接入。
- 新建：`src/test/java/club/heiqi/qz_architect/server/PlacementRunSchedulerTest.java`

**接口：**
- 消费：任务 3 为 `BuildJob` 增加的 `peekNextWorkUnit()`、`step(ExecutionBudget)`、终态/等待状态和任务 2 的成本模型。
- 产出：`PlacementRunScheduler.tick(nowNanos, runBudgetNanos)`；以公平轮转选择可运行 Run，只有预计能完整收口的 WorkUnit 才调用 `BuildJob.step(ExecutionBudget)`。

- [ ] **步骤 1：编写会失败的测试**：测试预算不足不调用 WorkUnit；实际超预算仍收口并更新成本；两个 Run 交替获得推进机会；暂停、等待资源和终态 Run 不占队列；无可运行 Run 不空转。
- [ ] **步骤 2：运行测试，确认失败**：运行 `gradlew.bat test --tests club.heiqi.qz_architect.server.PlacementRunSchedulerTest`；预期调度器类型不存在而失败。
- [ ] **步骤 3：实现调度器**：只在主线程维护轮转队列和预算；后台结果通过 mailbox 回到 owner；不可拆超预算 WorkUnit 记录观测但不被切断。
- [ ] **步骤 4：运行测试，确认通过**：重复测试，并运行 `gradlew.bat test --tests club.heiqi.qz_architect.server.PlacementJobTest`。
- [ ] **步骤 5：Commit**：提交动态预算与公平轮转，提交信息使用 `feat: schedule placement runs by dynamic time budget`。

### 任务 5：接入分段账本、提交水位与清理责任

**文件：**
- 新建：`src/main/java/club/heiqi/qz_architect/server/PlacementSegmentLedger.java`
- 修改：`src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java` 的段推进、停机和恢复路径。
- 修改：`src/main/java/club/heiqi/qz_architect/integration/minecraft/RollbackNoticeStore.java`，仅扩展现有持久责任表达所需字段。
- 修改：`src/test/java/club/heiqi/qz_architect/server/StopConvergenceRetentionTest.java`、`src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java`。

**接口：**
- 消费：Segment/WorkUnit 完成事实、原始状态、`JobLifecycle` responsibilities、现有持久化租约和 `RollbackNoticeStore`。
- 产出：`prepare(segment, unit)`, `commitWatermark(unit)`, `recoverPending()`, `markCleanupPending(diagnostic)`；提交水位只在账本安全落盘后推进。

- [ ] **步骤 1：编写会失败的测试**：覆盖 prepared 不等于 committed、账本落盘失败保留责任、重启不重复已提交单元、未提交账本不能静默成功、清理失败进入 `cleanupPending`。
- [ ] **步骤 2：运行测试，确认失败**：运行 `gradlew.bat test --tests club.heiqi.qz_architect.server.StopConvergenceRetentionTest --tests club.heiqi.qz_architect.server.PlacementJobTest`。
- [ ] **步骤 3：实现账本状态机**：热层保持有界，冷层使用原子临时文件/替换；先落账本再推进水位；任何释放失败保留责任而不是清除登记。
- [ ] **步骤 4：运行测试，确认通过**：重复定点命令，并运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.job.JobLifecycleTest`。
- [ ] **步骤 5：Commit**：提交分段账本与责任恢复，提交信息使用 `feat: persist placement segment responsibilities`。

### 任务 6：统一放置生命周期、快照与网络反馈

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/blueprint/job/JobLifecycle.java`、`JobSnapshot.java`（仅补足放置需要且捕获可复用的事实，不复制第二套控制面）。
- 修改：`src/main/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocol.java`。
- 修改：`src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java` 的事件发布。
- 修改：`src/test/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocolTest.java`、`src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java`。

**接口：**
- 消费：任务 3–5 的 WorkUnit/账本/生命周期事实。
- 产出：`JobSnapshot` 可表达 Run 阶段、WorkUnit 进度、实际写入数、材料结果、VERIFY warning、现场范围和清理责任；可靠事件与可丢进度事件分离，迟到进度不能覆盖终态。

- [ ] **步骤 1：编写会失败的协议和状态测试**：测试 accepted/failed/cancelled/paused/committed/cleanupPending 的编码与解码、可靠事件顺序、迟到进度丢弃和重新查询快照恢复。
- [ ] **步骤 2：运行测试，确认失败**：运行 `gradlew.bat test --tests club.heiqi.qz_architect.network.BlueprintPlacementProtocolTest --tests club.heiqi.qz_architect.server.PlacementJobTest`。
- [ ] **步骤 3：实现最小公共反馈面**：沿用现有协议版本策略；只增加规格明确要求的事实，不把预检计数写成已写入数，不让客户端窗口关闭伪造取消。
- [ ] **步骤 4：运行测试，确认通过**：重复上述命令，并运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.job.JobLifecycleTest`。
- [ ] **步骤 5：Commit**：提交放置快照与协议反馈，提交信息使用 `feat: report placement WorkUnit progress and outcomes`。

### 任务 7：运行完整验证与实机验收准备

**文件：**
- 修改：相关源码/测试中的最近位置注释，仅记录实现后的失败语义、主线程边界和性能观测口径。
- 新建：无；运行态记录交给用户执行的 GTNH 验收，不把未执行的 `runClient`/`runServer` 写成通过。

**接口：**
- 消费：任务 1–6 的全部实现和测试。
- 产出：完整 build、定点测试结果、工作树差异审查和一份面向用户的实机验收清单。

- [ ] **步骤 1：运行定点测试**：执行 `gradlew.bat test --tests club.heiqi.qz_architect.server.PlacementJobTest --tests club.heiqi.qz_architect.server.PlacementRunSchedulerTest --tests club.heiqi.qz_architect.server.StopConvergenceRetentionTest --tests club.heiqi.qz_architect.network.BlueprintPlacementProtocolTest`。
- [ ] **步骤 2：运行完整构建**：执行 `gradlew.bat build --rerun-tasks`；必须确认 BUILD SUCCESSFUL，并核对测试套数、失败数和跳过数。
- [ ] **步骤 3：做静态边界审查**：确认 `blueprint/**` 无 Minecraft/Forge 依赖，后台执行器没有宿主对象调用，世界写入入口仍只有 Minecraft 主线程路径。
- [ ] **步骤 4：检查工作树和提交范围**：只检查本计划相关 diff，保留用户已有 `.gitignore`、`dependencies.gradle`、其他计划、文档和 `temp/` 改动。
- [ ] **步骤 5：Commit**：完整 build 通过后，仅提交本计划剩余的实现/测试/注释文件；提交信息引用可用 issue 编号，当前无 issue 时说明无对应 issue。
- [ ] **步骤 6：交付实机验收表**：列出小蓝图、混合 TileEntity、复杂方块、不可拆超预算目标、多 Run TPS、取消、暂停恢复、材料/权限/边界失败、VERIFY warning 和 cleanupPending 场景；明确哪些必须用户执行。
