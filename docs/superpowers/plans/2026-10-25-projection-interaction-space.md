# 投影实体空间施工计划

> 使用 executing-plans 在当前会话内逐项实施，最终统一独立评审。

目标：工具统一查询独立逻辑实体空间，范围描边消费同源实体。
架构：纯核心实体/射线/命中结果/空间；客户端读数投影及交互适配；控制器与渲染接入。
技术栈：Java、Minecraft 1.7.10 Forge、既有 UILib。
开发模式：runtime-driven-development。
Spec：[统一规格](../specs/2026-10-25-projection-interaction-space.md)。

## 硬约束

不新增或修改测试，不改依赖、协议、存档与执行事务。blueprint 零平台依赖。复用 UILib，不启动或部署游戏。

## 任务一：纯实体空间（runtime-driven-development）

- [ ] 新建 blueprint/interaction 下 ProjectionEntity、ProjectionRay、ProjectionHit、ProjectionEntitySpace。
- [ ] 接口：ProjectionEntitySpace.replace(Collection<ProjectionEntity>)、entities()、pick(int dimension, ProjectionRay ray, double obstructionDistance)、clear()；pick 返回 ProjectionHit 或 null。
- [ ] 实体记录 ID/维度/锚点/RegionBounds/OrthogonalTransform/ProjectionState；稳定选择最近前向候选，小体积/ID 决胜，内部回退。
- [ ] 用实际执行校核几何，并编译生产代码；不增加测试文件。

## 任务二：同步与工具入口（runtime-driven-development）

- [ ] 新建 client/interaction/ClientProjectionEntities：sync(Object world, View acceptedView)、clear()、space()，只在世界或有效清单变化时翻译。
- [ ] 新建 client/interaction/ClientProjectionInteraction：use(boolean hintOnMiss)，读取实际玩家射线，完整距离世界遮挡查询后向实体空间 pick，命中调用已有选择及 UILib 面板。
- [ ] 修改 ClientBlueprintPlacementController：getProjectionEntities() 提供世界隔离后的已采纳实体空间，原 reset/unregister 边界同步清空。
- [ ] 修改 ClientProxy：空气/方块入口委派服务，移除旧视图拾取实现及旧 ProjectionPicking；不改变其他工具。

## 任务三：同源描边与验证（runtime-driven-development）

- [ ] BlueprintPreviewRenderer 范围描边读取 ProjectionEntity，ProjectionVisibility 复用 RegionBounds 距离判断；逐格渲染保持原职责。
- [ ] 文档导航链接统一规格；执行完整 build 与 diff 检查。
- [ ] 独立评审实体生命周期、旧快照隔离、遮挡与输入分派。完成本地提交与保留双方历史的增量合并，明确实机缺口。

## 审查焦点

无观察授权/逐格预算耗尽 → 仍可交互；原版触及范围外的墙 → 不穿墙；世界替换到下一 tick 前 → 无旧实体；重叠及内部候选 → 稳定 ID；关闭组件 → 不保留旧世界；spec 与代码一致。
