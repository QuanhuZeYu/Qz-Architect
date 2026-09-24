# 蓝图三面板重设计实施计划

> **面向 agent 执行者：** 必需子技能：使用 `subagent-driven-development`（推荐）或 `executing-plans`，按任务逐个实施本计划。步骤用复选框（`- [ ]`）语法跟踪。

**目标：** 将蓝图浏览/选择、蓝图放置编辑和投影建造控制台重做为一条阶段边界清晰、状态由事实驱动的混合式工作流。

**架构：** 复用现有 `ClientBlueprintPlacementController`、`ProjectionProgressState`、`BlueprintPlacementProtocol.RunSnapshot` 和 Qz-UILib scene/Signal/PaintCommand 能力。先建立三面板共享的阶段对象栏、主工作区和底部操作栏，再分别实现浏览工作台、放置编辑器和建造监控台；服务端快照与可靠回执是建造状态的唯一事实来源。

**技术栈：** Minecraft 1.7.10 Forge、Java 8 bytecode、Jabel、Gradle、Qz-UILib scene/layout/Signal/PaintCommand、现有客户端 placement controller 与 network protocol。

**Spec：** `docs/superpowers/specs/2026-09-24-blueprint-panels-redesign-v2-design.md`

## Global Constraints

- 三类面板共享顶部对象栏、中部主工作区和底部主操作栏，但每个面板只承担一个阶段主任务。
- 浏览面板只负责搜索、筛选、预览和蓝图管理；放置面板只负责未提交会话的空间编辑与投影提交；建造控制台只负责已存在投影的作业监控和控制。
- 客户端按钮只发送意图；进度、动作统计、材料账和失败结果来自客户端信号、服务端快照或可靠回执，不根据按钮点击推算结果。
- 建造失败必须表达已经发生的世界变化被保留，下一次 BUILD 或再编辑从当前世界重新观测；不得引入补偿、世界快照、回滚承诺或暗示组合单元全成全恢复的文案。
- 使用 Qz-UILib scene/layout/Signal/PaintCommand 和通用控件，不直连原版 GUI 渲染实现。
- 不重新定义 BUILD、REMOVE、材料结算、覆盖失败服务端语义，不新增 wire 兼容层或发布迁移层。
- 不假定固定分辨率、字体、语言、主题或资源包文本长度；尺寸、行高、列宽和按钮状态必须有动态失效通道。
- 保留仓库现有用户改动；只暂存本任务文件。不得执行 `runClient`、`runServer`、push、tag、release、删除 worktree 或删除分支。

## 文件结构

- `src/main/java/club/heiqi/qz_architect/client/screen/BlueprintBrowserScreen.java`：浏览工作台的三栏布局、选择态、空态/过期态和主操作栏。
- `src/main/java/club/heiqi/qz_architect/client/screen/BlueprintPlacementScreen.java`：世界预览主区、空间编辑栏、提交摘要和编辑生命周期。
- `src/main/java/club/heiqi/qz_architect/client/screen/ProjectionConsoleScreen.java`：投影队列、作业主状态、材料与诊断栏、动态控制栏。
- `src/main/java/club/heiqi/qz_architect/client/ClientBlueprintPlacementController.java`：面板间对象交接、显式当前投影选择、快照驱动的状态信号与动作门禁。
- `src/main/java/club/heiqi/qz_architect/client/ProjectionProgressState.java`：复用并补齐快照派生读数，保持可靠/可丢事件与过期语义。
- `src/main/java/club/heiqi/qz_architect/client/placement/PlacementStatusKeys.java`、`src/main/java/club/heiqi/qz_architect/client/placement/PlacementFailureText.java`：阶段、阻塞、失败现场和下一步动作的纯文案映射。
- `src/main/resources/assets/qz_architect/lang/zh_CN.lang`、`src/main/resources/assets/qz_architect/lang/en_US.lang`：三面板的新标题、状态、动作、诊断和窄布局文案。
- `src/test/java/club/heiqi/qz_architect/client/placement/ClientPlacementFilesAndSessionTest.java`、`src/test/java/club/heiqi/qz_architect/client/placement/PlacementStatusKeysTest.java`、`src/test/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocolTest.java`：对象交接、状态门禁、快照字段和文案语义验证；不为像素布局写快照测试。

