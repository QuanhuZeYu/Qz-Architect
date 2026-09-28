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
- 提交：待本地提交，提交说明：`功能：建立来源观察与内容完整性值`。

任务 2：未开始
任务 3：未开始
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
