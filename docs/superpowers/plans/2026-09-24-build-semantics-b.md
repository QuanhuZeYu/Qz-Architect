# 建造语义 B 实施计划：新增、覆盖与四操作

> **面向 agent 执行者：** 必需子技能：使用 subagent-driven-development（推荐）或 executing-plans，按任务逐个实施本计划。实现前必须重新读取本计划和规格；每个任务完成后先跑任务级测试，再进入下一任务。

**目标：** 在 `skip-occupied` 隔离 worktree 中完成已确认的建造语义 B：新增策略跳过已有不匹配方块并继续，覆盖策略破坏并收取掉落后放置蓝图内容，且四个操作、动态材料账、停因和协议读数保持一致。

**架构：** 服务端 `ServerProjectionRegistry.BuildJob` 继续作为唯一世界语义裁决者；`PlacementActionPlan` 只保存当前段动作计划，跳过在产生 `PendingMaterialDemand` 前决定。覆盖破坏通过现有世界桥和投影 `MaterialBuffer` 完成，客户端仅消费 `RunSnapshot`、`View` 和 `Receipt`，不重新推导世界状态。

**技术栈：** Java 8、Minecraft 1.7.10 Forge/GTNH、Gradle wrapper、JUnit/现有仓库测试夹具、`BlueprintPlacementProtocol` 二进制协议。

**Spec：** `docs/superpowers/specs/2026-09-24-build-semantics-b-confirmed.md`

## 全局约束

- 所有实现和测试只在 `D:/Code/MC/Qz-Architect/.worktrees/skip-occupied` 隔离 worktree 中进行；主仓库的用户改动不得被覆盖、清理或合并。
- 复用现有 `BuildJob`、`PlacementActionPlan`、`MaterialBuffer`、`PendingMaterialDemand`、投影模型、世界桥和 `BlueprintPlacementProtocol`。
- 新增策略跳过必须发生在 `addUnitCost` 和创建 `PendingMaterialDemand` 之前；跳过单元不扣材料、不退款、不写世界。
- 覆盖策略的破坏、掉落收取和再放置属于同一原子建造单元；掉落进入投影容器，不直接进入玩家背包。
- 不把动作账变成持久化逐格账本；当前段结束时释放当前段计划。
- 保持服务器信任边界、BUILD 失败/取消/接管保留现场、CLOSING 责任和材料原子结算。
- 不运行 `runClient` 或 `runServer`；不 push、tag、release 或删除 worktree。
- 完成前运行关键测试、完整 `gradlew.bat test`、完整 `gradlew.bat build` 和 `git diff --check`。

## 预期文件边界

- 修改：`src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java`，承载 BUILD 段准备、动态复查、覆盖写入、四操作生命周期和停因来源。
- 修改：`src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementActionPlan.java`，只在现有动作分类不足以表达原子单元时补充不可变动作信息；不增加逐格持久状态。
- 修改：`src/main/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocol.java`，保持 `RunCounters` 材料账边界，补齐动作账、段状态、计划数和停因的序列化/旧快照未知值语义。
- 修改：`src/main/java/club/heiqi/qz_architect/client/ProjectionProgressState.java`、`src/main/java/club/heiqi/qz_architect/client/screen/ProjectionConsoleScreen.java`、`src/main/java/club/heiqi/qz_architect/client/placement/PlacementStatusKeys.java`，只消费服务端快照并显示三种 BUILD 停因、策略和动作分类。
- 修改：`src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java`，覆盖新增、覆盖、动态复查、材料账、首失败和终态；保留已有诊断测试的真实错误语义。
- 修改或新增：`src/test/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocolTest.java`、`src/test/java/club/heiqi/qz_architect/client/ProjectionProgressStateTest.java`（若仓库当前实际文件名不同，以现有测试目录中的对应协议/进度测试为准），覆盖协议兼容和客户端读数。

## Review Focus

- 新增不匹配目标在材料预检前被登记为 `SKIP_OCCUPIED`，原方块保留，后续单元仍执行。
- 预检和 APPLY 之间世界发生变化时，新增重新跳过、覆盖重新走破坏流程，且不把世界变化误报为权限或材料错误。
- 覆盖破坏掉落只进入投影容器一次；破坏、收取或再放置失败时现场和材料责任符合现有原子规则。
- 组合方块作为一个原子单元处理，不能出现一半跳过、一半写入或重复扣料。
- 三种 BUILD 停因来自服务端真实状态：材料不足、仍有可建失败单元、全部建完；“全段都被新增策略跳过”的状态必须在实现和测试中统一为明确终态。
- 再编辑、取消、移除在 CLOSING、停机、迟到请求和归属校验下不越权、不误写世界、不丢容器材料。

