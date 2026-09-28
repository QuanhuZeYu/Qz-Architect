# SDD 台账 — 计划：D:/Code/MC/Qz-Architect/.worktrees/vanilla-adapters/docs/superpowers/plans/2026-09-27-hud-source-fluids-live-holograms.md

基线：7ea9202 文档：提交统一 HUD、源流体与动态全息实施计划

裁决：保留计划中的中文“任务 N”标题，手动生成简报和台账 — 执行脚本只匹配英文“Task N”，自动路径会把有效任务误报为不存在；错了的代价：需手动维护简报提取，但不改写已评审计划。

## 任务 1：已完成

- 失败测试：先运行任务一新增的 `BlueprintContentTest` 与 `CaptureCompletenessTest`，在生产类型尚未实现时由 `compileTestJava` 失败，报告 `EnvironmentManifest`、`SourceManifest`、`CaptureCompleteness`、`CaptureIgnoreReason`、`CaptureCell`、`ConversionResult` 等符号缺失，共 49 个符号错误；判定为契约缺失红灯。
- 最小实现：新增不可变 `EnvironmentManifest`、`SourceManifest`、`ObservedContent`、`blueprint.model.ConversionResult`、`CaptureCell`、`CaptureObservation`、`CaptureCompleteness`、`CaptureIgnoreReason`；扩展 `BlueprintContent` 的 `EMPTY`、`CONTENT`、`UNKNOWN` 值语义、来源代、完整性、组件所有权和 `FAILED` 原始 cause；`ComponentData` 的 payload 保持防御复制。
- 捕获接入：`Blueprint` 保留不可变 `SourceManifest`；`DenseBlueprintCellSource` 暴露固定来源代的 `observationPort`；`LocalCaptureReadPort` 可拒绝跨代内容；`ObservationResult`、`CaptureObservation` 和 `CaptureCell` 暴露来源代与诊断文本；未观察、忽略、未知内容不折叠为空。
- 兼容裁决：保留现有 `blueprint.adapter.ConversionResult`，不删除、不把两个包的类型隐式互换；新语义在 `blueprint.model.ConversionResult` 独立提供 `original()` 和 `failed(original, cause)`，后续适配器迁移任务再显式接入。
- 裁决：`CaptureObservation` 对全未观察快照使用 `SourceManifest.unknown()`，对含已观察内容的单次快照校验所有来源字段完全相等 — 这样不会用 `null` 表示未知来源，也不会把不同环境或捕获代混入同一快照；错了的代价：调用方必须在跨环境合并前重新建立捕获快照。
- 失败修复：第一次 GREEN 编译反馈缺少 `CaptureObservation` 的 `SourceManifest` import；补充唯一缺失 import 后复跑通过。
- 筛选测试：`gradlew.bat test --tests club.heiqi.qz_architect.blueprint.model.BlueprintContentTest --tests club.heiqi.qz_architect.blueprint.capture.CaptureCompletenessTest --tests club.heiqi.qz_architect.server.CaptureJobTest --tests club.heiqi.qz_architect.integration.minecraft.CaptureRecoveryInspectorTest` — `BUILD SUCCESSFUL`。
- 完整验证：`gradlew.bat build` — `BUILD SUCCESSFUL`；`git diff --check` — 通过；`blueprint/**` 平台导入检查 — `0` 条 `net.minecraft` / `net.minecraftforge` import。
- 提交：`8629db7`，提交说明：`功能：建立来源观察与内容完整性值`。

## 任务 2：已完成

