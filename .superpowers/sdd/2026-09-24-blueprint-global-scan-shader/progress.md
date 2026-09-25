# SDD 台账 — 计划：docs/superpowers/plans/2026-09-24-blueprint-global-scan-shader.md

基线：448ef08 文档：拆分投影扫描着色实施计划

裁决：使用独立 worktree 执行 — 用户选择原生执行且明确同意隔离 worktree — 保留 main 工作区的既有无关改动。
裁决：shader 与 fallback 共用深度预写 — 规格明确禁止恢复 GL_GREATER 透视通道 — 避免 shader 开关造成空间语义变化。

任务 1：已完成 — PlacementScanContext 与 48 种正交姿态扫描测试通过
任务 2：已完成 — GLSL 1.20 shader 资源、manager、fallback 与 renderer 生命周期接入
任务 3：已完成 — DirectGlGhostBackend 使用正常深度遮挡、shader/fixed-function 共用深度预写
任务 4：已完成 — BlueprintPreviewRenderer 与 PlacementGhostPreview 完成扫描 context、资源重载、world/session 生命周期接入
任务 5：已完成 — 独立审查发现并修复负向扫描 half-offset，回归测试、完整 build 和最终差异检查均通过
任务 6：代码与构建已完成 — 同一 session 姿态缓存失效与 shader 运行时降级已实现；第三轮发现的 program 残留、dispose 不可重试已局部修复，完整 build 与 diff 检查通过。本轮作为本地增量提交交付，实机与集成测试缺口见下。

验证记录：
- 修复前新增回归测试按预期在 compileTestJava 失败（缺少 scanCoordinate）
- 修复后定向测试 PlacementScanContextTest：BUILD SUCCESSFUL
- 修复后 gradlew.bat build --no-daemon：BUILD SUCCESSFUL（19 actionable tasks）
- git diff --check：退出码 0
- 独立只读审查：发现 1 个 Important（负向扫描 half-offset），已修复并验证；未发现 Critical
- 第二轮独立审查：发现 2 个 Important（姿态缓存失效、shader 运行时异常无 fallback），均已修复；定向测试与完整 build 通过
- 第三轮独立审查：发现恢复 program 失败后 fixed-function 仍可能使用失效 program（Important）、dispose 提前标记已释放（Minor）、姿态测试未覆盖 renderer 缓存（Minor）。
- 修复：降级前显式解绑（disabled 不再阻止解绑）；backend 在 OpenGL20 能力守卫下使用 program 0 绘制固定管线和线框，finally 恢复调用方 program，activeTexture/matrix 独立清理；dispose 若自身仍绑定先解绑，删除成功后才标记 disposed。
- 解绑 program 0 是固定管线建立步骤；该步骤本身失败则不能把重试当作成功，也不能吞掉错误后继续使用残留 shader。
- 验证：首次 build 发现缺失 GL11 import，补齐后 gradlew.bat build --no-daemon 成功（45s，19 actionable tasks）；git diff --check 退出码 0。
- 最终独立复核：未发现 Critical / Important；确认解绑失败属于 fixed-function 建立失败，program 清理与 dispose 重试修复成立。
- 测试取舍：移除重复 factory 的 symmetricBounds 测试；它不能防 renderer 缓存回归。保留 48 种姿态和层中心数学测试；未为生产增加 GL 测试接缝，未执行 GL 故障注入、释放重试和 renderer cache/phase 集成测试。
- 未运行 runClient* / runServer*，因此尚未完成实机 shader 编译、遮挡和画面验收。
