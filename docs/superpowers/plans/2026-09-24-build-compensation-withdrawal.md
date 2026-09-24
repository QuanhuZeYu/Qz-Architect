# 覆盖失败语义收敛实施计划

> **面向 agent 执行者：** 必需子技能：使用 executing-plans（当前会话原生执行）或 subagent-driven-development。步骤用复选框（- [ ]）语法跟踪。

**目标：** 删除覆盖路径的组合单元补偿与回滚承诺，使 force 覆盖失败遵守 BUILD 的“已发生世界变化保留、后续重新匹配”语义。

**架构：** ServerProjectionRegistry.BuildJob 继续负责动态复查、材料账和 BUILD 终态；MinecraftPlacementWorldBridge 只执行逐成员移除并返回本次调用的掉落结果，不保存原子移除快照。覆盖单元安装失败时停止当前单元、保留现场、丢弃未入账的临时掉落，不调用恢复入口。

**技术栈：** Minecraft 1.7.10 Forge/GTNH、Java 8 bytecode、Gradle、JUnit；服务端主线程世界写入。

**Spec：** docs/superpowers/specs/2026-09-24-build-compensation-withdrawal-design.md

## Global Constraints

- 不引入补偿接口、补偿 handle、快照持久化或跨重启恢复。
- 覆盖失败不得恢复旧方块，不得把部分结果伪造成完整成功。
- 任何“失败但可能已经改变世界”的结果不得自动重放同一宿主动作。
- 覆盖单元只有全部蓝图成员安装成功后，才将临时移除掉落计入 MaterialBuffer；失败单元丢弃临时掉落。
- REMOVE 操作的精确匹配清理保持现有语义。
- 不修改主仓库已有未提交文件。

## Review Focus

- 第一个成员已移除、第二个成员安装失败：第一个成员保持空气，失败单元不继续写后续成员。
- 移除成功但安装失败：掉落不计入 MaterialBuffer，下一次 BUILD 从新的世界状态重新判定。
- 移除返回 REJECTED 或 FAILED：停止当前单元，不继续写另一个成员。
- 非 force BUILD 和 REMOVE 不受覆盖清理影响。
- ROLLBACK_FAILED 若仍有其他合法来源则保留，否则删除协议与客户端映射。

---

### 任务 1：删除 Minecraft 适配器的原子快照与回滚实现

**文件：** 修改 src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftPlacementWorldBridge.java；更新 src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java 中原子移除测试。

**产出：** 保留 removeAndCollect(int x, int y, int z) 与 RemovalResult；删除 removeAndCollectAtomic(int[][])、rollbackLastAtomicRemoval()、BlockSnapshot、lastAtomicSnapshots、lastAtomicCoordinates、restoreSnapshots(...)。

- [ ] 先把“第二成员失败后恢复第一成员”改为“第一成员清除后现场保留”的失败语义测试。
- [ ] 运行 cmd.exe /c gradlew.bat test --tests club.heiqi.qz_architect.server.PlacementJobTest，确认旧回滚实现不满足新断言。
- [ ] 删除适配器原子扫描、快照恢复和最近一次回滚状态；保留单格 removeAndCollect 的结果分类。
- [ ] 重跑 PlacementJobTest，确认适配器清理后的编译反馈交给任务 2 处理。
- [ ] 提交：git add 相关适配器和测试；git commit -m "refactor: 移除覆盖补偿快照"。

### 任务 2：把 force 覆盖改为逐成员移除并保留现场

**文件：** 修改 src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java；更新 src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java。

**产出：** BuildJob 不再调用原子移除或回滚方法；当前覆盖单元局部累计掉落，仅在所有成员成功后调用一次 creditRemoval(...)。

- [ ] 增加 force 覆盖部分失败测试：第一个旧方块保持清除，第二个位置保持失败后的实际状态，失败后不继续安装后续成员。
- [ ] 增加掉落不入账测试：覆盖单元失败后 projection.getBuffer() 不增加临时掉落，后续 BUILD 从当前世界重判。
- [ ] 运行 PlacementJobTest，确认旧编排实现因回滚调用或断言不符而失败。
- [ ] 按成员顺序分别调用 removeAndCollect；移除成功的材料只合并到局部 Map。收到 FAILED 或 REJECTED 时停止、settleUnit(..., false)、沿用原有失败状态，不调用恢复方法，不提交临时掉落。
- [ ] 删除 writeMember 中覆盖掉落的即时 credit().commit()；全部成员成功后统一调用 creditRemoval(...)。
- [ ] 重跑 PlacementJobTest，确认覆盖成功、部分失败、掉落账务和既有非 force 路径通过。
- [ ] 提交：git add 相关服务端和测试；git commit -m "fix: 覆盖失败保留世界现场"。

### 任务 3：核对协议状态并清理过时引用

**文件：** 搜索并按需修改 src/main/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocol.java、src/main/java/club/heiqi/qz_architect/client/placement/PlacementStatusKeys.java、src/test/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocolTest.java。

**产出：** 协议和客户端映射不再把覆盖补偿失败当作可产生的 BUILD 结果；REMOVE 与仍合法的失败状态保持不变。

- [ ] 运行 git grep -n ROLLBACK_FAILED -- src/main src/test，分类协议声明、客户端文案、服务端产生点和测试数据。
- [ ] 仅当确认无其他合法来源时删除该码及映射；否则保留协议码并移除覆盖路径引用。
- [ ] 运行 cmd.exe /c gradlew.bat test --tests club.heiqi.qz_architect.network.BlueprintPlacementProtocolTest --tests club.heiqi.qz_architect.server.PlacementJobTest。
- [ ] 只有实际有协议或客户端改动时才提交，提交信息为 refactor: 清理覆盖补偿失败状态。

### 任务 4：整体验证并核对规格覆盖

**文件：** 读取 docs/superpowers/specs/2026-09-24-build-compensation-withdrawal-design.md，验证任务 1–3 的改动。

- [ ] 运行 cmd.exe /c gradlew.bat test、cmd.exe /c gradlew.bat build、git diff --check，全部退出码必须为 0。
- [ ] 搜索 removeAndCollectAtomic、rollbackLastAtomicRemoval、lastAtomicSnapshots、restoreSnapshots；预期无覆盖补偿实现或测试引用。
- [ ] 核对失败后现场保留、失败单元不入账、后续重试重新观测、REMOVE 未改变、没有跨重启补偿凭据。
- [ ] 不为纯验证结果创建空提交；交付时报告测试输出、Git 状态和保留缺口。
