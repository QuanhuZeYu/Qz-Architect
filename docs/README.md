# 维护入口

核心语义独立于宿主；预览、材料与施工共享目标解释；流式工作集保持有界，宿主操作遵守所属线程。

| 职责 | 源码入口 |
| --- | --- |
| 正式语义与扩展 | [ContentSemantics](../src/main/java/club/heiqi/qz_architect/core/content/ContentSemantics.java)、[ContentSemanticsProvider](../src/main/java/club/heiqi/qz_architect/core/content/ContentSemanticsProvider.java)、[ContentRegistry](../src/main/java/club/heiqi/qz_architect/core/content/ContentRegistry.java) |
| 方向与姿态 | [SpatialState](../src/main/java/club/heiqi/qz_architect/core/space/SpatialState.java)、[SpatialTransform](../src/main/java/club/heiqi/qz_architect/core/space/SpatialTransform.java) |
| 材料与库存 | [MaterialDemandResolver](../src/main/java/club/heiqi/qz_architect/core/material/MaterialDemandResolver.java)、[InventoryMaterialDemand](../src/main/java/club/heiqi/qz_architect/core/material/InventoryMaterialDemand.java)、[InventoryConstruction](../src/main/java/club/heiqi/qz_architect/core/construction/InventoryConstruction.java) |
| 静态／动态施工与进度 | [ConstructionCapability](../src/main/java/club/heiqi/qz_architect/core/construction/ConstructionCapability.java)、[ConstructionExecution](../src/main/java/club/heiqi/qz_architect/core/construction/ConstructionExecution.java)、[CompletionPages](../src/main/java/club/heiqi/qz_architect/storage/construction/CompletionPages.java) |
| 二进制与 PNG 流式存储 | [BodyReader](../src/main/java/club/heiqi/qz_architect/storage/binary/BodyReader.java)、[BodyWriter](../src/main/java/club/heiqi/qz_architect/storage/binary/BodyWriter.java)、[PngCardReader](../src/main/java/club/heiqi/qz_architect/storage/png/PngCardReader.java) |

构建与消费见[项目入口](../README.md)，协作边界见[AGENTS.md](../AGENTS.md)。
