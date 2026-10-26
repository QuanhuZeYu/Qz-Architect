# Qz-Architect 文档导航

[单人工具闭环](superpowers/specs/2026-10-26-singleplayer-tools-design.md)是当前唯一工具合同：捕获 → 单库保存 → 浏览 → 放置预览实例。建造暂缓；旧多人 UI、传输、请求同步及调整规格已移除。其余专题只维护跨模块原则，不扩张当前入口。

## 使用与接入

- [根 README](../README.md)：使用入口与构建依赖。
- [功能现状](使用文档/功能现状.md)：本轮范围及验证缺口。
- [内容贡献者接入](使用文档/内容贡献者接入.md)：语义、捕获与外观职责。
- [人工验证](实机验证-实例预览与扫描.md)：当前闭环的短步骤，尚非验收结果。

## 通用原则

- [高层逻辑网络](superpowers/specs/2026-10-02-rebuild-semantic-logic-network-design.md)：职责、内容语义与错误边界。
- 内容：[存储](superpowers/specs/2026-10-02-rebuild-content-storage-design.md)、[捕获](superpowers/specs/2026-10-02-rebuild-content-capture-design.md)、[贡献契约](superpowers/specs/2026-10-02-rebuild-content-contract-design.md)。
- 运行：[流水线与格式组织](superpowers/specs/2026-10-02-rebuild-first-milestone-design.md)、[调度](superpowers/specs/2026-10-02-rebuild-job-scheduling-design.md)、[只读预览](superpowers/specs/2026-10-02-rebuild-preview-design.md)。

## 暂缓专题

[建造](superpowers/specs/2026-10-02-rebuild-construction-design.md)、[建造适配](superpowers/specs/2026-10-02-rebuild-construction-adapter-design.md)与[作业恢复](superpowers/specs/2026-10-02-rebuild-job-recovery-design.md)保留既有业务原则，待明确恢复该范围时再核对，不约束本轮单人实例文件与工具。

当前施工顺序见[单人实施计划](superpowers/plans/2026-10-26-singleplayer-tools.md)。职责与实现意图写在最近的源码注释，不另积累过程报告。授权策略仍见[AGENTS](../AGENTS.md)。
