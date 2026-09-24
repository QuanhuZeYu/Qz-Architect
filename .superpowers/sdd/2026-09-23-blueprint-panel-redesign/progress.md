# SDD 台账 — 计划：docs/superpowers/plans/2026-09-23-blueprint-panel-redesign.md

## 基线

- 实现 worktree：D:/Code/MC/Qz-Architect/.worktrees/blueprint-panel-redesign
- 分支：codex/blueprint-panel-redesign
- 基线提交：8758533
- 规格：docs/superpowers/specs/2026-09-23-blueprint-panel-redesign-design.md

## 预备检查

- 共享接口：任务 1 产出 BuildActionCounters、RunSnapshot 扩展，任务 2 消费并生成服务端统计，任务 3 消费快照并为任务 4/5 提供客户端状态信号；已按规格确认 RunCounters 保持材料账，动作账独立，旧扩展缺失显示未知。
- 裁决：当前仓库 AGENTS.md 明确实验阶段未发布协议可直接重设计，但规格已要求旧快照缺扩展可解析；本计划按规格保留显式可选扩展，不递增协议版本。错了的代价：若误改固定字段顺序会破坏材料账解析。

## 执行记录

- 裁决：动作统计扩展放在旧 layer 标志之前，使用 0x7F marker + version；旧快照读取 0/1 layer 标志仍可解析，缺扩展映射为 UNKNOWN。错误代价：若无 marker，可靠视图后续字段会被误读。
- 裁决：将 PROGRESS_PAYLOAD_MAX_BYTES 从 160 提升到 256，以容纳固定动作账和段信息扩展；仍保留硬上界与尾随字节拒绝。错误代价：若不提升，服务端真实统计会在编码前被拒绝。
- 任务 1：完成（测试：gradlew.bat test --tests *BlueprintPlacementProtocolTest → 70 tests completed, BUILD SUCCESSFUL；RED 阶段先因缺失 BuildActionCounters/RunSnapshot getter 编译失败）。
- 任务 2：进行中。
