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
- 提交：`8629db7`，提交说明：`功能：建立来源观察与内容完整性值`。

## 任务 2：已完成

- 失败测试：先运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.inventory.InventoryContentsTest --tests club.heiqi.qz_architect.blueprint.projection.InventoryTransferTest`，在库存槽位、编码器、交付责任类型尚未实现时由 `compileTestJava` 失败，报告 39 个缺失符号；判定为生产契约缺失红灯。
- 最小实现：新增不可变 `InventoryContents`/`Slot`，显式区分 `EMPTY`、`PRESENT`、`UNOBSERVED`，拒绝重复槽位、非正数量并用 `Math.addExact` 拒绝总量溢出；新增 `InventoryComponentCodec` 的 inventory `VERSION=0` 编码，使用稳定槽位 ID、显式槽位标签、数量和显式 `StateValue` wire 标签，未知组件 schema 只保留原始 schema/payload，不递归解释物品包。
- 责任契约：新增 `TransferKey`、`InventoryAction`、`SettlementState`、`InventoryTransfer` 和 `InventoryEffect`；`charged = delivered + noEffect + unknown`，交付与回收分离，只有无效果证明可一次性领取退款，未知效果进入持久 `SETTLING`，`RESERVED` 取消产生全额可领取责任。
- 测试覆盖：重复槽位、非正 `PRESENT`、`long` 溢出、`EMPTY`/`UNOBSERVED` 区分、v0 编解码稳定往返、重复 `beginAttempt`、重复/超额回执、交付 3 个后剩余 2 个无效果只退款一次、`RESERVED` 取消、未知效果结算和重复回放拒绝、`DELIVERY`/`RECLAIM` 映射分离。
- 筛选测试：`gradlew.bat test --tests club.heiqi.qz_architect.blueprint.inventory.InventoryContentsTest --tests club.heiqi.qz_architect.blueprint.inventory.InventoryTransferTest` — `BUILD SUCCESSFUL`。
- 完整验证：`gradlew.bat build` — `BUILD SUCCESSFUL`；`git diff --check` — 通过；`blueprint/**` 平台导入检查 — `0` 条 `net.minecraft` / `net.minecraftforge` import。
- 裁决：槽位快照按 `ContentId` 规范排序后冻结，避免编码顺序影响身份；未知效果的重复持久回放通过已结算状态拒绝，不会重复增加退款。
- 提交：已完成独立本地提交，提交说明：`功能：定义库存语义与交付责任`。

## 任务 3：已完成

- 失败测试：先运行 `gradlew.bat test --tests club.heiqi.qz_architect.blueprint.adapter.AdapterSupportTest --tests club.heiqi.qz_architect.blueprint.adapter.ContentMigrationTest`，在适配器声明、字段所有权和迁移契约尚未实现时由 `compileTestJava` 失败，报告 17 个缺失符号；判定为契约缺失红灯。
- 最小实现：新增 `AdapterSupport`、`ContentOwnership`、`ContentMigration`；版本 matcher 使用调用方提供的原始字符串 `Comparator`，字段所有权防止跨组件重复认领并隔离 `archiveOnly`，候选链只有 `UNCLAIMED` 可继续，`LOSSY`、`UNSUPPORTED`、`FAILED` 均保留并停止。
- 快照接入：`ContributionDescriptor` 保留旧构造器并增加适配范围、所有权和迁移绑定；`ContributionRegistry` 支持按来源/目标 `EnvironmentManifest` 冻结和失效；`RuleSnapshot` 增加 `UNSUPPORTED_ENVIRONMENT`、环境代、`contractVersion`、字段所有权和适配范围身份；Minecraft 规则层增加显式迁移候选链入口，继续保留旧 `blueprint.adapter.ConversionResult` 边界。
- 回归修复：完整构建首次暴露旧测试夹具会反射清空新增非 `final` 环境字段，旧无参 `freeze()` 因此把 `null` 传入 `assemble`；无参 `freeze()`/`invalidate()` 现在只在兼容回落路径使用 `EnvironmentManifest.unknown()`，显式带参入口仍拒绝 `null`。
- 筛选测试：`gradlew.bat test --tests club.heiqi.qz_architect.blueprint.adapter.AdapterSupportTest --tests club.heiqi.qz_architect.blueprint.adapter.ContentMigrationTest --tests club.heiqi.qz_architect.server.CapturePlatformWiringTest --tests club.heiqi.qz_architect.server.PlacementJobTest --tests club.heiqi.qz_architect.server.StopConvergenceRetentionTest` — `BUILD SUCCESSFUL`。
- 完整验证：`gradlew.bat build` — `BUILD SUCCESSFUL`；`git diff --check` 和 `blueprint/**` 平台导入检查随后执行。
- 裁决：旧快照对象继续保留旧来源/目标环境和语义身份；适配器声明只用于候选筛选，选择到真实绑定后再次复核来源、目标和 schema；缺失或拒绝的迁移结果不降级为空气或可执行结果。
- 提交：`58b2a3f`，提交说明：`功能：声明适配范围并接入语义迁移`。

## 任务 4：已完成

- 失败测试：先运行任务四筛选测试，生产状态族和物品语义尚未完整接入时由编译与覆盖断言失败；随后按真实反馈补齐 double_stone_slab、hay、quartz、slab、anvil、mushroom、portal 的显式状态与逆编码，并修复 VanillaTileEntityRules 对 skull 组件的裸 metadata 读取。
- 最小实现：原版方块持久状态统一通过 VanillaStateRule 的 capture/metadata 接口表达；轴、半部、形状、品种、方向集合、damage、boolean 和有域整数均保存为显式属性。蘑菇盖额外保存 pattern，并校验其与 faces 一致，解决多个原版 metadata 共享同一方向集合造成的恒等变换丢失。
- 物品语义：新增 MinecraftItemSemantics、VanillaItemSemantics 和 NativeReferenceProof；物品捕获保留来源与完整性，恢复校验 item schema、damage、数量和根 NBT，数字 id/Count/Damage 无 NativeReferenceProof 时返回 UNSUPPORTED，不把未证明的数字引用作为生存执行输入。
- 组件与材料边界：配对结构、tile entity 和材料规则通过状态族反编码显式状态；仅保留明确的 capture/resolve 兼容边界，不把持久语义重新降级为唯一 qz_architect:metadata 属性。运动活塞保存 carried_metadata 观察值，但因缺少搬运上下文继续拒绝恢复。
- 测试：任务四核心筛选测试 VanillaStateFamiliesTest、VanillaCoverageTest、VanillaContentCatalogTest、MinecraftItemSemanticsTest — 18 tests completed, 1 skipped，BUILD SUCCESSFUL；furnace contributor 定向回归 — BUILD SUCCESSFUL。
- 回归修复：完整构建暴露 VanillaContentContributorTest 仍直接调用旧 VanillaBlockStateEncoding.metadata(...)；测试断言已迁移到 DirectionalFamily.metadata(...)，保留 lit furnace metadata 为 2 的原意。
- 完整验证：gradlew.bat build --no-daemon — BUILD SUCCESSFUL，1091 tests completed, 3 skipped；git diff --check — 通过；blueprint/** 平台导入检查 — 0 条 net.minecraft / net.minecraftforge import；工作树路径检查仅包含本任务的 src/main、src/test 和本进度笔记。
- 提交：57d9aa5，提交说明：功能：持久化原版方块与物品语义。

## 任务 5：已完成

- 失败测试：新增 `CaptureCompletenessTest.completenessCountsRejectLongOverflow`，当前直接 long 加法会回绕，测试先以 `AssertionError` 失败；新增配置 getter 红测在 `compileTestJava` 以“找不到 `getMaxManifestEntries()`”失败。
- 最小实现：`CaptureCompleteness` 使用不溢出的减法顺序校验计数；QZBP v3 的 capture wire 拒绝未知 kind、非法 reason、重复/逆序 local index、高位 reason code 和超限嵌套载荷；`reasonKind(long)`、`sourceOrigin(long)` 在窄化前校验值域。
- 配置接线：`QzArchitectConfigSchema` 声明 `maxManifestEntries`、值域和生成字段；`ServerPlacementConfig.reload()`、getter 与 `decodePolicy()` 读取同一运行态值；真实临时 `config/qz_architect.yaml` 测试写入 `17` 后四段链路均读到 `17`，测试收尾恢复默认。
- 筛选测试：QZBP 语义、索引、解码加固、组件、Schema、配置和平台边界测试 — `BUILD SUCCESSFUL`。
- 完整验证：`gradlew.bat build --no-daemon` — `BUILD SUCCESSFUL`；`git diff --check` — 通过；`blueprint/**` 平台 import 检查 — `0` 条 `net.minecraft` / `net.minecraftforge`。
- 裁决：未知 schema、未知组件、未观察、明确忽略和损坏载荷保持不同语义；v3 不提供 v1/v2 猜测解码；服务端限额来自配置 Schema/YAML 与 `/qz_architect config` 写路径，不使用 JVM 系统属性覆盖。
- 提交：已完成本地提交，提交说明：`功能：统一 QZBP v3 编解码与限额`。

## 任务 6：已完成

- 失败测试：新增 `FluidSourceObservationTest`、`FluidContainerPolicyTest`，在 `blueprint.fluid` 生产类型尚未实现时由 `compileTestJava` 报 30 个缺失符号；随后 `VanillaFluidAdapterTest` 首次运行以两个 `AssertionError` 暴露真实缺陷——`fluidId` 用 `block == Blocks.water` 恒等比较，纯 JVM 未 bootstrap 时 `Blocks.*` 全为 `null`，`Blocks.stone` 因此被误判为水源；水桶同样因 `Items.water_bucket` 为 `null` 被报 UNSUPPORTED。
- 最小实现：新增不可变 `RawContent`、`FluidSourceObservation`（SOURCE/FLOWING/FALLING/UNKNOWN，UNKNOWN 必须同时给出 cause 与原始内容，其余状态不得携带未知诊断）、`FluidRequirement`（按流体身份+单位+schema，拒绝非正数量）、`FluidContainerReturn`（NONE/EMPTY/PARTIAL）、`FluidContainerOffer`（REUSABLE/CONSUMABLE/PARTIAL/UNSUPPORTED）、`FluidContainerAction`、`FluidContainerPolicy`（执行前校验身份、容量与余量守恒，整桶容器不能证明部分余量即拒绝）。
- 边界适配器：新增 `MinecraftFluidSourceAdapter`、`MinecraftFluidContainerAdapter` 与 `VanillaFluidSourceAdapter`、`VanillaFluidContainerAdapter`；身份改为按**原版注册名**解析（`minecraft:water`/`flowing_water`/`lava`/`flowing_lava`、`minecraft:water_bucket`/`lava_bucket`），空方块与空注册身份一律 UNKNOWN 并保留原始名+metadata，不再依赖静态字段恒等。metadata 语义抽成纯函数：bit 3 为下落、低 3 位等级 0 才是可证明的源。
- 计价接入：`MaterialPrice` 增加不可变流体需求集合与 `ofFluid`/`ofFluids`/`fluidRequirements()`（`isFree()` 同时考虑物品与流体）；`VanillaMaterialRules.fluidPrice(observation, units)` 只为可证明的原版水/岩浆源生成按单位需求，flowing/下落/未知/非正数量返回 UNSUPPORTED 并保留诊断。
- 测试替身的修复依据：`VanillaFluidAdapterTest` 改用仓库既有 `FMLControlledNamespacedRegistry` 替身（同 `VanillaContentContributorTest`/`RegisteredPriceFixture`），按注册名注册替身方块与桶，并在 `@After` 还原全局注册表；恒等比较缺陷因此有了可复现证据。
- 筛选测试：`blueprint.fluid.*`、`VanillaFluidAdapterTest`、`VanillaMaterialRulesTest`、`VanillaContentContributorTest`、`MinecraftContentRulesTest`、`BudgetComputationTest` — `BUILD SUCCESSFUL`。
- 完整验证：`gradlew.bat build --no-daemon` — `BUILD SUCCESSFUL`；`git diff --check` — 通过。
- 裁决（含未接线项）：计划文件列出的 `VanillaContentContributor` 本轮未改——流体能力目前没有生产消费者，按「不写无消费者接线」留给消费它的任务七（捕获排除非源）与任务十一（流体 APPLY）在各自任务内绑定，避免先占位再重构。**风险移交**：`MaterialPrice` 现在可能只带流体需求，而 `PendingMaterialDemand`、`BudgetComputation`、`ServerProjectionRegistry` 仍只迭代 `items()`；当前 `fluidPrice` 尚无生产调用者，故该路径不可达，但任务八（`PendingMaterialDemand`）与任务十一必须在接入流体需求时显式拒绝或计价，禁止把流体需求静默当空气。
- 提交：待本次本地提交，提交说明：`功能：接入源流体语义与容器供料`。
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
