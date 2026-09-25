# 空气快路径：段级动作预规划实施计划

> **面向 agent 执行者：** 必需子技能：使用 `executing-plans` 或 `subagent-driven-development`，按任务逐个实施本计划。步骤用复选框跟踪。

**目标：** 在不修改投影语义、材料账和协议的前提下，默认在段准备阶段规划动作，并让当前段后续阶段直接消费这份计划，减少重复的蓝图解析和世界读取。

**架构：** `PlacementCursorSource` 暴露变换后坐标对应的静态空气事实。`BuildJob.prepareSegment` 读取当前段的蓝图与世界，生成一个只活在当前段的 `PlacementActionPlan`。`APPLY`、`FINALIZE`、`NOTIFY` 等后续阶段执行计划；服务端配置保留现有动态判定路径作为备用模式。

**技术栈：** Java 8 bytecode（Jabel）、Minecraft 1.7.10、Forge 10.13.4.1614、JUnit 4、现有 Gradle/GTNH 构建链。

**Spec：**
- [功能落点文档](../../规划/建造语义修订-功能落点-2026-09-23.md) 的 A 节（已由用户逐节确认）
- [顶层需求文档](../../规划/建造语义修订-跳过与建造策略-2026-09-23.md) 第十节（空气快路径的性能目标与覆盖模式边界）

## Global Constraints

- A 不修改 `CubicCell`、`Projection`、投影协议、材料账和持久化格式。
- `blueprint/**` 保持零 `net.minecraft` / `net.minecraftforge` 依赖；平台事实继续通过既有端口进入。
- 动作计划只保存当前段执行计划，不落盘、不跨段复用、不记录逐格已建账。
- 段准备完成后，本段不重新读取世界，也不重新规划；世界变化在下一段或下一次建造时发现。
- 材料不足不改变已经规划的动作类型；仍走现有材料预留、停顿和结算流程。
- `BUILD` 和 `REMOVE` 使用段级动作计划；`PREPARE_DEMAND` 只临时使用分类逻辑，不把计划传给后续 `BUILD`。
- 默认启用段级动作预规划；服务端配置可以切回当前的原子单元动态判定路径。配置变化只影响新开始的段或新 run，不改正在执行的动作计划。
- 不自动运行 `runClient` / `runServer`；实机验证由用户执行。
- 代码改动完成后运行目标仓完整 `build`；失败就继续修复并重跑。
- 提交若执行，提交信息注明本仓无对应 issue；只暂存本计划涉及的文件。

## Review Focus

- **空气短路不能误伤覆盖模式**：蓝图空气在覆盖模式下代表“清空目标”，必须生成清理动作，不能生成 `SKIP_AIR`；由任务 3 的 `PlacementJobTest` 覆盖。
- **组合方块不能拆成两次动作**：锚点和伙伴必须由一个原子动作共同处理，不能重复收费或只写一半；由任务 2 的动作计划测试和任务 3 的 `PlacementJobTest` 覆盖。
- **段冻结必须真的停止后续世界读取**：准备后改变替身世界，后续阶段仍执行原计划，不得重新调用目标探测；由任务 3 的冻结测试覆盖。
- **材料不足不能把 `PLACE` 改成跳过**：材料不足只停止本轮，动作计划语义保持不变；由任务 3 的现有材料停顿回归测试覆盖。
- **备用动态模式必须仍能读取变化**：配置切回动态模式后，后续原子单元继续走现有动态判定；由任务 3 的模式开关回归测试覆盖。

---

### 任务 1：扩展游标空气事实接口并建立动作值对象

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementCursorSource.java`
- 修改：`src/main/java/club/heiqi/qz_architect/blueprint/placement/ScopedPlacementCursor.java`
- 修改：`src/main/java/club/heiqi/qz_architect/integration/minecraft/TransformedPlacementCursor.java`
- 新建：`src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementActionPlan.java`
- 修改测试：`src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java`、`StopConvergenceRetentionTest.java`、`PlacementPlatformWiringTest.java` 中的 `PlacementCursorSource` 替身
- 新建测试：`src/test/java/club/heiqi/qz_architect/blueprint/placement/PlacementActionPlanTest.java`

**接口：**
- 消费：现有 `PlacementCursorSource.get(long)`、`ScopedPlacementCursor.get(long)`、`ScopedPlacementCursor.sourceIndex(long)` 的域映射。
- 产出：`PlacementCursorSource.isEmpty(long) throws IOException`；`ScopedPlacementCursor.isEmpty(long) throws IOException`；`PlacementActionPlan` 的动作类型、原子单元动作登记和按域内索引查询接口。

- [ ] **步骤 1：先写空气接口失败测试**

在 `PlacementJobTest` 的 `FakeCursor` 和一个最小 `PlacementCursorSource` 替身中增加空气数据；测试 `ScopedPlacementCursor.isEmpty(index)` 将作用域索引转换为源索引，并返回源的空气事实。测试还要断言非法索引沿用现有 `IndexOutOfBoundsException` 语义。

- [ ] **步骤 2：运行接口测试，确认失败**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.server.PlacementJobTest --tests club.heiqi.qz_architect.server.StopConvergenceRetentionTest --tests club.heiqi.qz_architect.server.PlacementPlatformWiringTest`
预期：编译失败，原因是新增的 `isEmpty(long)` 尚未由生产接口和替身实现。

