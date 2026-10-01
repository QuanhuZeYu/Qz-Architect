# 适配器契约收口：已认可设计暂存

## 状态与范围

- 这是跨轮恢复用的任务笔记，不是完整规格、实现计划或现行生产契约。
- 记录时间：2026-10-01。只读核对基线：`main / 6c41ba60da6866038c0f5a8f6985d2d0cb24c8c6`；记录前工作树干净。
- 目标：保留 `Definition -> Catalog -> indexed bundle -> RuleSnapshot` 装配主干，收口安全裁决和状态表示，使原版适配器能供后续模组参考。
- 用户已认可兼容边界、设计第 1 节与第 2 节；第 3 节尚未认可。此处只保存已认可内容，不推进实现。

## 已认可：兼容边界

- 使用新语义 schema：`qz_architect:vanilla_1_7_10_block_state@1`。
- 当前适配器不再接纳旧 `@0` 裸 `qz_architect:metadata` 状态；已有旧格式蓝图需要重新捕获。
- 不保留旧格式迁移层、兼容读或双版本正常处理路径。
- 这是内容状态 schema 决策，不授权更改网络 wire 协议版本、QZBP 文件格式或发布策略。

## 已认可：第 1 节，安全裁决边界

最终容器判定：

```text
finalContainer =
    ContainerGateAdapters.isContainer(block, metadata)
    || selected CLASSIFY result
```

- `ContainerGateAdapters` 是不可被取消的保守安全门；`CLASSIFY` 只能增加容器语义，不能取消已有门控。
- `MinecraftContentRules.isContainer()` 是唯一的最终判定入口。
- 有效目标准备、放置准备、生存模式 NBT 保留逻辑，以及需要容器事实的材料需求和恢复策略，统一消费最终判定。
- 不改变内容适配器注册方式，不要求第三方复制原版容器名单。
- 核心回归：高优先级 `CLASSIFY=false`、安全门为 `true` 时，最终仍按容器处理，生存模式不得保留其 block entity NBT。

## 已认可：第 2 节，统一语义状态表示

- `@1` 只保存命名语义属性，不保存裸 `qz_architect:metadata`。
- `capture(source, metadata)` 将原版 metadata 转为语义状态。
- `resolve(state)` 只接纳该身份完整、合法的语义状态，并反向得到唯一 metadata。
- `transform(state, transform)` 通过语义解释和重新捕获输出语义状态，不产生裸 metadata。
- 未知 metadata、未知 token、属性数量或类型错误、附加属性均拒绝；不在 `MetadataStateFamily` 中保留旧表示分支。
- `tallgrass` 必须显式具有 `variant`，不保留无属性状态默认解释为枯灌木的例外。

状态族职责：

- 零态族只处理确实只有 metadata `0` 的身份，不声明变体。
- 变体族以声明式 `ContentId + metadata -> token` 及反向表处理多变体身份；讨论范围包括草丛、羊毛、木板、玻璃、地毯、树叶、花等。
- 方向、附着、液体、铁轨等具有专用字段语义的身份继续由专用族处理，不回收到通用基础族。
- `tallgrass` 作为变体表项：`0 -> dead_bush`、`1 -> grass`、`2 -> fern`。
- 变体表是唯一声明来源，不允许位图承诺合法、捕获却缺少对应语义。

验收从真实入口贯穿：

```text
真实注册对象 -> rules.capture -> 命名语义状态
             -> transform -> resolve -> 材料计价
```

- 直接校验捕获产物的命名属性与 token，不能以手工裸 metadata 构造代替生产捕获证据。
- 校验旧裸 metadata 在新 schema 下被拒绝。
- 覆盖验收不再把每个身份有一个可恢复状态当作完整支持；对声明的合法 metadata 逐个验证真实捕获和恢复。

## 暂停位置与恢复入口

- 第 3 节“模组适配器接入契约”已经提出，但用户尚未认可；流体能力、容器注册、client-only 模型路径和最小示例的提议不算已批准。
- 恢复时从第 3 节的评审继续，不重复询问上述已认可决策；整体设计仍未完整确认。
- 全部设计认可后才写正式规格；规格自审并获用户认可后才加载 `writing-plans`；实现计划经评审并选定执行方式后才实现。
- 本轮只保存任务笔记，不修改产品源码、不运行测试或 build、不启动游戏、不进行 push、tag 或 release。