## Review Focus

- 列表刷新失败后仍显示旧列表时，批量删除和移动必须禁用，并明确告诉用户列表可能过期。
- 放置提交失败时，位置、姿态和策略编辑现场必须保留，不能跳回浏览面板或伪造投影已创建。
- 服务端快照只携带未知动作统计或段计划扩展时，界面必须显示“未统计/未知”，不能显示为 0。
- 建造失败发生在覆盖单元部分世界写入之后时，界面必须显示现场保留和重新观测语义，不能显示恢复或回滚。
- 移动中、终结中、等待材料和关闭中状态下，底部控制栏只能出现当前生命周期允许的动作。

## 任务 1：建立共享面板阶段模型与测试 seam

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/ClientBlueprintPlacementController.java`（现有投影选择、progress 信号和动作入口附近）
- 修改：`src/main/java/club/heiqi/qz_architect/client/ProjectionProgressState.java`（已有 `reading()`、动作统计和段计划派生接口附近）
- 修改：`src/main/java/club/heiqi/qz_architect/client/placement/PlacementStatusKeys.java`、`PlacementFailureText.java`
- 测试：`src/test/java/club/heiqi/qz_architect/client/placement/PlacementStatusKeysTest.java`、`src/test/java/club/heiqi/qz_architect/client/placement/ClientPlacementFilesAndSessionTest.java`

**接口：**
- 消费：现有 `View getProjectionView()`、`RunSnapshot getPlacementProgress()`、`ProjectionProgressState.actionCounters()`、`segmentPlanState()`、`segmentPlannedActions()` 和 `segmentActionPlanningEnabled()`。
- 产出：定义可供三个 screen 使用的阶段/阻塞派生方法，至少包括 `PlacementPanelStage stageOf(View, RunSnapshot)`、`PlacementPanelBlocker blockerOf(RunSnapshot, ResultDetail)`、`boolean canStartBuild(ProjectionReadout)`、`boolean canRetryBuild(RunSnapshot)`、`boolean canMoveProjection(ProjectionReadout)`；方法只做状态判断，不发送网络动作。

- [ ] **步骤 1：先写状态派生测试**：覆盖空投影、空闲投影、BUILD 等待材料、BUILD 部分失败、移动中、CLOSING 和完成快照；断言阶段与允许动作集合，不断言具体像素或完整文案。
- [ ] **步骤 2：运行测试确认缺少阶段 API 或断言失败**：运行 `cmd.exe /c gradlew.bat test --tests '*PlacementStatusKeysTest' --tests '*ClientPlacementFilesAndSessionTest'`；预期新测试因类型/方法不存在或行为尚未实现而失败。
- [ ] **步骤 3：实现最小阶段模型**：在客户端 placement 包内放置纯状态判断；对未知快照保持 `UNKNOWN`，不把未知计数转换为 0；沿用现有 `ProjectionState`、`RunPhase`、`RunWait` 和 `ResultDetail`。
- [ ] **步骤 4：补齐失败现场文案映射**：为“已保留世界现场、下一次从当前世界重新观测”提供独立语言键，不复用回滚或恢复语义。
- [ ] **步骤 5：运行目标测试确认通过**：同一 Gradle 命令必须通过。
- [ ] **步骤 6：Commit**：`git add` 仅暂存本任务修改的客户端状态与测试文件，提交信息使用 `feat: 增加三面板阶段状态模型`。

## 任务 2：重做蓝图浏览/选择工作台

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/screen/BlueprintBrowserScreen.java`，重点替换 `BrowserSurface.buildPanel()`、工具栏和行选择接线。
- 修改：`src/main/resources/assets/qz_architect/lang/zh_CN.lang`、`en_US.lang`。
- 测试：`src/test/java/club/heiqi/qz_architect/client/placement/ClientPlacementFilesAndSessionTest.java`、新建 `src/test/java/club/heiqi/qz_architect/client/placement/BlueprintBrowserStateTest.java`；只测试筛选、选择和刷新失败门禁。

