# 蓝图放置与建造面板重排实施计划

> **面向 agent 执行者：** 必需子技能：使用 subagent-driven-development（推荐）或 executing-plans，按任务逐个实施本计划。步骤用复选框（- [ ]）语法跟踪。

**目标：** 按已确认规格重排交付前放置面板和交付后建造面板，并让服务端运行快照提供真实的策略与动作统计。

**架构：** 保留放置会话与服务端投影的生命周期边界。新增独立的 `BuildActionCounters` 作为动作账，挂在 `RunSnapshot` 上；现有 `RunCounters` 继续表示材料账。服务端在 BUILD 作业中累计动作统计，客户端进度状态接收快照并以信号驱动两个面板。

**技术栈：** Java 8、Forge 1.7.10、Gradle、Qz-UILib SceneNode/Signal、现有二进制 `BlueprintPlacementProtocol`。

**Spec：** `docs/superpowers/specs/2026-09-23-blueprint-panel-redesign-design.md`

## Global Constraints

- 蓝图放下只创建投影，不立即建造。
- `RunCounters` 只表示材料占用与消耗账；动作统计必须使用独立的 `BuildActionCounters`。
- 当前段动作计划只属于当前段，不落盘、不跨段复用、不成为逐格已建账本。
- 材料不足不改变动作类型；统计只观测，不驱动建造决策。
- 不实现完整 B 语义：四操作协议、覆盖规则重构、独立 `REMOVE` 作业、持久化跳过账和持久化逐格账。
- 代码、注释、测试名称和提交说明优先使用中文；代码标识符、路径、协议字段和错误原文保留原文。
- 不运行 `runClient` 或 `runServer`；完成前运行完整 `gradlew.bat test` 和 `gradlew.bat build`。
- 保留主仓库现有用户改动：`.gitignore`、`dependencies.gradle`、`temp/` 和未跟踪文档，不覆盖、不删除。

## Review Focus

- 旧格式或缺少扩展字段的运行快照必须显示“运行统计不可用”，不能把未知读数显示成零；协议扩展不能破坏现有材料账解析。
- 快照乱序、跳号、丢帧时客户端只接受现有修订水位允许的读数，动作统计不能回退到旧作业或旧段。
- 当前段统计和作业累计统计必须分开；段切换不能把上一段的动作数当成当前段计划数。
- 材料不足、区块准备失败和写入失败都保持原动作类型与现有收口流程，面板只更新状态和诊断。
- 放置面板提交中、建造面板移动中、建造终态必须正确禁用互斥操作，避免重复提交或误操作。

---

### 任务 1：增加动作统计协议模型与兼容扩展

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocol.java:2255-2485, 3615-3667`
- 修改：`src/test/java/club/heiqi/qz_architect/client/ProjectionProgressStateTest.java`
- 修改或新增：协议 round-trip 测试所在的现有测试文件；先用 `glob` 定位实际文件，不新建重复协议测试入口。

**接口：**
- 产出：`BuildActionCounters(long skippedAir, long skippedMatched, long skippedOccupied, long placed, long removedThenPlaced, long failed)`；`RunSnapshot.getActionCounters()`；当前段计划状态、计划动作数和策略标志的只读 getter。
- 保留：`RunCounters` 现有构造器、getter、未知值语义和材料账序列化。
- 消费：任务 2 生成的动作统计快照，任务 3 读取新增 getter。

- [ ] **步骤 1：编写会失败的模型与序列化测试**

在现有协议/进度测试中增加：

- 六类动作计数可构造、读取，未知值与零值分开。
- `RunSnapshot` 携带动作账、当前段状态、计划数和策略标志。
- 含扩展数据的 snapshot 编码后解码保持全部字段。
- 缺少扩展数据的旧 snapshot 解码为“动作统计不可用”，材料 `RunCounters` 仍保持原值。

示例断言形态：

```java
assertEquals(3L, decoded.getActionCounters().getSkippedAir());
assertEquals(0L, decoded.getActionCounters().getPlaced());
assertFalse(decoded.hasActionCounters());
```

- [ ] **步骤 2：运行新增测试并确认失败**

运行：`gradlew.bat test --tests *ProjectionProgressStateTest`
预期：因 `BuildActionCounters`、`RunSnapshot.getActionCounters()` 和扩展读写尚不存在而编译失败。

- [ ] **步骤 3：实现最小协议模型**

在 `RunSnapshot` 中增加不可变动作账和段运行信息；动作账未知时使用明确的未知标志或全未知实例，不能使用零代替未知。保持材料账字段原样。

在 `writeRunSnapshot` / `readRunSnapshot` 及 progress payload 的可靠/可丢帧路径中增加可识别的可选扩展。扩展必须有明确的存在标记或版本边界，使没有扩展的旧数据仍能解析；不得改变已有 `RunCounters` 字段顺序和含义。

- [ ] **步骤 4：运行测试并确认通过**

运行：`gradlew.bat test --tests *ProjectionProgressStateTest`
预期：新增 round-trip、未知值和材料账保持不变测试通过。

- [ ] **步骤 5：Commit**

```bash
git add src/main/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocol.java src/test/java
git commit -m "feat: 增加蓝图建造动作统计协议（无对应 issue）"
```

### 任务 2：在服务端 BUILD 作业中累计动作统计

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java:BuildJob` 的作业字段、段准备、APPLY/FINALIZE 和 snapshot 构造路径
- 修改：`src/main/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocol.java` 的 snapshot 工厂调用点
- 测试：`src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java` 或同目录新增动作统计测试