---

### 任务 1：锁定策略、动作和终态边界

**文件：** 检查并按需修改 `ServerProjectionRegistry.java`、`PlacementActionPlan.java`、`BlueprintPlacementProtocol.java`；测试 `PlacementJobTest.java` 和现有协议测试。

**接口：** 消费现有投影策略字段、`BuildJob` 生命周期、`PlacementActionPlan.ActionKind`、`RunCounters` 和 `BuildActionCounters`；产出明确新增/覆盖策略判定入口、三类 BUILD 终态，后续任务只能通过该入口记录动作和结果。

- [x] **步骤 1：编写会失败的行为测试。** 在 `PlacementJobTest` 中固定新增空目标放置、新增匹配目标跳过、新增不匹配目标保留并继续、整段均被跳过四个场景；断言世界、材料账、动作分类和终态，不断言内部临时集合。
- [x] **步骤 2：运行测试确认缺口。** 运行 `gradlew.bat test --tests *PlacementJobTest`；预期新增不匹配场景仍按旧冲突路径失败，或全跳过终态与规格未统一。
- [x] **步骤 3：实现最小策略边界。** 让新增策略对非空气不匹配目标返回 `SKIP_OCCUPIED`，匹配目标保持 `SKIP_MATCHED`；两个分支均在 `addUnitCost` 前结束，不触碰世界和材料账。
- [x] **步骤 4：统一终态。** 把“所有单元都已放置或按新增策略跳过”接到“全部建完”读数；存在材料不足或写入失败单元时保留对应停因。若现有状态名不能直译，只复用已有协议状态并在代码注释中说明映射。
- [x] **步骤 5：运行测试确认通过。** 重跑 `PlacementJobTest` 和协议测试；确认 `RunCounters` 不出现跳过造成的 charged/placed/lost 变化。
- [x] **步骤 6：提交任务增量。** 测试通过后只提交本任务文件；若确无对应 issue，在交付说明中明确原因。

### 任务 2：新增策略段准备与 APPLY 动态复查

**文件：** 修改 `ServerProjectionRegistry.java`；检查 `PlacementActionPlan.java`；测试 `PlacementJobTest.java`。

**接口：** 消费任务 1 的策略入口、现有 `prepareSegment`、`prepareUnit`、`checkEditable`、`addUnitCost`、`writeUnit`；产出新增占用单元只含 `SKIP_OCCUPIED` 的当前段计划，APPLY 前二次检查仍按策略产出同一原子动作。

- [x] **步骤 1：补写失败测试。** 增加预检占用、APPLY 前占用变化、组合方块原子性测试，并断言跳过单元不存在 `PendingMaterialDemand`。
- [x] **步骤 2：运行定向测试确认失败。** 运行 `gradlew.bat test --tests *PlacementJobTest.nonForcedBuildSkipsOccupiedMismatchAndContinues --tests *PlacementJobTest.occupiedMismatchAppearingAfterPreflightIsSkippedAtApply`；至少一个场景应仍走冲突或材料需求路径。
- [x] **步骤 3：重写段准备判定。** 按空气、匹配、占用不匹配、可写顺序判定；新增占用登记动作并继续，覆盖占用留给任务 3；空气快路径只适用于新增策略。
- [x] **步骤 4：加入 APPLY 二次检查。** 在动态模式调用 `writeUnit` 前重新读取世界；新增目标若已占用，记录 `SKIP_OCCUPIED` 并释放单元，不创建需求、不扣料；权限、区块和诊断错误继续走首失败路径。
- [x] **步骤 5：验证组合单元原子性。** 用多方块组合夹具确认任一组成部分不可编辑时整单元跳过或失败，绝不半写入。
- [x] **步骤 6：运行任务级测试。** 运行 `gradlew.bat test --tests *PlacementJobTest`；成功、取消、失败和诊断测试必须保持通过。
- [x] **步骤 7：提交任务增量。** 只提交新增策略段准备和动态复查文件。