**接口：**
- 消费：任务 1 的蓝图选择引用和 `PlacementPanelStage` 无关的浏览状态；现有 `BlueprintEntryFilter.apply(...)`、`BrowserSurface.updateEntries(...)`、`markListingFailed()`、`clearSelection()`。
- 产出：浏览面板向现有 controller 发送单一 `openPlacement(selectedEntry)` 意图；管理动作继续使用既有复制、重命名、移动分组、删除入口，过期列表时批量破坏性动作返回禁用信号。

- [ ] **步骤 1：写浏览状态测试**：覆盖无蓝图、筛选无结果、单选预览、列表刷新失败保留旧结果且禁用批量删除/移动；测试只断言状态和入口可用性。
- [ ] **步骤 2：运行目标测试确认失败**：运行 `cmd.exe /c gradlew.bat test --tests '*BlueprintBrowserStateTest' --tests '*ClientPlacementFilesAndSessionTest'`。
- [ ] **步骤 3：重排 `buildPanel()`**：左侧来源与筛选，中部列表，右侧选中蓝图预览；把名称、尺寸、更新时间、分组作为行的识别信息；没有选中项时右栏挂载引导空态。
- [ ] **步骤 4：重排底部操作栏**：主按钮只做“打开并放置”，刷新为次按钮，复制/重命名/移动分组/删除按选择状态启用；删除保持独立危险样式与确认路径。
- [ ] **步骤 5：接入动态布局**：使用 UILib 的 scene/layout 和字体度量派生列宽、行高、列表可视行数；窄窗口时先隐藏低频管理动作，再保证列表与打开按钮可用。
- [ ] **步骤 6：补齐中英文资源并运行测试**：所有新语言键在 `zh_CN.lang` 与 `en_US.lang` 成对存在；目标测试通过。
- [ ] **步骤 7：Commit**：只提交浏览面板、语言资源和本任务测试，提交信息使用 `feat: 重排蓝图浏览工作台`。