**接口：**
- 消费：任务 1 的 `BuildActionCounters` 和 `RunSnapshot` 构造参数。
- 产出：每次 BUILD 作业从零开始的作业累计动作账；当前段计划数、冻结状态和生效策略快照。

- [ ] **步骤 1：编写服务端动作分类测试**

覆盖：段准备登记空气时增加 `skippedAir`；动态模式按实际执行路径统计；普通放置增加 `placed`；覆盖动作增加 `removedThenPlaced`；匹配/占用跳过进入各自计数；写入失败只增加 `failed` 并沿用既有失败收口；新 BUILD 作业不继承旧作业动作账。

测试必须分别断言作业累计和当前段字段，不能只断言总数。

- [ ] **步骤 2：运行测试确认失败**

运行：`gradlew.bat test --tests *PlacementJobTest`
预期：动作统计字段不存在或仍为默认值，新增断言失败。

- [ ] **步骤 3：实现服务端累计器**

在 `BuildJob` 内持有当前作业动作累计器；在动作计划登记和动作消费的唯一收口点更新对应计数，避免同一原子单元在准备和执行阶段重复计数。段级计划数从当前段计划读取，冻结状态只反映当前段，不写入投影持久化状态。

所有生成 `RunSnapshot` 的路径都携带同一作业动作账、当前段状态、计划数和实际生效的 `segmentActionPlanningEnabled`。

- [ ] **步骤 4：运行服务端测试确认通过**

运行：`gradlew.bat test --tests *PlacementJobTest`
预期：动作分类、作业重置、段边界和失败收口测试通过，原有动态模式测试继续通过。

- [ ] **步骤 5：Commit**

```bash
git add src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java src/test/java
git commit -m "feat: 累计蓝图建造动作运行统计（无对应 issue）"
```

### 任务 3：扩展客户端进度状态与策略读数

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/ProjectionProgressState.java`
- 修改：`src/main/java/club/heiqi/qz_architect/client/ClientBlueprintPlacementController.java:1305-1355`
- 修改：`src/main/java/club/heiqi/qz_architect/client/placement/PlacementStatusKeys.java`
- 测试：`src/test/java/club/heiqi/qz_architect/client/ProjectionProgressStateTest.java`

**接口：**
- 产出：动作统计、段状态、策略状态的只读信号或快照 getter；未知统计文案的状态键。
- 消费：任务 1 的 `RunSnapshot.getActionCounters()` 与扩展存在标志。

- [ ] **步骤 1：编写客户端状态测试**

覆盖：新快照更新动作统计和策略信号；旧快照/缺少扩展时产生“运行统计不可用”；旧作业或旧段的迟到帧不能覆盖当前作业；动作统计未知与零的文案不同；材料账仍由现有读数生成。

- [ ] **步骤 2：运行测试确认失败**

运行：`gradlew.bat test --tests *ProjectionProgressStateTest`
预期：新增 getter、信号和未知状态键尚不存在，编译或断言失败。

- [ ] **步骤 3：实现客户端状态接线**

让 `ProjectionProgressState.receive` 沿用现有 identity、revision、sequence 的接收门禁，并在接受快照时更新动作账和段策略快照。不要在客户端累加动作计数，不要用材料账字段推导动作数。

让 `ClientBlueprintPlacementController` 暴露面板需要的只读信号和刷新入口，保留现有 BUILD 进度文案的材料账语义，新增动作统计文案单独生成。

- [ ] **步骤 4：运行测试确认通过**

运行：`gradlew.bat test --tests *ProjectionProgressStateTest`
预期：乱序、旧作业、未知值和材料账兼容测试全部通过。

- [ ] **步骤 5：Commit**

```bash
git add src/main/java/club/heiqi/qz_architect/client src/test/java
 git commit -m "feat: 接入蓝图建造运行统计状态（无对应 issue）"
```

### 任务 4：重排蓝图放置面板

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/screen/BlueprintPlacementScreen.java`
- 修改：现有放置面板语言资源文件，使用 `glob` 定位对应语言文件
- 测试：现有放置会话/状态测试；若缺少纯状态入口，新增不依赖 MC 渲染的放置面板状态判定类及其测试

**接口：**
- 消费：任务 3 提供的客户端状态信号；现有 `ClientPlacementSession`、`PlacementGhostStats` 和 controller 动作。
- 产出：五区块版式：蓝图摘要、预检结果、位置与姿态、建造策略、提交区。