- 失败测试：先运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.inventory.InventoryContentsTest --tests club.heiqi.qz_architect.blueprint.projection.InventoryTransferTest`，在库存槽位、编码器、交付责任类型尚未实现时由 `compileTestJava` 失败，报告 39 个缺失符号；判定为生产契约缺失红灯。
- 最小实现：新增不可变 `InventoryContents`/`Slot`，显式区分 `EMPTY`、`PRESENT`、`UNOBSERVED`，拒绝重复槽位、非正数量并用 `Math.addExact` 拒绝总量溢出；新增 `InventoryComponentCodec` 的 inventory `VERSION=0` 编码，使用稳定槽位 ID、显式槽位标签、数量和显式 `StateValue` wire 标签，未知组件 schema 只保留原始 schema/payload，不递归解释物品包。
- 责任契约：新增 `TransferKey`、`InventoryAction`、`SettlementState`、`InventoryTransfer` 和 `InventoryEffect`；`charged = delivered + noEffect + unknown`，交付与回收分离，只有无效果证明可一次性领取退款，未知效果进入持久 `SETTLING`，`RESERVED` 取消产生全额可领取责任。
- 测试覆盖：重复槽位、非正 `PRESENT`、`long` 溢出、`EMPTY`/`UNOBSERVED` 区分、v0 编解码稳定往返、重复 `beginAttempt`、重复/超额回执、交付 3 个后剩余 2 个无效果只退款一次、`RESERVED` 取消、未知效果结算和重复回放拒绝、`DELIVERY`/`RECLAIM` 映射分离。
- 筛选测试：`gradlew.bat test --tests club.heiqi.qz_architect.blueprint.inventory.InventoryContentsTest --tests club.heiqi.qz_architect.blueprint.inventory.InventoryTransferTest` — `BUILD SUCCESSFUL`。
- 完整验证：`gradlew.bat build` — `BUILD SUCCESSFUL`；`git diff --check` — 通过；`blueprint/**` 平台导入检查 — `0` 条 `net.minecraft` / `net.minecraftforge` import。
- 裁决：槽位快照按 `ContentId` 规范排序后冻结，避免编码顺序影响身份；未知效果的重复持久回放通过已结算状态拒绝，不会重复增加退款。
- 提交：已完成独立本地提交，提交说明：`功能：定义库存语义与交付责任`。

## 任务 3：已完成

- 失败测试：先运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.adapter.AdapterSupportTest --tests club.heiqi.qz_architect.blueprint.adapter.ContentMigrationTest`，在适配器声明、字段所有权和迁移契约尚未实现时由 `compileTestJava` 失败，报告 17 个缺失符号；判定为契约缺失红灯。
- 最小实现：新增 `AdapterSupport`、`ContentOwnership`、`ContentMigration`；版本 matcher 使用调用方提供的原始字符串 `Comparator`，字段所有权防止跨组件重复认领并隔离 `archiveOnly`，候选链只有 `UNCLAIMED` 可继续，`LOSSY`、`UNSUPPORTED`、`FAILED` 均保留并停止。
- 快照接入：`ContributionDescriptor` 保留旧构造器并增加适配范围、所有权和迁移绑定；`ContributionRegistry` 支持按来源/目标 `EnvironmentManifest` 冻结和失效；`RuleSnapshot` 增加 `UNSUPPORTED_ENVIRONMENT`、环境代、`contractVersion`、字段所有权和适配范围身份；Minecraft 规则层增加显式迁移候选链入口，继续保留旧 `blueprint.adapter.ConversionResult` 边界。
- 回归修复：完整构建首次暴露旧测试夹具会反射清空新增非 `final` 环境字段，旧无参 `freeze()` 因此把 `null` 传入 `assemble`；无参 `freeze()`/`invalidate()` 现在只在兼容回落路径使用 `EnvironmentManifest.unknown()`，显式带参入口仍拒绝 `null`。
- 筛选测试：`gradlew.bat test --tests club.heiqi.qz_architect.blueprint.adapter.AdapterSupportTest --tests club.heiqi.qz_architect.blueprint.adapter.ContentMigrationTest --tests club.heiqi.qz_architect.server.CapturePlatformWiringTest --tests club.heiqi.qz_architect.server.PlacementJobTest --tests club.heiqi.qz_architect.server.StopConvergenceRetentionTest` — `BUILD SUCCESSFUL`。
- 完整验证：`gradlew.bat build` — `BUILD SUCCESSFUL`；`git diff --check` 和 `blueprint/**` 平台导入检查随后执行。
- 裁决：旧快照对象继续保留旧来源/目标环境和语义身份；适配器声明只用于候选筛选，选择到真实绑定后再次复核来源、目标和 schema；缺失或拒绝的迁移结果不降级为空气或可执行结果。
- 提交：待提交，提交说明：`功能：声明适配范围并接入语义迁移`。

任务 4：未开始
任务 5：未开始
任务 6：未开始
任务 7：未开始
任务 8：未开始
任务 9：未开始
任务 10：未开始
任务 11：未开始
任务 12：未开始
任务 13：未开始
任务 14：未开始
任务 15：未开始
任务 16：未开始