## 任务 3：重做蓝图放置编辑器

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/screen/BlueprintPlacementScreen.java`，重点替换 `PlacementSurface.buildPanel()`、提交区和编辑状态显示。
- 修改：`src/main/java/club/heiqi/qz_architect/client/ClientBlueprintPlacementController.java`，只补齐提交中/成功/失败信号和 `openPlacement` 的交接，不改变服务端 placement 语义。
- 修改：`src/main/resources/assets/qz_architect/lang/zh_CN.lang`、`en_US.lang`。
- 测试：`src/test/java/club/heiqi/qz_architect/client/PlacementEditGateStructureTest.java`、`src/test/java/club/heiqi/qz_architect/client/placement/PlacementOpenFailureTest.java`。

**接口：**
- 消费：现有 `ClientPlacementSession` 的位置/姿态/策略信号、`PlacementGhostStats`、`refresh(session, statusKey)`、`refreshLimit()` 和 controller 的提交动作。
- 产出：screen 只触发 `submitPlacement()`、`cancelPlacement()`、`resetLocalEdits()`；显示 `PlacementGhostStats` 为本地预检，显示提交状态为 `EDITING`、`SUBMITTING`、`SUBMITTED` 或 `SUBMIT_FAILED`。

- [ ] **步骤 1：写提交生命周期测试**：断言提交中冻结编辑入口并禁止重复提交；提交失败保留会话；提交成功产出投影引用入口；本地预检文字明确不是服务端结果。
- [ ] **步骤 2：运行目标测试确认失败**：运行 `cmd.exe /c gradlew.bat test --tests '*PlacementEditGateStructureTest' --tests '*PlacementOpenFailureTest'`。
- [ ] **步骤 3：实现左侧世界预览主区**：保持现有 Ghost 渲染接线；把锚点、边界、当前层和本地预检标记放入主工作区，不把预览事实写成服务端结果。
- [ ] **步骤 4：实现右侧空间编辑栏**：按蓝图摘要、锚点/移动、旋转/姿态、层轴/方向、交付策略顺序组织；策略解释使用 `force`、`skip occupied` 的实际语义，服务端限制只读展示。
- [ ] **步骤 5：实现固定底部提交栏**：显示提交摘要；主按钮提交投影，次按钮撤销本地修改，辅助按钮取消放置；提交中冻结编辑信号。
- [ ] **步骤 6：补齐中英文资源并运行目标测试**：验证新增键成对存在，目标测试通过。
- [ ] **步骤 7：Commit**：只提交放置面板、controller 接线、语言资源和本任务测试，提交信息使用 `feat: 重排蓝图放置编辑器`。

## 任务 4：重做投影建造监控台

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/screen/ProjectionConsoleScreen.java`，重点替换 `ConsoleSurface.buildPanel()`、列表行、材料区和 `actions()`。
- 修改：`src/main/java/club/heiqi/qz_architect/client/ClientBlueprintPlacementController.java`，补齐显式当前投影选择、服务端快照派生状态和控制动作门禁。
- 修改：`src/main/java/club/heiqi/qz_architect/client/ProjectionProgressState.java`，只在缺少派生读数时补充接口，不改变乱序、跳号、过期和可靠回执采纳规则。
- 修改：`src/main/resources/assets/qz_architect/lang/zh_CN.lang`、`en_US.lang`。
- 测试：`src/test/java/club/heiqi/qz_architect/client/placement/PlacementStatusKeysTest.java`、`src/test/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocolTest.java`、新建 `src/test/java/club/heiqi/qz_architect/client/placement/ProjectionConsoleStateTest.java`；测试控制栏门禁和未知读数。

**接口：**
- 消费：`View.getProjections()`、`ProjectionReadout.getRun()`、`RunSnapshot` 的 `RunCounters`、`BuildActionCounters`、`SegmentPlanState`、`RunWait`、`ResultDetail`，以及任务 1 的阶段/阻塞判断。
- 产出：控制台根据选中投影的服务端快照显示状态，并只发出 `buildProjection()`、`supplyProjection(SupplyMode)`、`reeditProjection()`、`beginMove()`、`submitMove()`、`cancelMove()`、`cancelProjection()` 等既有意图；不在 screen 内累计或推导建造结果。

- [ ] **步骤 1：写控制台状态测试**：覆盖空闲、建造中、等待材料、部分失败、完成、移动中和关闭中；断言队列状态、主状态卡和底部合法动作集合。
- [ ] **步骤 2：写失败现场与未知计数测试**：快照含失败详情且动作统计为未知时，断言显示失败现场语义和“未统计”，不显示 0、恢复或回滚。
- [ ] **步骤 3：运行目标测试确认失败**：运行 `cmd.exe /c gradlew.bat test --tests '*ProjectionConsoleStateTest' --tests '*PlacementStatusKeysTest' --tests '*BlueprintPlacementProtocolTest'`。
- [ ] **步骤 4：重排控制台主区**：左栏投影队列，中栏作业主状态卡，右栏材料与诊断；选中行是唯一操作目标。
- [ ] **步骤 5：实现状态卡**：材料不足列出缺料并把补充/重试作为主动作；仍有方块无法建造时显示失败原因与范围，并提供重新观测/再编辑/移除匹配内容；建造中分开展示总体进度、当前段和最近动作；完成显示后续动作。
- [ ] **步骤 6：实现材料和诊断栏**：材料槽、需求、已供给和待补充集中显示；供料按钮与建造/编辑按钮分组；失败详情和策略说明可展开且不抢主状态。
- [ ] **步骤 7：实现动态控制栏和危险区**：按阶段只挂载合法动作；移动中只保留确认移动/取消移动；取消投影单独放在危险区域。
- [ ] **步骤 8：接入快照驱动刷新并补齐中英文资源**：保留 `ProjectionProgressState` 的可靠/可丢事件语义；语言和资源代际变化只触发必要重算。
- [ ] **步骤 9：运行目标测试并 Commit**：目标测试通过后只提交建造控制台、controller/state 接线、语言资源和本任务测试，提交信息使用 `feat: 重排投影建造监控台`。