### 任务 3：覆盖策略的破坏、掉落和再放置

**文件：** 修改 `ServerProjectionRegistry.java`；检查 `integration/minecraft/MinecraftPlacementWorldBridge.java` 及其现有接口；测试 `PlacementJobTest.java` 和世界桥测试。

**接口：** 消费任务 1 的覆盖判定、任务 2 的原子边界、现有世界桥结果和投影 `MaterialBuffer`；产出覆盖不匹配单元依次完成破坏、掉落入容器、蓝图放置并记录 `REMOVE_THEN_PLACE`，覆盖空气格只清除已有方块。

- [x] **步骤 1：编写失败测试。** 覆盖不匹配方块必须清除旧方块、掉落进入投影容器、蓝图方块出现、动作账只有一次 `REMOVE_THEN_PLACE`；覆盖空气格只清除目标方块。
- [x] **步骤 2：编写失败责任测试。** 分别模拟破坏失败、掉落收取失败、再放置失败；断言不重复扣料、不直接发给玩家、已写现场保留且首失败可诊断。
- [x] **步骤 3：运行定向测试确认失败。** 运行 `gradlew.bat test --tests *PlacementJobTest`；覆盖场景应尚未完成或仍按新增冲突路径处理。
- [x] **步骤 4：实现覆盖原子流程。** 使用现有世界桥破坏并读取掉落，先写入投影容器，再执行蓝图放置；阶段失败沿首失败和材料原子结算路径退出。
- [x] **步骤 5：处理覆盖空气快路径。** 蓝图空气格目标为空则跳过，非空则按移除动作清除并收取掉落，不产生蓝图材料需求。
- [x] **步骤 6：运行定向测试。** 重跑 `PlacementJobTest` 和世界桥测试，确认动作计数、容器余额和失败现场一致。
- [x] **步骤 7：提交任务增量。** 只提交覆盖流程和测试。

### 任务 4：动态材料账、BUILD 停因和协议/UI 读数

**文件：** 修改 `ServerProjectionRegistry.java`、`network/BlueprintPlacementProtocol.java`、`client/ProjectionProgressState.java`、`client/screen/ProjectionConsoleScreen.java`、`client/placement/PlacementStatusKeys.java`；测试协议编解码、进度状态和面板。

**接口：** 消费服务端 `RunSnapshot`、`RunCounters`、`BuildActionCounters`、`SegmentPlanState` 和现有 `Status`/`RunOutcome`；产出服务端真实停因和动作账，旧快照扩展字段为未知，客户端只读取字段。

- [x] **步骤 1：编写协议失败测试。** 编解码带动作账、段状态和计划数的快照；解码旧载荷时扩展字段为 UNKNOWN；`RunCounters` 不含跳过计数。
- [x] **步骤 2：编写停因和 UI 状态测试。** 三种服务端快照分别映射材料不足、仍有格建不了、全部建完；未知扩展不得显示为零。
- [x] **步骤 3：运行定向测试确认失败。** 运行协议、进度和面板测试，记录字段缺失、旧载荷长度或状态映射失败。
- [x] **步骤 4：实现服务端来源。** BUILD 收尾根据动态需求余额、未完成动作和首失败状态生成停因；跳过只进入 `BuildActionCounters`。
- [x] **步骤 5：实现协议兼容。** 按现有版本/长度方式读写扩展；旧快照的动作账、段状态和计划数保持未知，不能填零。
- [x] **步骤 6：实现客户端消费。** 更新进度状态、面板文本和动作分类显示；客户端不扫描世界或从材料数推导停因。
- [x] **步骤 7：运行定向测试并提交。** 重跑协议、进度、面板和 `PlacementJobTest`，通过后只提交账务、协议和客户端文件。

### 任务 5：再编辑、取消、移除及生命周期边界

**文件：** 修改 `ServerProjectionRegistry.java`；检查 `BlueprintPlacementProtocol.java`、`ClientBlueprintPlacementController.java`、`ProjectionProgressState.java`；测试操作、生命周期、协议请求和客户端状态。

**接口：** 消费现有 `Operation.BUILD`、`Operation.REEDIT`、`Operation.CANCEL`、`Operation.REMOVE`、归属校验、`CLOSING` 和容器结算接口；产出再编辑重新提交门槛、取消无世界写入并返还容器、移除只清理仍匹配蓝图内容并结算所得。

