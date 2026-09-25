# SDD 台账 — 计划：docs/superpowers/plans/2026-09-24-blueprint-global-scan-shader.md

基线：448ef08 文档：拆分投影扫描着色实施计划

裁决：使用独立 worktree 执行 — 用户选择原生执行且明确同意隔离 worktree — 保留 main 工作区的既有无关改动。
裁决：shader 与 fallback 共用深度预写 — 规格明确禁止恢复 GL_GREATER 透视通道 — 避免 shader 开关造成空间语义变化。

任务 1：已完成 — PlacementScanContext 与 48 种正交姿态扫描测试通过
任务 2：已完成 — GLSL 1.20 shader 资源、manager、fallback 与 renderer 生命周期接入
任务 3：已完成 — DirectGlGhostBackend 使用正常深度遮挡、shader/fixed-function 共用深度预写
任务 4：已完成 — BlueprintPreviewRenderer 与 PlacementGhostPreview 完成扫描 context、资源重载、world/session 生命周期接入
任务 5：已完成 — 独立审查发现并修复负向扫描 half-offset，回归测试、完整 build 和最终差异检查均通过
任务 6：已完成 — 修复同一 session 内姿态变化的扫描缓存失效，并为 shader 运行时 GL 异常加入 fixed-function 同帧回退与失效 program 释放；已完成本地提交与交付说明

验证记录：
- 修复前新增回归测试按预期在 compileTestJava 失败（缺少 scanCoordinate）
- 修复后定向测试 PlacementScanContextTest：BUILD SUCCESSFUL
- 修复后 gradlew.bat build --no-daemon：BUILD SUCCESSFUL（19 actionable tasks）
- git diff --check：退出码 0
- 独立只读审查：发现 1 个 Important（负向扫描 half-offset），已修复并验证；未发现 Critical
- 第二轮独立审查：发现 2 个 Important（姿态缓存失效、shader 运行时异常无 fallback），均已修复；定向测试与完整 build 通过
- 未运行 runClient* / runServer*，因此尚未完成实机 shader 编译、遮挡和画面验收。