## 任务 5：三面板交接与响应式验证

**文件：**
- 修改：`src/main/java/club/heiqi/qz_architect/client/screen/BlueprintBrowserScreen.java`、`BlueprintPlacementScreen.java`、`ProjectionConsoleScreen.java`，仅处理共享对象栏、阶段返回和窗口尺寸失效接线。
- 修改：`src/main/java/club/heiqi/qz_architect/client/ClientBlueprintPlacementController.java`，统一面板间蓝图引用、投影引用和最新 `View`/`RunSnapshot` 的刷新入口。
- 测试：`src/test/java/club/heiqi/qz_architect/client/placement/ClientPlacementFilesAndSessionTest.java`、`PlacementOpenFailureTest.java`、`PlacementStatusKeysTest.java`、新建 `src/test/java/club/heiqi/qz_architect/client/placement/BlueprintPanelHandoffTest.java`。

**接口：**
- 消费：三个面板任务产出的对象栏、阶段状态和控制动作接口。
- 产出：浏览 -> 放置 -> 建造的单向对象交接；关闭再打开面板后从最新 controller/view 快照重建，不依赖上一个 screen 的局部缓存。

- [ ] **步骤 1：写交接测试**：选中蓝图进入放置、提交成功进入投影、提交失败留在放置、关闭建造台后重新打开恢复最新服务端状态。
- [ ] **步骤 2：运行目标测试确认失败**：运行 `cmd.exe /c gradlew.bat test --tests '*BlueprintPanelHandoffTest' --tests '*ClientPlacementFilesAndSessionTest' --tests '*PlacementOpenFailureTest'`。
- [ ] **步骤 3：实现统一对象栏和返回行为**：每个面板显示当前对象与阶段；返回只回到上一个合法阶段，不复制另一面板的编辑状态。
- [ ] **步骤 4：实现窄窗口降级**：三栏无法同时容纳时按主工作区、当前对象摘要、低频诊断/管理动作的优先级转为顺序区域或折叠区；不使用固定宽度硬挤文本。
- [ ] **步骤 5：运行目标测试并 Commit**：目标测试通过后只提交交接、响应式接线和本任务测试，提交信息使用 `feat: 接通三面板工作流`。

## 任务 6：全量验证与交付审查

**文件：**
- 检查：以上所有实现文件、测试文件、`zh_CN.lang`、`en_US.lang`。
- 不新增生产文件，除非前序任务发现现有文件职责无法承载且在实现前记录具体原因。

- [ ] **步骤 1：运行面板相关测试**：`cmd.exe /c gradlew.bat test --tests '*Placement*' --tests '*Projection*' --tests '*Blueprint*'`；逐个调查失败，不跳过无关失败。
- [ ] **步骤 2：运行完整测试**：`cmd.exe /c gradlew.bat test`；只在所有失败被解释并修复后继续。
- [ ] **步骤 3：运行完整构建**：`cmd.exe /c gradlew.bat build`；禁止启动 `runClient` 或 `runServer`。
- [ ] **步骤 4：检查差异与工作区**：运行 `git diff --check`、`git status --short` 和 `git diff --stat HEAD`，并逐条检查本计划列出的实现文件与测试文件；确认没有覆盖用户既有改动，没有新增回滚/补偿语义，没有误改协议版本。
- [ ] **步骤 5：按 `requesting-code-review` 做整分支审查**：重点检查阶段边界、服务端事实驱动、失败现场文案、未知计数、生命周期门禁和 UILib 复用。
- [ ] **步骤 6：只在用户选择的集成方式下整理提交**：不 push、不 tag、不 release、不删除 worktree；交付说明如实列出未执行的运行态验证。