- [x] **步骤 1：编写再编辑失败测试。** 改变位置/姿态后旧世界不动、投影变为未提交；未重新提交时 BUILD 被拒绝，重新提交后从新位置计算，进度和已用于建造读数归零而容器材料保留。
- [x] **步骤 2：编写取消和移除失败测试。** 取消不写世界且返还容器材料；移除清理匹配方块、保留不匹配方块，并把掉落与容器材料一起结算给玩家。
- [x] **步骤 3：编写边界测试。** 覆盖 CLOSING、停机恢复、迟到操作、非归属玩家和重复 requestId；无越权、无重复结算、无迟到写入。
- [x] **步骤 4：运行定向测试确认缺口。** 运行现有操作和生命周期测试，按真实失败位置补实现。
- [x] **步骤 5：实现再编辑提交门槛。** 清除旧运行计划和进度但保留容器；位置/姿态写入服务端投影后，只有新的提交完成才允许 BUILD。
- [x] **步骤 6：实现取消和移除结算。** 取消沿现有终结责任路径执行并跳过世界写入；移除逐原子单元检查当前世界仍匹配蓝图后再清除和结算。
- [x] **步骤 7：运行任务级测试并提交。** 重跑操作、生命周期、协议和 `PlacementJobTest`，通过后只提交四操作和生命周期文件。

### 任务 6：整合、独立评审与交付验证

**文件：** 检查本计划列出的全部源码和测试文件；不新增 B 语义无关的重构文件。

**接口：** 消费任务 1—5 的测试结果、Git 差异和规格验收矩阵；产出可审查的本地分支增量、完整验证证据和未覆盖限制清单。

- [x] **步骤 1：清点实验改动。** 逐段检查当前 `ServerProjectionRegistry.java` 和 `PlacementJobTest.java` 的未提交改动；删除或重写不能由规格和测试解释的实验代码，保留用户文档和 worktree。
- [x] **步骤 2：运行关键回归。** 运行 `gradlew.bat test --tests *PlacementJobTest`、协议测试、进度状态测试和面板测试；失败时先定位根因再改动。
- [x] **步骤 3：运行完整测试。** 执行 `gradlew.bat test`，失败则修复后从失败测试开始复跑并再次执行完整测试。
- [x] **步骤 4：运行完整构建。** 执行 `gradlew.bat build`；单测通过不替代构建通过。
- [x] **步骤 5：检查差异。** 执行 `git diff --check` 和 `git status --short`；确认没有修改主仓库、删除用户文件或生成不应交付的产物。
- [x] **步骤 6：逐条核对验收矩阵。** 将规格第 46—57 行每项对应到测试名称、服务端路径和协议/UI读数；明确“全跳过终态”的状态名和证据。
- [x] **步骤 7：请求独立代码评审。** 使用 `requesting-code-review`，重点检查 Review Focus 六项、服务器信任边界、材料原子结算和旧快照兼容。
- [x] **步骤 8：根据评审修正并复验。** 每次修正后至少重跑受影响测试、完整 `test`、完整 `build` 和 `git diff --check`。
- [x] **步骤 9：完成本地交付。** 只提交已验证本地增量；不 push、tag、release，不删除 worktree；交付说明区分规格、实现、测试和运行态验证。

## 已知保留缺口

- 本计划完成后仍保留宿主事务的完整 TileEntity/NBT 原子恢复、REMOVE 完整结果重放和平台级交付/删档失败重试测试；这些超出当前计划实现边界，按用户决定暂不设计。
- REMOVE 清理数量不并入 BUILD 的 `BuildActionCounters` 或 `RunCounters`，避免污染材料账；客户端继续消费服务端现有 REMOVE 终态语义。

## 计划自检记录

- 规格目标、不变量、策略矩阵、四操作、三停因、协议边界和验收矩阵均已分别落到任务 1—5，任务 6 逐条核对。
- 计划没有把 `SKIP_OCCUPIED` 当作材料账，也没有把当前段计划当作持久逐格账本。
- 每个任务都有真实文件边界、输入/输出接口、失败测试、预期反馈、最小实现和验证命令。
- “全跳过终态”是任务 1 必须由现有状态语义和规格验收统一的实现决策，不是未定义的占位任务。
- 计划执行前仍需用户审阅并选择 `subagent-driven-development` 或 `executing-plans`；本次规划工作不开始代码实现。
