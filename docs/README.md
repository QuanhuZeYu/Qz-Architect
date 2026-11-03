# 维护入口

代码承载实现与局部契约，按下列入口沿生产调用链阅读。跨模块保持三条原则：核心语义独立于宿主；预览、材料与施工共享目标解释；流式工作集有界，宿主操作遵守线程归属。

| 职责 | 源码入口 |
| --- | --- |
| 正式语义与扩展 | [ContentSemantics](../src/main/java/club/heiqi/qz_architect/core/content/ContentSemantics.java)、[ContentRegistry](../src/main/java/club/heiqi/qz_architect/core/content/ContentRegistry.java) |
| 材料解算与有效结果 | [MaterialDemand](../src/main/java/club/heiqi/qz_architect/core/material/MaterialDemand.java)、[MaterialDemandResolver](../src/main/java/club/heiqi/qz_architect/core/material/MaterialDemandResolver.java)、[InstanceDemandSelections](../src/main/java/club/heiqi/qz_architect/platform/forge/InstanceDemandSelections.java) |
| 安装回执、静态／动态执行与存储 | [ConstructionCapability](../src/main/java/club/heiqi/qz_architect/core/construction/ConstructionCapability.java)、[ConstructionExecution](../src/main/java/club/heiqi/qz_architect/core/construction/ConstructionExecution.java)、[CompletionPages](../src/main/java/club/heiqi/qz_architect/storage/construction/CompletionPages.java) |
| 实例选择与显示隔离 | [ClientInstanceWorkspace](../src/main/java/club/heiqi/qz_architect/client/ClientInstanceWorkspace.java)、[InstanceView](../src/main/java/club/heiqi/qz_architect/client/InstanceView.java) |
| 预览生命周期与原版交互 | [PreviewSession](../src/main/java/club/heiqi/qz_architect/client/PreviewSession.java)、[ClientPlacementInteraction](../src/main/java/club/heiqi/qz_architect/client/ClientPlacementInteraction.java) |

使用、存储位置和构建见[项目入口](../README.md)；协作与验收边界见[AGENTS.md](../AGENTS.md)。
