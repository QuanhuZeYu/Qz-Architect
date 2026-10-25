# Qz-Architect 文档导航

当前生产实现采用从零重构的通用语义、PNG 卡片、实例与作业模型。旧版源码、接口和被替代的过程文档由 Git 历史保存，不能用旧实现说明约束当前架构。

## 使用与接入

- [根 README](../README.md)：使用入口、构建和运行依赖。
- [功能现状](使用文档/功能现状.md)：已接入能力与明确限制。
- [内容贡献者接入](使用文档/内容贡献者接入.md)：捕获、语义、外观与建造职责。
- [人工验证](实机验证-实例预览与扫描.md)：由用户执行的真实链路步骤。

## 现行设计

从[通用语义与作业逻辑网络](superpowers/specs/2026-10-02-rebuild-semantic-logic-network-design.md)进入相关专题。裁定按明确业务决定的先后解释，文件日期和整理时间不产生新的业务规则。

- 内容：[存储](superpowers/specs/2026-10-02-rebuild-content-storage-design.md)、[捕获](superpowers/specs/2026-10-02-rebuild-content-capture-design.md)、[贡献契约](superpowers/specs/2026-10-02-rebuild-content-contract-design.md)。
- 实例：[内容同步](superpowers/specs/2026-10-02-rebuild-blueprint-entity-content-sync-design.md)、[调整](superpowers/specs/2026-10-02-rebuild-blueprint-entity-adjustment-design.md)、[操作请求](superpowers/specs/2026-10-02-rebuild-instance-request-sync-design.md)。
- 作业：[建造](superpowers/specs/2026-10-02-rebuild-construction-design.md)、[适配能力](superpowers/specs/2026-10-02-rebuild-construction-adapter-design.md)、[调度](superpowers/specs/2026-10-02-rebuild-job-scheduling-design.md)、[恢复](superpowers/specs/2026-10-02-rebuild-job-recovery-design.md)。
- 客户端：[传输与蓝图库](superpowers/specs/2026-10-02-rebuild-content-transfer-design.md)、[预览](superpowers/specs/2026-10-02-rebuild-preview-design.md)、[交互与 UI](superpowers/specs/2026-10-02-rebuild-client-ui-design.md)、[世界点选](superpowers/specs/2026-10-02-rebuild-world-interaction-design.md)。

职责和实现意图写在最近的源码注释；旧实施清单只证明当时进度，实际能力与验证范围以当前代码和原始反馈为准。协作与授权边界见[AGENTS](../AGENTS.md)。