- [ ] **步骤 3：实现游标空气接口**

在 `PlacementCursorSource` 增加 `isEmpty(long)` 契约；`ScopedPlacementCursor` 用已有 `sourceIndex(long)` 转交；`TransformedPlacementCursor` 沿用现有坐标逆变换，但只读取 `BlueprintState` 的空状态，不构造 `BlueprintContent`、不解析组件、不走平台方块解析。同步更新所有仓内替身，保持它们的 `get(long)` 与空气结果一致。

- [ ] **步骤 4：实现 `PlacementActionPlan`**

在 `blueprint/placement` 新建段级值对象。它至少要提供：
- `ActionKind`：`SKIP_AIR`、`SKIP_MATCHED`、`SKIP_OCCUPIED`、`PLACE`、`REMOVE_THEN_PLACE`、`REMOVE_MATCHED`。
- 普通单格动作登记与查询。
- 原子单元动作登记：锚点和伙伴共享一条动作，伙伴不能产生第二条动作。
- 计划完成后只读；段释放后由 `BuildJob` 丢弃，不提供持久化方法。

- [ ] **步骤 5：为值对象写测试并确认通过**

在 `PlacementActionPlanTest` 覆盖：普通动作按索引查询、同一原子单元的伙伴不会重复登记、计划完成后不能继续修改、非法索引被拒绝、计划不暴露可变内部集合。

运行：`gradlew.bat test --tests club.heiqi.qz_architect.blueprint.placement.PlacementActionPlanTest --tests club.heiqi.qz_architect.server.PlacementJobTest`
预期：PASS。

- [ ] **步骤 6：提交任务 1**

只暂存任务 1 的生产文件和测试文件，提交：`feat: add placement air facts and segment action plan (no issue)`。

### 任务 2：接入服务端执行模式配置

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/integration/QzArchitectConfigSchema.java`
- 修改：`src/main/java/club/heiqi/qz_architect/integration/ServerPlacementConfig.java`
- 新建测试：`src/test/java/club/heiqi/qz_architect/integration/ServerPlacementConfigTest.java`

**接口：**
- 消费：现有 `QzArchitectConfigSchema` 的整数键声明、`QzArchitectConfigBootstrap.longValue(String)`、`ServerPlacementConfig.reload()`。
- 产出：一个运行态 getter，例如 `ServerPlacementConfig.isSegmentActionPlanningEnabled()`；默认值为启用段级预规划；非法或缺失配置回落默认值。

- [ ] **步骤 1：先写配置行为失败测试**

测试默认值为启用；测试合法的 0/1 配置值能切换 getter；测试缺失或越界值回落默认值。测试只验证配置层的运行态快照，不启动 Minecraft 实例。

- [ ] **步骤 2：运行配置测试，确认失败**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.integration.ServerPlacementConfigTest`
预期：测试编译失败或 getter 不存在。

- [ ] **步骤 3：实现配置键和运行态读取**

沿用本仓现有整数配置模式新增一个 0/1 键，默认值代表段级动作预规划。`reload()` 读取一次运行态值；不要新增独立的布尔配置 API，不要改变现有配置读取和非法值回落规则。当前运行中的 `BuildJob` 在开始当前段时取一次模式，配置变化不重写已经生成的动作计划。

- [ ] **步骤 4：运行配置测试，确认通过**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.integration.ServerPlacementConfigTest`
预期：PASS。

- [ ] **步骤 5：提交任务 2**

只暂存配置生产文件和测试文件，提交：`feat: add placement action planning mode switch (no issue)`。

### 任务 3：让 `BuildJob` 生成并消费冻结动作计划

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java`
- 修改测试：`src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java`
- 视编译结果同步修改：`src/test/java/club/heiqi/qz_architect/server/PlacementPlatformWiringTest.java`、`StopConvergenceRetentionTest.java`

**接口：**
- 消费：任务 1 的 `PlacementActionPlan`、`PlacementCursorSource.isEmpty(long)`；任务 2 的 `ServerPlacementConfig.isSegmentActionPlanningEnabled()`。
- 产出：`BuildJob` 在段准备阶段创建当前段计划；后续阶段按当前段域内索引和原子锚点读取计划；动态模式继续走现有逐原子单元判定路径。

- [ ] **步骤 1：先写冻结计划失败测试**