- [ ] **步骤 1：为区块顺序与状态门禁编写测试**

验证放置面板的 view model 或纯状态判定：`EDITING` 可编辑并可提交；`SUBMITTING` 冻结编辑；`ERROR` 保留输入并允许重试/取消；提交区不包含供料和建造动作。

- [ ] **步骤 2：运行测试确认失败**

运行对应的放置状态测试：`gradlew.bat test --tests *BlueprintPlacement*`
预期：新增版式/状态断言未满足。

- [ ] **步骤 3：按规格重排 SceneNode**

重组现有 `buildPanel` 内容顺序，保持世界预览和右侧编辑栏。把文件/作用域/预检读数放入摘要和预检区；把位置、姿态、步长控件集中到位置与姿态区；把强制放置和跳过选项及只读服务端策略说明集中到策略区；将提交/取消固定到提交区。

从放置面板移除已交付投影的供料、建造和投影移动入口；保留现有会话错误、toast、限额和本地预检语义。策略说明只读，不创建客户端段规划开关。

- [ ] **步骤 4：运行测试确认通过**

运行：`gradlew.bat test --tests *BlueprintPlacement*`
预期：放置状态、动作门禁和现有会话回归测试通过。

- [ ] **步骤 5：Commit**

```bash
git add src/main/java/club/heiqi/qz_architect/client/screen/BlueprintPlacementScreen.java src/main/resources src/test/java
git commit -m "refactor: 重排蓝图放置面板（无对应 issue）"
```

### 任务 5：重排投影建造面板并接入统计

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/screen/ProjectionConsoleScreen.java`
- 修改：`src/main/java/club/heiqi/qz_architect/client/placement/ProjectionConsole.java` 或新增纯 view model（仅在现有职责不足时）
- 修改：现有投影面板语言资源文件
- 测试：`src/test/java/club/heiqi/qz_architect/client/placement/ProjectionConsoleTest.java`、`src/test/java/club/heiqi/qz_architect/client/ProjectionProgressStateTest.java`

**接口：**
- 消费：任务 3 的动作统计、段状态、策略和未知状态信号；现有投影列表、材料快照和操作门禁。
- 产出：投影选择栏、运行摘要卡、动作统计卡、材料区、位置与控制区、终止区。

- [ ] **步骤 1：编写面板 view model 测试**

覆盖：选择的投影决定唯一操作目标；策略显示取服务端快照；动作统计按“当前作业累计/当前段”分栏；统计不可用显示未知而不是零；`MOVING` 只启用确认/取消；`RUNNING` 不允许重复建造；`COMPLETED` 显示最终结果。

- [ ] **步骤 2：运行测试确认失败**

运行：`gradlew.bat test --tests *ProjectionConsoleTest`
预期：新增摘要、统计和状态门禁断言失败。

- [ ] **步骤 3：重组建造面板 SceneNode**

将投影列表置于顶部；把当前投影状态、总体进度和服务端策略放到运行摘要；把动作账与当前段读数放到统计卡；把填充/补充材料集中到材料区；把移动及确认/取消移动集中到位置区；把建造、重试和取消投影放到底部控制区并沿用现有状态门禁。

保留现有投影选择、材料快照、移动确认、防重复建造和终止收口逻辑。所有信号只在快照或语言/资源纪元变化时更新，不在每帧重算本地推测统计。

- [ ] **步骤 4：运行测试确认通过**

运行：`gradlew.bat test --tests *ProjectionConsoleTest`
预期：面板 view model、信号绑定和现有投影控制回归测试通过。

- [ ] **步骤 5：Commit**

```bash
git add src/main/java/club/heiqi/qz_architect/client/screen/ProjectionConsoleScreen.java src/main/java/club/heiqi/qz_architect/client/placement src/main/resources src/test/java
git commit -m "refactor: 重排蓝图建造面板（无对应 issue）"
```

### 任务 6：整分支验证与交付检查

**文件：**
- 无新增生产文件；检查任务 1–5 的完整 diff、提交和工作树。

- [ ] **步骤 1：运行完整测试**

运行：`gradlew.bat test`
预期：全部测试通过，输出 `BUILD SUCCESSFUL`。

- [ ] **步骤 2：运行完整构建**

运行：`gradlew.bat build`
预期：输出 `BUILD SUCCESSFUL`；不运行 `runClient` 或 `runServer`。

- [ ] **步骤 3：执行静态检查**

运行：`git diff HEAD~5 --check` 以及按实际提交数量调整的逐提交 diff 检查；确认无生产代码越界、无协议字段未接线、无语言键缺失。

- [ ] **步骤 4：核对规格验收清单**

逐项核对放置面板五区块、建造面板六区块、动作账与材料账分离、段状态不持久化、未知值不显示为零、状态门禁和完整构建测试。

- [ ] **步骤 5：Commit**

若整分支验证只修复测试或文案接线问题，按具体改动单独提交；验证本身不创建空提交。