在 `PlacementJobTest` 增加一个可计数的游标和世界观察替身：
- 预检阶段记录空气判断、蓝图读取和目标读取次数，并生成一个包含空气、已匹配、需要放置和组合单元的段。
- 预检完成后修改替身世界的目标结果。
- 继续推进 `APPLY`、`FINALIZE`、`NOTIFY`，断言后续阶段消费原计划，不再次调用目标探测，也不再次解析已规划动作。
- 断言组合单元只产生一条动作，不重复收费、不单独处理伙伴。

- [ ] **步骤 2：运行冻结测试，确认失败**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.server.PlacementJobTest`
预期：新断言失败，当前执行仍会在后续阶段重新取槽位或读取目标。

- [ ] **步骤 3：在 `prepareSegment` 生成计划**

在当前段初始化时清理上一段计划。段准备逐格读取蓝图空气事实、目标匹配事实、支持性和组合单元关系；按当前 `Purpose` 与当前投影策略生成动作。动作必须按原子单元登记，伙伴格只引用锚点动作。

`PREPARE_DEMAND` 可以使用同一套分类分支计算需求，但段结束后释放临时计划；不能把它交给之后新建的 `BUILD`。材料预留失败时保留既有停顿和结算路径，不把 `PLACE` 改成跳过。

- [ ] **步骤 4：让后续阶段消费计划**

在 `APPLY`、`FINALIZE`、`NOTIFY` 和对应的清理路径中，先按当前段计划取得动作。冻结模式下不重新调用目标探测来改变动作，不重新调用游标解析来决定动作；世界写入失败仍走现有失败、现场保留和回滚/结算逻辑。

`REMOVE` 使用 `REMOVE_MATCHED` 等清理动作；`BUILD` 使用 `PLACE`、`REMOVE_THEN_PLACE` 和跳过动作。不要在本任务加入新的投影账本，也不要改变 `Projection`、协议和材料账。

- [ ] **步骤 5：保留动态备用路径**

当配置切回动态模式时，沿用现有逐原子单元读取和目标判定路径。写一个回归测试：在两个原子单元之间改变替身世界或策略来源，动态模式能读取新结果；冻结模式则继续执行段准备时的动作。这个开关只改变执行路径，不改变 `Placement` 的业务语义。

- [ ] **步骤 6：覆盖四类边界测试**

在 `PlacementJobTest` 固定以下行为：
- 新增模式的空气格生成 `SKIP_AIR`，不读世界，不写世界。
- 覆盖模式的空气格不能生成 `SKIP_AIR`；目标有方块时生成清理后放置动作。
- 已匹配目标生成 `SKIP_MATCHED`，不扣材料。
- 新增模式的占用目标生成 `SKIP_OCCUPIED`，不进入材料需求。
- 材料不足时 `PLACE` 动作不改成跳过，作业按现有材料停因停止。
- 段准备后目标被替身改变，冻结模式仍执行原计划；下一次新建作业重新观察。

- [ ] **步骤 7：运行放置回归测试**

运行：`gradlew.bat test --tests club.heiqi.qz_architect.server.PlacementJobTest --tests club.heiqi.qz_architect.server.PlacementPlatformWiringTest --tests club.heiqi.qz_architect.server.StopConvergenceRetentionTest`
预期：PASS，且既有失败、停机、材料结算测试不改变结果。

- [ ] **步骤 8：提交任务 3**

只暂存 `ServerProjectionRegistry.java` 及相关测试文件，提交：`perf: preplan placement segment actions (no issue)`。

### 任务 4：完整验证和基线记录

**文件：**
- 修改：如有必要，在 `ServerProjectionRegistry.java`、`PlacementCursorSource.java` 或 `PlacementActionPlan.java` 补充职责边界和冻结语义注释。
- 测量记录：不新增长期文档；把一次性测量留在执行回报中。

- [ ] **步骤 1：运行完整测试**

运行：`gradlew.bat test`
预期：所有仓内测试通过。

- [ ] **步骤 2：运行完整构建**

运行：`gradlew.bat build`
预期：构建成功；不运行 `runClient` 或 `runServer`。

- [ ] **步骤 3：检查变更边界**

检查 `git diff` 和 `git status`：确认只包含 A 的源码、测试、配置和必要注释；`dependencies.gradle` 与 `temp/` 的既有改动不被暂存、不被覆盖。

- [ ] **步骤 4：记录未覆盖范围**

在交付说明中明确：未执行实机运行；未验证真实 Minecraft 世界中的帧耗时；已验证的范围是纯 JVM 放置作业、配置切换、动作冻结和现有回归链。

- [ ] **步骤 5：最终提交**

若前面任务已分别提交，最后只提交仍未提交的 A 文件；提交信息注明本仓无对应 issue。不要提交 B 的任何代码或未确认文档结论。