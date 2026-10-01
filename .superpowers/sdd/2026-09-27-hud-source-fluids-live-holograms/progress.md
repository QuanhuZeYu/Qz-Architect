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
- 提交：45b5c01，提交说明：`功能：接入源流体语义与容器供料`（不含 issue 引用；本仓当前无对应 issue 编号，改动来源为实施计划任务六）。

### 任务 6 评审补正（独立子代理 23ed3cf8 只读评审）

- 评审结论：**有条件通过**，并指出「任务 6：已完成」在提交 45b5c01 点上不成立——步骤 3 后半句「SOURCE、FLOWING、UNKNOWN 进入 `BlueprintContent` 的显式语义」未落地（B3），当时 `VanillaFluidSourceAdapter` / `MinecraftFluid*Adapter` 在 `src/main` 无任何调用者。该判定成立，我的上一轮裁决（把接线推给任务七）与计划任务 7 步骤 1 的「再次排除」措辞冲突，予以更正。
- 补正提交：b56eff2（`功能：捕获侧显式忽略非源流体`）——`LiquidStateFamily` 声明 level/falling；`FluidCapturePolicy` 把流动/下落/无法判定转为显式忽略并保留原始内容；`MinecraftContentCapabilities.FLUID_SOURCE` + `MinecraftContentRules.fluidDisposition` + 原版贡献者绑定接通捕获侧；`VanillaContentContributorTest.nonSourceFluidIsCapturedAsExplicitIgnoreInsteadOfAirOrBlock` 先红后绿。至此任务 6 步骤 3 的验收句才真正满足。
- 其余评审项的处置：B1（写侧捕获载荷预算每条重置、读侧整 cell 共享）、B2（写侧不校验 `maxManifestEntries`）、B4（重命名/变换重建 header 丢失 `SourceManifest`）、I3（本批测试替身还原方向写反）、I4（`classify` 接受 metadata 16）在本轮修复，见下一条提交；I1（`MaterialPrice` 流体需求在四处既有消费点被静默忽略）确认属实且风险面比原台账更大（`PendingMaterialDemand` 会用空表占位污染 anchor），仍按计划归属移交任务八/十一；I2（明确忽略与可执行 palette 同位置）留给任务八在匹配/需求/全息消费点固定判据；I5（容器 `container` 字段对 PARTIAL 返回物的语义）留注释说明，当前唯一生产路径（CONSUMABLE 整桶）不受影响；I6（计划文件清单陈旧：`BlueprintCellCodec.java` 不存在、`NbtDepthScanner`/`BlueprintLibrary` 未改、Mod 容器无声明入口）确认为计划文本与实现的命名分歧，以实际实现为准。
- 评审方法学备注：评审者未运行 gradle（评审期间工作树被本会话并发修改），其结论均基于逐行核对与 BigInt 代码验算；本轮所有修复均由本地 `build` 与筛选测试独立复核。

## 任务 7：已完成

- 已完成（b56eff2 与随后的评审修复提交）：捕获侧液体身份与源判定的显式语义（见上）；`blueprint/**` 平台 import 保持 0 条。
- 已由既有实现与测试覆盖、无需重建的部分：逐格观察已是一次读取（`VanillaContentContributorTest` 断言 `blockReads/metadataReads/tileReads == 1`）；观察经 `CaptureReadPort` 责任边界请求-回执恰一次、失败响亮；捕获协议 `VERSION=2` 的业务分片、校验、断点续收与整体丢弃已在 `BlueprintCaptureProtocol`/`CaptureReception` 落地；同一来源代经 `LocalCaptureReadPort(expectedSource)` 锁定，跨代观察抛错。
- 命名分歧裁决：计划点名的 `CaptureObservationPort` / `CaptureChunkCoordinator` / `CaptureRegionReader` / `MinecraftCaptureWorldBridge` 分别对应既有 `CaptureReadPort` + `LocalCaptureReadPort`、`ServerBlueprintCaptureManager` + `BlueprintJobBoard`/`CaptureWorkPlan`（作业与区块列协调；仓中无 `CaptureJob.java`）、`MinecraftWorldCaptureSource` + `ChunkSupply`/`ChunkSupplyPlatform`；按「上层语义对齐既有实现实体、不为容忍旧抽象新增缝补」，不新建同名重复类型，仅在后续任务需要时扩展既有实体。
- 增量（本次提交，评审后补齐任务 7 步骤 1/3 的真实缺口）：
  - 缺陷与修复（捕获装配路径）：`DenseBlueprintCellSource.CellCapture.accept` 对 UNKNOWN 内容无条件取 `getState()`，而 `BlueprintContent.state()` 对 UNKNOWN 抛 `IllegalStateException` —— 服务端与客户端捕获都经 `MinecraftWorldCaptureSource` → `MinecraftContentRules.capture` 装配（`ServerBlueprintCaptureManager:209-233`、`ClientBlueprintCaptureController:422-442`），因此含流动水/岩浆的区域会让**整次捕获失败**；`CellCapture.result()` 又用 4 参 `CubicCell` 构造器，完全不产出捕获记录，明确忽略语义在权威捕获路径上被丢弃。红证据：新增 `VanillaContentContributorTest.capturePathRecordsExplicitIgnoreInsteadOfFailingTheCell`，修复前以 `IllegalStateException`（该用例第 158 行）失败。实现：`CellCapture` 增加明确忽略分支（原始状态仍占调色板、不保存可恢复的流动载荷、`CaptureIgnoreReason` 进入 `captures`），`result()` 改用 5 参构造器产出捕获记录。
  - 缺陷与修复（组件所有权）：`MinecraftContentRules:64` 对每个位置无条件取 `trusted.adapter.capture(tileEntity)`，捕获绑定又无条件把 `observation.components()` 传入 `VanillaContentDefinition.capture`，而身份声明的组件规则（`VanillaTileEntityRules.forBlock`）只在 transform 路径生效 —— 于是水的位置会把相邻 Furnace 的 NBT 收成水的组件（违反「TE 所有权由贡献者声明，不能由任意 NBT 猜测」）。红证据：新增 `tileEntityIsCapturedOnlyWhenTheContributorDeclaresOwnership`，先失败 `expected:<0> but was:<1>`。修复：`VanillaTileEntityRules.ownsComponents(id)`（= `entityIdFor(id) != null`）+ 捕获绑定按声明过滤；未声明身份只按方块状态捕获。
  - 裁决（区块不可用语义，无需改码）：既有受测契约是**响亮失败**而非局部降级 —— `CaptureJobTest.unreachableChunkFailsWithoutBytes`、`everySupplyFailureMapsToItsOwnStatus`、`ServerBlueprintCaptureManager:654-667`（`availability == FAILED → finish(failure)`）、客户端 `ClientBlueprintCaptureController:698-720`（`allChunksLoaded` 拒绝）。这与「不得当空气、保留 cause」一致；选区外位置由 `CellCapture.nextNeedsObservation()`（`:132-135`）按填充推进，不产生 UNOBSERVED。
  - 裁决（计划命名分歧更正）：计划任务 7 点名的 `server/CaptureJob.java`、`CaptureRegionReader.java`、`CaptureObservationPort.java`、`CaptureChunkCoordinator.java`、`MinecraftCaptureWorldBridge.java` 在仓中均不存在；实际实体为 `ServerBlueprintCaptureManager`（作业与区块列协调）、`ChunkSupply`/`ChunkSupplyPlatform`（加载/超时/卸载/驻留）、`blueprint.capture.CaptureReadPort` + `LocalCaptureReadPort`（观察端口）、`MinecraftWorldCaptureSource`（世界桥）。上一轮台账把 `CaptureJob` 说成「内建区块列协调」不准确，予以更正；不新建同名重复类型。
  - 每 cell 的来源/完整性/失效代承载：`CaptureObservation`（cells + completeness + source + `observationGeneration()`，构造期强制同代）与 `CaptureCell.source()` / `BlueprintContent.source()+completeness()` 已是既有承载；本增量让捕获记录真正进入 `CubicCell`，与任务 5 的 QZBP 捕获记录表示对齐（编解码往返已由 `QzbpSemanticPreservationTest` 覆盖，不在生产路径重复断言）。
  - 验证：`gradlew.bat build --no-daemon` — `BUILD SUCCESSFUL`；`git diff --check` — 通过；筛选测试 `integration.minecraft.vanilla.*`、`MinecraftContentRulesTest`、`blueprint.capture.*`、`blueprint.io.*`、`CaptureJobTest` — 全绿。
  - 提交：本次本地提交（说明：`修复：捕获记录与组件所有权按声明落地`；本仓当前无对应 issue 编号，改动来源为设计 §5.1/§5.2、计划任务 7 步骤 1/3 与本轮自查）。
- 完成口径：步骤 1（先写失败测试）在 b56eff2 之前以 `VanillaFluidAdapterTest`/`FluidCapturePolicyTest`/`LiquidStateFamily` 用例落地；步骤 2/3（显式忽略语义、逐格一次观察、来源代锁定）见上；步骤 4（业务分片/校验/断点续收/整体丢弃/不产出半成品）按 `ShardPlan` + `CaptureReceptionTest` + `ShardReceptionDriverTest` + `BlueprintCaptureProtocolTest` 证据复核通过；步骤 5（筛选测试、完整 build、diff 检查、本地提交）逐次执行。本任务相关提交：b56eff2、45c9536、0d64f9f（自查缺陷修复）、63a1618（评审处置）。独立评审（子代理 47793895）意见已逐条处置并在册。
## 任务 8：进行中

- 计划验收点（计划 249-275 行）：语义迁移必须先于整体空间变换；模式范围外目标排除；只有可靠判定的 SOURCE 流体生成源需求，FLOWING 与明确忽略永不进入目标；UNOBSERVED/不支持/未授权 LOSSY 不得成为可执行项；方块与其必要组件算作一个位置；匹配按持久语义与必要组件进行；已有目标满足时不扣料不返桶；rendered model/已付款/曾写成功均不是完成证明；缺料/不支持/待确认/无效目标/明确忽略分别计数且分母只含五桶；未知不降格为 free/air。
- 现状调研（本轮先行，尚未定案；等只读调研子代理 16cc0b7b 的精确地图后裁定映射）：
  - `EffectivePlacementTarget`（`blueprint/placement/EffectivePlacementTarget.java`，21 行）当前只有 content + omittedComponents + comparison，没有 targetGeneration/sourceCell/requiredComponents/executionCapability/observationPolicy。
  - `TargetProbePort`（同包，18 行）只有 `boolean probeTarget(int,int,int,BlueprintContent,Comparison)`；计划的 `MatchResult probe(EffectivePlacementTarget, ObservedWorldCell)` 中的 `MatchResult`/`ObservedWorldCell` 在 src/main **0 命中**。
  - `PlacementWorkPlan`（同包，17 行）只是把 `LayerSliceGrid` 翻译成 `WorkPlan` 的几何薄片；材料需求由服务端 `server/BudgetComputation.java`（366 行，包级 `final class`）计算，所以计划的 `buildPlan(targets, MaterialPolicy, mode)` 与既有分层不一致，需按「上层语义对齐既有实现实体」裁定而不新建平行类型。
  - 计划步骤 4 的「按持久语义与必要组件匹配」已有实现实体：`blueprint/projection/MaterialRequirement.java`（64 行）的 `exact(identity)` / `matching(sample, components...)` + `requiredComponents()` + `matches(identity)`。
  - `MaterialPolicy`、`observationPolicy`/`ObservationPolicy`、`executionCapability`/`ExecutionCapability`、`targetGeneration`/`TargetGeneration` 在 src/main 均 0 命中。
- 增量 1（本次提交）：捕获记录成为放置链门禁（设计 §5.2 落地）。
  - 事实（红）：`TransformedPlacementCursor` 只读调色板状态、完全无视捕获记录 —— 明确忽略的位置（`DenseBlueprintCellSource.acceptIgnored` 会把原始状态放回调色板）会被当普通内容安装；未观察的位置（cell 内被强制置空）会被当成空气格清理/覆盖。两者都违反设计 §5.2「明确忽略位置不参与目标匹配、材料需求、全息、冲突与清理」与计划 270 行「FLOWING/明确忽略不进入目标」。
  - 红证据：新增 `VanillaContentContributorTest.ignoredAndUnobservedPositionsNeverBecomeExecutableTargets`（一个 cell 内 x=0 普通观察带必要组件、x=1 明确忽略且原始状态仍在调色板、x=2 未观察），修复前以「明确忽略的位置不得成为可执行目标」等断言 FAILED。
  - 实现：①`BlueprintStateCursor.getCaptureCell(linearIndex)` / `getCaptureCell(x,y,z)` 暴露该逻辑格的捕获记录（与既有 `getContent` 同样是单次 `cellAt`）；②`TransformedPlacementCursor.get` 在变换与关系判定**之前**拦截非 `OBSERVED` 位置，返回 `PlacementSlot.unsupported(diagnostic)`，stage 取 `ignored`/`unobserved`（沿用既有英文 stage 命名：`transform`/`assembly`），原因取 `CaptureCell.diagnostic()`（`CaptureCell.java:54-58`，其语义正是「可直接用于诊断、未知和未观察不会伪装成空气」）；③`isEmpty` 对非 `OBSERVED` 位置恒为 false —— 未观察位置在 cell 内被强制置空，不在这里拦就会被清理段当空气格；④`PlacementDiagnostic.NO_CONTENT` + `withoutContent(...)` 为「确实没有内容身份」的定位提供诊断，既不伪装成具体方块也不伪装成 air。
  - 顺带修正：`get` 中目标坐标局部量与 `sourcePosition(linearIndex)` 重复计算，合并为一处（行为等价）。
  - 未做（明确留给后续增量，避免投机接缝）：忽略/未观察位置在组与伙伴查询（`targetPartnerOffset`/`isCanonicalAnchor`）上的门禁 —— 「忽略位置不得拖入伙伴需求」只能在组需求与五桶计数重做时被真实用例验证，故与该批同落。
  - 验证：筛选复跑 `integration.minecraft.*`、`server.*`、`blueprint.*`、`client.*` — 全绿（1 skipped 为未 bootstrap 的既有 assumption）；`gradlew.bat build --no-daemon` — BUILD SUCCESSFUL；`git diff --check` 通过。
- 增量 2/3 待办（计划 270-274 的其余验收点；调研子代理 16cc0b7b 已给带 file:line 的精确地图）：
  - 固定顺序「来源解释 → 迁移 → 变换 → 模式过滤 → 关系组」不存在：`MinecraftContentRules.migrate:45` **无生产调用者**；变换在 `TransformedPlacementCursor:89/122`，关系组在 `BudgetComputation:118-146` 与 `PlacementAssemblyRules:32-47`。
  - 模式范围排除不存在：`PlacementMode`（STRICT/SKIP_UNPLACEABLE）从未传入 `PlacementTargetResolver`；执行能力实际按玩家 GameType 选 `PlacementModeAdapter`（`PlacementModeAdapterFactory:22-31`、`ServerProjectionRegistry:1347`）。
  - SOURCE 流体生成源需求不存在，且含源流体的一代预算会**整体 FAILED**：`VanillaMaterialRules.fluidPrice:38` 全仓仅测试调用；流体现在走 `cost` → `itemName(water)=null`（`VanillaMaterialRules:146`）→ UNSUPPORTED → `BudgetComputation:147` 抛 IOException。
  - 五桶（缺料/不支持/待确认/无效目标/明确忽略）与分母全部缺失；且 `BudgetComputation:115,117,124,129,131,136,141,144` 把不支持与不可恢复一律回落 `MaterialPrice.free()`（未知降格为 free），`BudgetComputationTest:382-398` 已把该行为固化为断言 —— 与计划 274 行「未知不降格为 free/air」**直接冲突**，改行为时须同步更新该断言并记录裁决。
  - `EffectivePlacementTarget` 的 targetGeneration/sourceCell/requiredComponents/executionCapability/observationPolicy 与 `MatchResult`/`ObservedWorldCell` 全不存在；映射裁定：observationPolicy ↔ 既有 `TargetProbePort.Comparison`，requiredComponents ↔ 既有 `MaterialRequirement.requiredComponents()/matches()`（计划步骤 4 的既有实体，`blueprint/projection/MaterialRequirement.java:29-43`），sourceCell ↔ 既有 `PlacementDiagnostic.sourceIndex/targetIndex`。
- 承接的既有缺口（来自任务 5/6/7 评审处置）：IMP-3 写侧字符串预算（`maxStringBytes`/`maxTotalStringBytes` 无累加器）与 2 参 `streamingWriter` 的宽松默认一并放在任务 9 的能力协商里落地；I1 仅流体价格的 `MaterialPrice` 断链（`PendingMaterialDemand`/`BudgetComputation`/`ServerProjectionRegistry`/`MaterialBuffer`）在任务 8/11 接线或显式拒绝；I2「IGNORED 与可执行调色板并存」由任务 8 的消费侧过滤承担。
  - 步骤 4 证据复核（无需改码，结论在册）：分片以 cell 为界 —— `ShardPlan.of(cellCount, cellsPerShard)`（`ShardPlan.java:37-96` 的 `fromCell/endCell/shardsFor`），服务端在 `ServerBlueprintCaptureManager:451` 用 `header.getCellCount()` 建计划；片上界运行态可调且与 BUILD 段独立 —— 配置键 `cellsPerShard`（`QzArchitectConfigSchema:86`、`ServerPlacementConfig:122,173,255`，默认 64），与 `getStageCellBytes()/getStageRetainedBytes()`（编码/暂存字节）互不影响，`ShardPlan.java:12` 明示不写死常量。校验/续收/整体丢弃/不产出半成品由既有用例覆盖：`CaptureReceptionTest`（`receivedShardsSurviveAReopenAndOnlyMissingOnesRemain`、`aTamperedShardIsRejectedAndNeverStored`、`assembleRefusesAnIncompleteReception`、`discardRemovesTheWholeSessionDirectory`、`aSessionWhoseHeaderFingerprintMatchesResumes`）、`ShardReceptionDriverTest`（`onlyMissingShardsAreRequestedInAscendingOrder`、`exhaustedRetriesReportFailureAndKeepTheStagedShardsForResume`、`aDigestMismatchDiscardsTheWholeReception`）、`BlueprintCaptureProtocolTest`（`captureMetadataRoundTripsTheBlueprintIdAndVersion` 等）。
  - 评审并发告警（子代理 47793895，中途消息）：其 gradle 构建跑的是 `45c9536` 快照（常量池与 XML 用例名可证），13:44 我方提交 `0d64f9f` 覆盖了该轮 XML，故它不再出基于构建的结论，只保留静态核对结论（仍针对 b56eff2/45c9536）；`0d64f9f` 不在其本轮范围。据此：本批的构建结论以我方 `gradlew.bat build --no-daemon` 与筛选测试为准，评审构建证据仅作快照旁证。
- 评审处置（各自证据与去向）：
  - BLOCK-1「任意 `Material.isLiquid()` 方块无条件进入源判定，未声明 `FLUID_SOURCE` 的 Mod 液体被静默降级」→ **驳回，并已加固诊断**。设计 §5.1（设计文档 107 行）原文：「无法判定源性质时，保留可安全取得的原始内容与诊断，**禁止猜测删除或作为普通方块绕过过滤**」；计划全局约束（计划 25 行）原文：「流体只把可可靠判定的源方块纳入捕获；流动、下落和无法证明为源的状态分别保留为明确忽略或未知，不转成空气，不触发清理」。评审建议①（收窄到原版四个液体身份，让 Mod 液体回到宿主兜底「普通方块」捕获）与该判据直接冲突：宿主兜底确实会接（`HostContentContributor.java:44` 注册 CAPTURE/OBSERVATION，选择器排除原版身份），所以改动前的行为正是设计禁止的"作为普通方块绕过过滤"。原始内容并未丢失：`FluidCapturePolicy.preserveUnprovable` 产出 UNKNOWN 且 `reason.originalContent()` 保留改前内容，`DenseBlueprintCellSource.acceptIgnored` 再把原状态放回调色板。加固：诊断文案改为 `没有宿主声明该液体的源流体判定能力（Mod 液体需绑定 FLUID_SOURCE 能力）`，直接指出声明入口。残余义务转任务 15/16：明确忽略必须进入诊断桶计数（任务 8 步骤 5 已列该桶）。
  - IMP-1「B4 的两处 `withSource` 无任何回归测试」→ **接受，已修并留红证据**。新增 `AtomicBlueprintStoreTest.renamePreservesTheCapturedSourceManifest`（带已知 `SourceManifest`（CLIENT/unknown 环境/空 uses/代 41）的 header 存入后重命名，断言来源与 `captureGeneration` 不变）与 `VanillaContentContributorTest.materializePreservesTheCapturedSourceManifest`（变换另存后来源继承）。红证据：临时删掉 `AtomicBlueprintStore:148`、`TransformedBlueprintMaterializer:52` 两处 `.withSource(...)` 后复跑，两用例均 FAILED（`28 tests completed, 2 failed`）；恢复后绿。
  - IMP-2「新用例消息『必须在写出前拒绝』与实现不符」→ **接受，已改文案**为「超出 cell 预算的捕获载荷必须在写出该 cell 的途中拒绝，不得产出可读回的成品文件」（实现确实先写 cell 前缀与首条捕获内容；成品的原子性由 `AtomicBlueprintStore.saveFile` 写临时文件再替换保证）。
  - IMP-3「写侧 `maxStringBytes`/`maxTotalStringBytes` 完全缺失」→ **接受为真实缺口，但延后到任务 9 同容器处置**。读侧在 `readString` → `context.consumeStringBytes`（`QzbpBinaryCodec:854-856`、`:1039-1044`）按单串与累计两点检查；写侧 `writeString`（`:836-852`）无检查且无累加器。对称修法必须把写侧各 helper 的策略参数换成写侧 `EncodeContext`（贯穿 `writeHeader`/`writeCell`/`writeCaptureCell`/`writeCaptureIgnoreReason`/`writeBlueprintContent`/`writeComponent`/`writeState`/`writeValue`/`writeSourceManifest` 与约 20 处 `writeString` 调用），且 `StreamingWriter` 必须共享同一累加器才能与 `CellReader` 的跨 cell 累计同粒度 —— 属编解码器范围的机械重构。裁定：任务 9 正在引入限额的运行态协商，届时两侧同时落地；本轮不在默认 `Long.MAX_VALUE` 下不可见的旧缺口上做大范围扰动（与 I1 转任务 8/11 同一处置方式）。
  - 建议 2「2 参 `streamingWriter` 保留宽松默认」→ 同为「宽松默认缝」，与 IMP-3 同容器处置（删除或在调用点显式传策略）；其 5 个调用点全在测试侧，生产三处调用点均显式传策略，故不构成生产绕过。
  - 评审两处与事实不符，反证在册：（a）其「措辞更正」称 `45c9536` 树上 `DenseBlueprintCellSource.accept` 已含 `content.isUnknown()` 短路与 `captures.add(CaptureCell.ignored(...))`，反证是本会话在 `45c9536` 树上新增的 `capturePathRecordsExplicitIgnoreInsteadOfFailingTheCell` 当时以 `IllegalStateException`（该用例第 158 行）失败 —— 若已有 unknown 短路则不会抛；该缺陷与 `result()` 不传 captures 正是 `0d64f9f` 修掉的两处。（b）其声明不对构建结论负责（并发覆盖 XML）——该口径接受，本批构建证据以我方 `gradlew.bat build --no-daemon` 与筛选测试为准。
  - 本轮验证：`gradlew.bat build --no-daemon` 见下条提交说明；筛选复跑 `client.capture.*`、`integration.minecraft.vanilla.*`、`MinecraftContentRulesTest`、`blueprint.io.*`、`blueprint.capture.*` — 全绿；`git diff --check` 通过。
- 待办（本任务剩余）：复核任务 7 步骤 4（捕获协议 VERSION=2 的业务分片、校验、断点续收与整体丢弃、片边界落在 cell、失败不产出半成品）在 `BlueprintCaptureProtocol` + `CaptureReception` 中的既有实现与用例证据，并在台账写下结论；处置独立评审（子代理 47793895）对本批提交的意见。

（此处原有「任务 8-16：未开始」的旧占位行已过时删除；各任务真实状态以对应章节与 `git log` 为准。）

- 增量 2 计划（SOURCE 流体生成源需求；必须整链落地，不得半修）：
  - 断点链：`BudgetComputation.priceAt:147` = `supported(states.cost(effective, resolved), "price effective budget target")` —— `states.cost` 对水/岩浆走 `VanillaMaterialRules.price` 的方块分支（`:64-78`），`itemName("water")` 为 null → UNSUPPORTED → `supported(...)` 抛 IOException → **含源流体的一代预算整体 FAILED**；`VanillaMaterialRules.fluidPrice:38-55` 与 `priceFluid:56` 已能产出 `MaterialPrice.ofFluid(new FluidRequirement(fluid, units, qz_architect:fluid_units))`，但全仓只有测试调用者。
  - 计划：①`VanillaMaterialRules.price` 开头加分液体分支：由状态取 `metadata` 经 `VanillaFluidSourceAdapter` 判定，可靠源 → `fluidPrice(observation, 1)`（每个源方块 1 单位），非源或无法判定 → UNSUPPORTED 并带 cause（不回落 free）；②`BudgetComputation` 对流体需求不再抛 IOException，改为把 `FluidRequirement` 计入计量；③需求侧接线（评审 I1）：`MaterialBuffer:239,267,281` 与 `PendingMaterialDemand:17-25`、`ServerProjectionRegistry:3700,4110` 目前会静默忽略「只有流体」的价格 —— 必须一并消费或显式拒绝，否则就是「生成了需求但没人记账」的半修。三条同属一个提交。
  - 验收测试（与既有能力层用例呼应，不在能力层重复）：含 SOURCE 流体的蓝图在 `BudgetComputation` 上不再整体 FAILED，且预算里出现 `FluidRequirement`（水/岩浆、单位数 = 源方块数）；FLOWING/忽略位置（增量 1 已挡在目标外）不产生任何流体需求；未知不降格为 free。


- 增量 1 补充缺口（本轮只读核查发现，待修）：`blueprint/ghost/CellGhostMeshCompiler.compile:54-67` 逐格只读 `cell.getState(x,y,z)`，**同样不查捕获记录** —— 明确忽略的位置（`acceptIgnored` 把原始状态放回调色板）会在客户端全息预览里被渲染成方块，而服务端增量 1 已拒绝安装它，预览与实际不一致；未观察的位置（调色板强制空）在全息里表现为「那里什么都没有」，同样把未观察伪装成空气。这属设计 §5.2「明确忽略位置不参与…全息」的同类缺口，容器是 `CellGhostMeshCompiler` + 全息结果计数；修法与增量 1 同口径（非 `OBSERVED` 不入网格），诊断口径归 `PlacementDiagnostic` 的 stage 五桶（任务 15/16 的计数），不在本类新造桶。


## 任务 9-16 路线图（读计划 277-372 行后记录；只记与当前增量相邻的边界，细节执行时再读原文）

- 任务 9（能力协商/服务端授权/连接代）：新建 `CapabilityManifest`/`CapabilityNegotiation`/`ProjectionSubscription`/`ConnectionEpoch`；承接我方 IMP-3（写侧字符串预算与 2 参 `streamingWriter` 的宽松默认）与本增量 2a 未决的「限额运行态协商」。
- 任务 10（持久库存/来源责任/重启恢复）：`PersistentInventoryLedger`/`InventoryRecovery`/`SettlementRecord`/`ReclaimRecord`；步骤 4 明确要求「refundedAmounts 不得直接别名 chargedAmounts」与「RETURN 物料只进投影容器」，即我此前记录的退款语义缺口在任务 10 落地。
- 任务 11（放置桥/流体 APPLY/组件 VERIFY）：新建 `MinecraftFluidPlacementAdapter`/`PlacementContainerTransaction`；步骤 1/4 正是本增量 2a 有意不做的部分（容器供料、返桶、SETTLING）；同任务要求把 `matchesStateBeforeWrite` 收敛为单一匹配入口。
- 任务 12（固定流水线 BUILD/付款/持久 SETTLING）：`BuildStage{PREFLIGHT,APPLY,FINALIZE,VERIFY,NOTIFY,RELEASE}` 与 `BuildUnitSettlement`/`SettlementScheduler`；我方增量 2a 的流体义务记账必须能被这一流水线消费，届时检查 `PendingMaterialDemand` 的流体读数是否有真实消费者（否则就是新的死路）。
- 任务 13-16：尚未读原文，执行到该任务前再读（避免以过期摘要替代原文）。

## 任务 8 增量二/三 与评审后修复（提交 a979e45、cbf92cc、f512e13）

- 增量二 a979e45（源流体需求）：VanillaMaterialRules.price 在物品查表前分辨原版液体，可证明的源→每方块 1 单位；流动/下落/未知→UNSUPPORTED 带 kind+metadata；PendingMaterialDemand 流体自成一表，与物品同一次提交落账、可读可撤销；BudgetComputation.priceAt 在计价前查捕获记录（评审 I1：忽略与未观察位置不产生需求）。
- 增量三 cbf92cc（全息门禁）：CellGhostMeshCompiler 对非 OBSERVED 位置不入网格，与服务端放置门禁同口径。
- 评审后修复 f512e13：B1（忽略位置空态崩溃）已修并有用例；I3 按设计 66 行（无法解释→可见位置标记）与 67/105/111 行（明确忽略→不显示模型、冲突标记或清理提示）**分流**，既有 LegacyBlockStateAdapterTest 的位置标记断言保持不变；I4（恢复检查器不再把忽略/未观察计入 affected，避免误报 recovery_incomplete）；T1 删除无消费者的 linearIndex 版 getCaptureCell；T3 用例改名。
- 红证据：临时回退四处生产修复后复跑 → `12 tests completed, 2 failed`，失败正是 ignoredPositionWithoutOriginalContentStillYieldsADiagnostic（B1）与 previewMaterializationKeepsIgnoredPositionsAsUnknownInsteadOfAFakeIdentity（I3）；回退态下 LegacyBlockStateAdapterTest 通过（证明位置标记语义被保留）。全息门禁的红证据同法取得。
- 欠账（显式容器，不静默跳过）：
  - I1 与 I4 的实现修复**尚无回归用例**：I1 需要 BudgetComputationTest 的注册表/投影夹具，I4 需要 CaptureRecoveryInspector 夹具；容器 = 任务 9 前的夹具整理，或任务 12 的 BUILD 流水线用例一并覆盖。
  - 目标端「已有蓝图中的可识别非源流体派生为忽略」（设计 §5.2）目前仍是 UNSUPPORTED → 整代预算失败：这是 loud failure 而非静默 free，属有意保留；容器 = 任务 11（MinecraftFluidPlacementAdapter / 放置桥单一匹配入口）。
  - 上述三个提交的文件集互不相交，完整 build 在全部改动同时存在时通过；未对每个提交单独复跑构建。
- `VanillaCoverageTest` 覆盖表按流体语义更新（源 = SUPPORTED；非源 = UNSUPPORTED 且诊断含「非源原版流体」），属增量二的测试面。

- 红证据（全息门禁）：把 CellGhostMeshCompiler 临时还原为门禁前版本（`git show a979e45:<path>` 写入，随后 `git checkout --` 恢复）→ `GhostMeshTest > ignoredPositionsAreNotRenderedAsGhosts FAILED`，`5 tests completed, 1 failed`；恢复后筛选复跑 BUILD SUCCESSFUL。
- 提交态验证：a7b5099 与 11ccc86 之后再复跑 integration.minecraft.*、server.*、blueprint.*、client.* → BUILD SUCCESSFUL；`git diff --check` 干净、工作树干净。

## 任务 8 步骤 1「模式范围外目标排除」裁决（本轮取证，非假设）

- 事实：`PlacementMode`（STRICT / SKIP_UNPLACEABLE）只在客户端产生（`ClientPlacementSession:107-112`），经 `PlacementRequest.mode()`（`PlacementRequest:22/41`）与 `BlueprintJobBoard:98` 下行；**服务端全仓没有任何 `PlacementMode` 的比较**（grep 命中只有枚举定义与客户端）。
- 事实：流水线当前无条件按「跳过」处理不支持目标 —— `ServerProjectionRegistry.passMatches:3404-3408` 让不支持槽位只在 pass 0 参与；`:3541-3545` 记 `recordRecoverySkip(index, slot, "Unsupported placement target")` 后 `cellIndex++` 返回；`:3722-3725` 在另一个 pass 里静默跳过。也就是说现状等价于恒定 SKIP_UNPLACEABLE。
- 裁决：本项不能在「解析器加一个参数」的层面落地。STRICT 要求的「模式范围外不排除」是**预检期**语义（存在不可执行目标时不得静默跳过），而 `:3404-3545` 的 pass 机制属 BUILD 流水线的 APPLY 阶段。容器 = 任务 12（`BuildStage.PREFLIGHT`、`PlacementWorkPlan`、`BuildPipelineTest`，计划 359-372 行）与之同批，一起把 `PlacementMode` 接进有效目标集合与诊断桶，不在此处造第二套跳过开关。
- 与任务 8 步骤 5 的耦合：「缺料/不支持/待确认/无效目标/明确忽略」五桶的分母口径由同一处（有效目标集合）决定，故五桶与模式范围同批实现；`BudgetComputation` 的 `MaterialPrice.free()` 回落点（`:115/117/124/129/131/136/141`）与 `BudgetComputationTest:382-398` 固化的「未知降格为 free」断言也须在同批改行为并同步断言。

## 剩余工作索引（供后续轮次直接执行，不重复侦察）

- 任务 8：①模式范围/五桶（容器=任务 12，见上）；②迁移先于变换（`MinecraftContentRules.migrate` 无生产调用者，插入点 `TransformedPlacementCursor.get:80-100`，须保持 `LegacyBlockStateAdapterTest` 的未知 schema 不受迁移拯救）；③`EffectivePlacementTarget` 缺 `targetGeneration`（依赖任务 9 的连接代/规则代）与 `executionCapability`；④I1/I4 回归用例夹具。
- 任务 9（能力协商/授权/连接代）：新建 `CapabilityManifest`/`CapabilityNegotiation`/`ProjectionSubscription`/`ConnectionEpoch`；承接 IMP-3（写侧字符串预算 + 2 参 `streamingWriter` 宽松默认）与 task 8 的 generation 字段。
- 任务 10：`PersistentInventoryLedger`/`InventoryRecovery`/`SettlementRecord`/`ReclaimRecord`；退款语义（`refundedAmounts` 不得别名 `chargedAmounts`）落在步骤 4。
- 任务 11：`MinecraftFluidPlacementAdapter`/`PlacementContainerTransaction`；容器供料、返桶、SETTLING；目标端「已有蓝图中的非源流体派生为忽略」容器在此。
- 任务 12：`BuildStage{PREFLIGHT,APPLY,FINALIZE,VERIFY,NOTIFY,RELEASE}`、`BuildUnitSettlement`、`SettlementScheduler`；`PendingMaterialDemand` 的流体读数需要在这里找到真实消费者，否则是死路。
- 任务 13-16：未读原文，执行前先读（不以摘要代替原文）。

## 交接点（第 15 轮）

- 在途：独立评审子代理 `ac1852fa`（范围 `a979e45`→`4f5c8c0`，静态口径、禁跑构建以免争锁与污染 test-results）。报告落地后按 `receiving-code-review` 逐条处置，并把处置结果回填本台账（含被驳回项的反证）。
- 下一步（新上下文窗口起点）：先复读计划 277-303 行原文，再进入任务 9（能力协商/服务端授权/连接代），不以本台账摘要代替原文。任务 9 步骤 1 必须先写失败测试，并承接两处已登记欠账：IMP-3（写侧 `maxStringBytes`/`maxTotalStringBytes` 累加器与 2 参 `streamingWriter` 的宽松默认）、以及任务 8 步骤 3 缺的 `targetGeneration` 字段。
- 本窗口结束时的仓库状态：HEAD `4f5c8c0`，工作树干净，`git diff --check` 干净；任务 1-7 完成，任务 8 已落增量一/二/三与评审修复（`30f989f`、`a979e45`、`cbf92cc`、`f512e13`），步骤 1 的模式范围与步骤 5 的五桶已按取证归入任务 12，步骤 3 的迁移顺序与两个字段仍欠。

- 在途（第 16 轮）：①评审子代理 `ac1852fa`（范围 `a979e45`→`4f5c8c0`，静态口径）；②任务 9 第一段实现子代理 `77c4e57d`（只写失败测试并交回既有能力清单 + 拟新增签名 + 设计歧义裁决建议，禁止 commit）。注意：77c4e57d 在工作树里写测试期间，工作树会带未提交的失败测试，这是刻意的 TDD 中间态，不代表分支可用状态 —— 接手者须先看 `git status` 与子代理报告，再决定继续实现或回退。

- 任务 9 第一段阶段性产出（子代理 77c4e57d，2026 轮次报告，尚未落文件）：已读计划 277-303 与设计 89-97 原文；**可复用清单（勿新造）**：`BlueprintLibraryNetwork.serve`（既有服主 + OP 权限判据）、`ServerProjectionRegistry` 的 `scopeFailure`/`ownerIdOf`/`View`、`ProjectionVisibility`、`EnvironmentManifest`、`Capability`、`AdapterSupport`。它估计还需 3-4 步：定清授权闭包落点 → 写 3 个测试类 → 取红行 → 出报告。父代理据此判定：任务 9 的授权闭包应落在既有 `ServerProjectionRegistry` 视图/权限判据之上，不新建平行授权体系。

- 第 21 轮处置：任务 9 第一段子代理 `77c4e57d` 连续约 5 轮 running 且**始终未落任何文件**（工作树全程干净），已中断。任务 9 改由后续窗口内联实施（工作树干净、无回退成本）；其已产出的可复用清单见上一条，不重复侦察。

- 第 22 轮处置：评审子代理 `ac1852fa`（第 15 轮派出）连续约 8 轮 running、零结论，已中断。范围 `a979e45`→`d5d6bd9` 的**独立评审欠账仍未结清**。下一窗口重派时必须收窄：只读 `f512e13` 与 `a979e45` 的关键文件，禁止全仓探索式 grep，报告 ≤800 字，并先声明 HEAD 与 `git status --porcelain`。固定复核要点：①`f512e13` 提交信息里「临时回退四处生产修复后 12 tests completed, 2 failed」的因果是否成立；②`PendingMaterialDemand.fluidAmounts()` 是否有真实生产消费者（无消费者即死路，需给出最小修复方向）；③`PlacementDiagnostic.NO_CONTENT`/`withoutContent` 是否有解析型消费者；④`CellGhostMeshCompiler` 的门禁与 `TransformedPlacementCursor.get/isEmpty` 是否同口径（非 OBSERVED 一律不可执行且不入网格）；⑤`TransformedBlueprintMaterializer` 按 `getStage()` 的 `ignored`/`unobserved` 分流是否与设计 66/67 行一致。

- 评审欠账部分结清（第 24 轮，静态取证，未跑构建）：
  - ②`PendingMaterialDemand.fluidAmounts()`（`:76`，package-private）的生产消费者**为零**，只有 `PendingMaterialDemandTest` 断言它；对照组是物品侧 `amounts()` 有真实消费者 `ServerProjectionRegistry:1141`（读数口径）。裁决：流体记账本身是真的（`add`/`resolve`/`clear` 三处维护并有测试），但**读数不对称**——流体义务目前无处可见。任务 12 必须把它接进同一读数，或显式拒绝流体义务；不得长期只被测试读到。
  - ③`PlacementDiagnostic.withoutContent` 有唯一生产调用点 `TransformedPlacementCursor:141`（非死 API）；`NO_CONTENT` 只被 `withoutContent:22` 使用并被测试断言 `getContentId()`，**没有解析型消费者**，仅经 `toString()` 进 RunWarnings 样本。裁决：保留常量（它表达「该位置没有内容身份」），但任何解析/匹配路径都不得把它当作可解析身份。
  - ④门禁同口径已复核：`TransformedPlacementCursor.get:86-89`（非 OBSERVED → `unsupported`）与 `CellGhostMeshCompiler:62-65`（非 OBSERVED → 不入网格）判据一致；`isEmpty:75-77` 对非 OBSERVED 恒 false（不清理、不覆盖）。
  - ⑤物化器按 `getStage()` 的 `ignored`/`unobserved` 分流与设计 66/67 行一致，且由既有 `LegacyBlockStateAdapterTest`（设计 66 位置标记）与我新增用例（设计 67 忽略不显示）双向锁定；`f512e13` 的红证据因果见该提交说明与台账红证据条目。
  - 仍未结清：①`f512e13` 提交信息「临时回退四处生产修复后 12 tests completed, 2 failed」的**现场复现**（本轮为静态，未重跑）。

- ①已结清（第 25 轮，**现场复现**）：把四处修复临时还原为修复前版本（`git show cbf92cc:<path>` 写入 `TransformedPlacementCursor`、`TransformedBlueprintMaterializer`、`CaptureRecoveryInspector`、`BlueprintStateCursor`，随后 `git checkout --` 恢复）→ 复跑 `VanillaContentContributorTest` + `LegacyBlockStateAdapterTest`：`12 tests completed, 2 failed`，失败正是 `previewMaterializationKeepsIgnoredPositionsAsUnknownInsteadOfAFakeIdentity` 与 `ignoredPositionWithoutOriginalContentStillYieldsADiagnostic`；回退态下 `LegacyBlockStateAdapterTest` 通过（设计 66 的位置标记未被误删）。结论：`f512e13` 提交信息与台账的红证据描述**完全可复现**。
- 评审批次五项要点 ①②③④⑤**全部结清**；本批独立评审欠账（原 `ac1852fa` 未交回）以「父代理静态取证 + 现场复现」方式补足，结论已逐条写入本台账。

## 任务 9 步骤 1 测试清单（下一窗口直接写，勿再侦察）

判据来自计划 298-301 行与设计 89-97 行原文；授权一律复用既有能力，不新造权限体系。

1. `CapabilityNegotiationTest`（新建 `src/test/java/club/heiqi/qz_architect/network/`）：能力清单只公开声明支持的 schema、模型、流体容器、观察粒度与协议能力；**契约版本不匹配**与**能力缺失**都必须被拒绝并保留诊断（不得静默降级）。
2. `ProjectionAuthorizationTest`（新建）：普通客户端不能请求未授权的投影/内容/库存；视距裁剪外与跨维度请求被拒。判据复用 `ServerProjectionRegistry` 的 `scopeFailure`/`ownerIdOf`/`View` 与 `BlueprintLibraryNetwork.serve` 的服主 + OP 判据。
3. `ProjectionSubscriptionTest`（新建）：规则代、维度、玩家权限、重连与策略变化使订阅失效（`InvalidationReason`）；**旧 connection epoch 的回包不能覆盖新观察** —— 用例应编排出「epoch A 发请求 → epoch B 建立 → A 的回包到达 → 断言新观察未被污染」的时序，而不是只测单个方法。
4. 版本约束（断言级）：QZBP `FORMAT_VERSION=3`、捕获 `VERSION=2`、放置 `VERSION=0` 三处常量不得改动；连接代与规则代只用于写入消息与客户端缓存键、丢弃过期增量，**不另造兼容版本**。

注意：三个测试类一旦引用尚不存在的类型（`CapabilityManifest`/`CapabilityNegotiation`/`ProjectionSubscription`/`ConnectionEpoch`），必须先建最小类型骨架再写字面量无关的断言，使红证据是**断言失败**而非编译失败；每个新类型在同一提交内必须有生产消费者，无消费者不建。

- 第 28 轮整体验证（分支最新绿证据点）：`HEAD 880d83a`、工作树干净下 `gradlew build` EXIT=0（BUILD SUCCESSFUL in 33s，含 checkstyle）；随后 `gradlew test --rerun-tasks` EXIT=0（BUILD SUCCESSFUL in 49s）。说明：本仓 Gradle 仅在**有失败**时打印 `N tests completed, M failed`，无该行 + EXIT=0 即全部通过；`--rerun-tasks` 保证测试任务真的重新执行而非 UP-TO-DATE。

- 第 32 轮处置：窄边界委派 `94b5e5c5`（迁移先于变换接线，任务书限 8 步、要求找不到红用例即如实报告）连续 3 轮 running、**零文件产出**，已中断。结论：该子代理通道在本会话内不可用（此前 `77c4e57d` 5 轮零产出、`ac1852fa` 8 轮零结论）。**「迁移先于变换」改由后续窗口内联实施**，锚点已在上方固化（`ContentMigration.java:14` 接口 / `MinecraftContentRules.java:45` 生产实现且全仓无调用者 / 插入点 `TransformedPlacementCursor.get` 读源内容之后变换之前），止损规则：若无法构造「只有先迁移后变换才正确」的红用例，则不改生产代码，改为在台账登记「迁移顺序无法在当前用例集下证伪」并转任务 9。

### 任务 8 步骤 3 遗留「迁移先于变换」——判定为当前不可证伪，关闭该遗留项（第 36 轮取证）

- 取证：`ContentMigration`（`blueprint/adapter/ContentMigration.java`）是 `@FunctionalInterface`，其 `migrate(source, origin, target)` 由 `firstClaimed(source, origin, target, candidates)` 编排：**逐个候选调用，只有 `UNCLAIMED` 才交给下一个候选**，全未认领则返回 `unclaimed()`。`MinecraftContentRules.migrate:45-49` 只是 `ContentMigration.firstClaimed(...)` 的直通编排，**必须由调用方传入 `List<? extends ContentMigration>`**。
- 取证：全仓**没有任何 `ContentMigration` 的生产实现**（grep `migrate` 仅命中该接口、上述编排、以及 `MinecraftTileEntityDataAdapterTest` 里的 `MigratingCodec`——那是 TE NBT 的编解码测试替身，与 `ContentMigration` 无关）。
- 判定：在候选迁移为空的前提下，把 `migrate(...)` 接进 `TransformedPlacementCursor.get` 只会得到 `unclaimed()`，**没有任何可观察行为**，因此「只有先迁移后变换才正确」的红用例**当前不可构造**；为了让一行代码被调用而新建一个迁移候选，属于投机接缝（违反「无消费者不建」）。按上一轮固化的止损规则：**不改生产代码**，遗留项就此关闭并转为条件触发项。
- 条件触发项（有真实需求时执行）：当出现**真实的语义迁移候选**（例如旧版本蓝图 schema 升级、异种 schema 的显式折算）时，在 `TransformedPlacementCursor.get` 的「读源内容之后、变换之前」插入 `stateAdapter.migrate(sourceContent, origin, target, candidates)`：`SUPPORTED`/`LOSSY` 继续原流程（LOSSY 是否可执行由上层策略决定，见 `ContentMigration.isExecutable`），`FAILED`/不支持保留 cause 走既有诊断路径，`UNCLAIMED` 视为「无迁移」继续原流程；并同步扩展 `LegacyBlockStateAdapterTest` 的未知 schema 语义（不得被迁移拯救）。

## 任务 9 原文固化（第 39 轮，逐字摘自计划 277-303 行；下一窗口无需再读文档）

**文件**：修改 `blueprint/adapter/RuleSnapshot.java`、`ContributionRegistry.java`、`network/BlueprintPlacementProtocol.java`、`BlueprintPlacementNetwork.java`；**新建** `network/CapabilityManifest.java`、`CapabilityNegotiation.java`、`ProjectionSubscription.java`、`ConnectionEpoch.java`；修改 `server/ServerProjectionRegistry.java`、`ProjectionStore.java`；**新建** `src/test/java/club/heiqi/qz_architect/network/CapabilityNegotiationTest.java`、`ProjectionAuthorizationTest.java`、`ProjectionSubscriptionTest.java`。

**接口（逐字）**：
~~~java
CapabilityManifest serverCapabilities(EnvironmentManifest environment, RuleSnapshot snapshot);
CapabilityNegotiation.Result negotiate(CapabilityManifest client, CapabilityManifest server);
ProjectionSubscription authorize(EntityPlayerMP player, long projectionId, View view, ConnectionEpoch epoch);
void ProjectionSubscription.invalidate(InvalidationReason reason);
~~~

**步骤 1**：普通客户端不能请求未授权投影、内容或库存；规则代、维度、玩家权限、重连和策略变化会让订阅失效；旧 connection epoch 的回包不能覆盖新观察。
**步骤 2**：能力声明缺失、契约版本不匹配、视距裁剪外和跨维度请求均被服务端拒绝并保留诊断。
**步骤 3**：只公开声明支持的 schema、模型、流体容器、观察粒度和协议能力；服务端以玩家、维度、投影状态、视距和权限生成授权闭包。
**步骤 4**：把连接代和规则代写入网络消息与客户端缓存键；捕获/放置协议版本常量保持规定值；消息的业务代用于丢弃过期增量，不另造兼容版本。
**步骤 5**：运行筛选测试、完整 build、diff --check；提交信息：`功能：建立能力协商与投影授权`。

**分层裁决（父代理给出，实施时必须遵守）**：`CapabilityManifest`/`CapabilityNegotiation`/`ConnectionEpoch` 必须是**平台无关的值类型**（可序列化、无 `net.minecraft*` 依赖），`EntityPlayerMP`/`View` 出现在 `authorize(...)` 签名里，说明该方法是**服务端胶水层**的职责（放 `server/**` 或网络握手处），不得把平台类型下沉进核心值类型；`CapabilityManifest.serverCapabilities(EnvironmentManifest, RuleSnapshot)` 只声明协议能力与观察粒度，不复制 `EnvironmentManifest`/`RuleSnapshot` 已有信息。

### 任务 9 `CapabilityManifest` 值形状设计（第 40 轮取证，实现前先读本条）

**已取证事实**：
- `EnvironmentManifest` 只含 `minecraftVersion`/`loader`/`loaderVersion`/`modVersions`，**不含能力集**；在 `ContributionRegistry` 中以 source/target 两份存在，默认 `unknown()`（`EnvironmentManifest.java:10-11`）。
- `ContributionRegistry`（`blueprint/adapter/ContributionRegistry.java`）持有：`registrationKeys`（已注册内容身份）、`capabilities: Map<ContentId, Capability<?>>`（内容 → 能力声明）、`bindingGeneration`（绑定代）、`published: RuleSnapshot`；注释明确「加载期有类型注册、owner 上绑定与原子发布、运行期只读快照」。
- `MinecraftContentCapabilities` 定义 7 个能力种类：`OBSERVATION`（`SchemaRef(minecraft:1.7.10/world_co…, 0)`）与 `capture`/`resolve`/`transform`/`relations`/`cost`/`classify`/`fluid_source`，每个都是带 id 的 `Capability<T>`。

**设计裁决**：`CapabilityManifest` 是**协议面声明**，不是 `EnvironmentManifest` 的复制品；最小字段：
1. `int formatVersion` —— 协议能力，取 QZBP `FORMAT_VERSION=3`，不另造兼容版本；
2. `EnvironmentManifest environment` —— 来源环境事实，`unknown()` **不得**当通配符；
3. `long rulesGeneration` —— 规则/绑定代，仅用于丢弃过期增量，不进协议常量；
4. `Map<ContentId, Set<ContentId>> contents` —— 内容身份 → 该内容声明支持的能力种类 id（取自 `ContributionRegistry.capabilities` 与 `registrationKeys`）；
5. 观察粒度：由 `OBSERVATION` schema 与捕获粒度事实决定，**实现前先按 `CaptureCompleteness`/捕获链确认取值**（不确定就不要造枚举，先用既有 schema 表达）。

**查询面**（最小）：`supportsContent(ContentId)`、`supportsCapability(ContentId content, ContentId kind)`、`supportsProtocol(int formatVersion)`。

**待确认（实现前必读 `ContributionRegistry` 50-167 行）**：`registrationKeys`/`capabilities`/`bindingGeneration`/`sourceEnvironment` 是否已有公开读取面；**若无，则 `serverCapabilities(...)` 作为 `ContributionRegistry` 的方法原地读取私有字段**，不得为协议面新开 getter 暴露内部结构（避免把内部可变状态变成公共契约）。

**`CapabilityNegotiation.Result` 形状**：结果必须能区分 `MATCHED`（交集完整）/`PARTIAL`（交集可用但有缺失）/`REJECTED`（版本不匹配或无可交集）；携带 `agreed`（内容与能力种类取交）与 `rejections`（逐条诊断：版本不匹配 / 内容缺失 / 能力种类缺失，计划步骤 2 要求「被服务端拒绝并保留诊断」）。**拒绝不得静默降级**（计划步骤 2 原文）。

### 任务 9 实现起步（第 41 轮）——**工作树含未提交新文件，接手前先看 `git status`**

- 已建 `src/main/java/club/heiqi/qz_architect/network/CapabilityManifest.java`（119 行，平台无关值类型，`gradlew compileJava` EXIT=0）：字段 `formatVersion`/`contractVersion`/`rulesGeneration`/`environment`/`contents`；`serverCapabilities(...)` 从 `RuleSnapshot.descriptors()`（`descriptor().id()` + `descriptor().capability().id()`）枚举内容与能力种类、`snapshot.revision()` 取规则代、`snapshot.contractVersion()` 取契约版本；查询面 `supportsContent`/`supportsCapability`/`supportsProtocol`；`unknown()` 环境不被当作通配符；`contractVersion` 允许为 null（表示无契约可比较，由协商拒绝）。
- **计划偏离（容器 = 任务 9 步骤 3）**：计划接口形状为 `serverCapabilities(EnvironmentManifest, RuleSnapshot)`，实现为 `serverCapabilities(int formatVersion, EnvironmentManifest, RuleSnapshot)`。原因（取证）：三个协议版本常量 `BlueprintPlacementProtocol.VERSION=0`、`BlueprintCaptureProtocol.VERSION=2`、`QzbpBinaryCodec.FORMAT_VERSION=3` **全部是 private**，清单既不硬编码版本，也不应为取值方便把协议类私有常量开放成公共契约；由调用方（协议实现处，能读到自己私有的版本常量）传入。
- 未提交原因：消费者 `CapabilityNegotiation` 与三类失败测试尚未写，单独提交会留下无消费者的类型（违反「无消费者不建」）。**下一窗口顺序**：写 `CapabilityNegotiation` + `CapabilityNegotiationTest`（先红：版本不匹配 / 内容缺失 / 能力种类缺失均被拒并保留诊断、无静默降级）→ 最小实现 → 与 `CapabilityManifest` 一并提交（提交信息按计划步骤 5：`功能：建立能力协商与投影授权`，但本提交只含能力协商部分，投影授权在后续提交）。

### 任务 9 服务端授权闭包：取证与裁决（第 44 轮，实现前必读）

**真实缺口（有行号）**：`ServerProjectionRegistry.buildView():1943-1951` 把**全部投影**装进同一份 `View`；`broadcastView():1938-1939` 把这份全局视图广播给**所有**玩家；`:2468` 又以 `sendView(player, buildView())` 把同一份发给单个玩家。也就是说当前没有任何按玩家/权限/维度的过滤 —— 任何客户端都能收到别人投影的读数（`ProjectionReadout`）。这就是「普通客户端不能请求未授权投影、内容或库存」要修的点。

**既有授权原语（复用，勿新造）**：`scopeFailure(EntityPlayerMP, int requestedDimension)`（`ServerProjectionRegistry:2565`，包内静态）、`ownerIdOf(EntityPlayerMP)`（`:2123`）、投影归属比对 `projection.getOwnerId().equals(ownerIdOf(player))`（`:1481/1639/1687`）、逐位置建造权限 `PlacementModeAdapter.canEditAt(player, world, x, y, z)`（`:3467/3690`）。

**视距裁决（不要再造一套服务端裁剪）**：`client/placement/ProjectionVisibility`（44 行，**平台无关**，只依赖 `BlueprintPlacementProtocol.ProjectionBox`）的注释明确写着「取舍在客户端，因为画不画是渲染决定；服务端只负责说清楚『这里有一份投影、它占哪几格』」，其 `withinReach` 已被 `BlueprintPreviewRenderer:199-203` 用于按客户端可视距离裁剪预览。计划第 3 步要求「服务端以玩家、维度、投影状态、视距和权限生成授权闭包」——**裁决**：视距在授权闭包里只作为**授予范围的界**（参与订阅 scope 与缓存键），**不在服务端重复实现一遍可见性裁剪**；否则会出现两份「多远算看得见」的定义（框架正确优先于运行效率，重复判据是缝补）。因此本增量**不迁移也不复制** `ProjectionVisibility`，服务端过滤只做**归属 + 维度 + 权限**三项硬门禁。

**本增量范围（下一窗口执行）**：把 `buildView()` 改为按观察者生成（`buildView(EntityPlayerMP viewer)`，只含 `ownerIdOf(viewer)` 拥有且 `scopeFailure(viewer, projectionDimension) == null` 的投影；无权限者的视图为空），`broadcastView()` 改为逐玩家生成并 `sendView(player, view)`，`:2468` 同改；新增失败测试证明「A 玩家看不到 B 玩家的投影读数」与「维度不符/无权限时视图为空」，红证据必须是断言失败。

**待确认（实现前读）**：投影对象类型与其 `getOwnerId()`/`getDimension()` 访问器、`View`/`ProjectionReadout` 的构造形态（`BlueprintPlacementProtocol:1838/1851`）、以及 `buildView()` 现有调用点里是否有必须保留全局视图的路径（例如服务端自用的读数）。

### 修正第 44 轮判定：投影视图不按归属过滤是既有设计，不是「安全缺口」（第 45 轮取证）

- 反证：`network/BlueprintPlacementNetwork.broadcastView:231-245` 的注释明确写「权限默认开放（蓝图 §1.4），因此视图**不按归属者过滤**；面板上显示归属者名字由视图内容承担」。
- 设计原文（`docs/superpowers/specs/2026-09-27-hud-source-fluids-live-holograms-design.md`）：第 85 行「服务端**已授权向该客户端公开**、当前维度且进入现有视距裁剪的投影均可显示剩余内容」；第 87 行「延续现有可见性过滤，**不扩大查看、编辑或建造权限**。离开范围、切换维度、投影删除与断开连接释放相关观察和 GPU 资源。MOVE 或其他目标变更生成新代观察，旧位置结果立即失效」；第 91 行「服务端对不可见组件提供**经授权、限额且版本化**的核对结果，只发送显示所需的状态和原因，**不因全息订阅泄露完整库存**」；第 151 行「服务端独立核验**范围、身份、权限、数量、规则代与订阅负载**，客户端不能凭进度回包取得建造许可」；第 175 行「普通客户端不能请求未授权内容或库存」。
- **裁决（取代第 44 轮）**：不改 `buildView()` 的全局视图语义 —— 那是既有且书面记录的设计（可见性＝已授权公开 + 当前维度 + 既有视距裁剪）。任务 9 的授权闭包要保护的是**请求**（内容/库存核对、建造许可），不是投影框的可见性。`ProjectionSubscription` 的失效触发点按设计 87 行：**离开视距范围、切换维度、投影删除、断开连接、目标代变更**（旧结果立即失效）。
- **下一增量落点（下一窗口执行）**：先侦察「内容/库存核对请求」的受理路径（在 `ServerProjectionRegistry` 的请求分发处），确认它是否已按范围/身份/权限/规则代/数量核验；未核验者用 `ProjectionSubscription` + 既有 `scopeFailure:2565`/`ownerIdOf:2123` 收口，并为「未授权请求被拒且保留诊断」写失败测试。**不要再动 `buildView`/`broadcastView`。**

### 任务 9 连接代的真实接线点：既有代码已登记这个缺口（第 46 轮取证）

- 既有能力（**不要重复造**）：`client/ProjectionProgressState`（文档块 25-65 行）已实现三个独立水位 —— 运行水位（`epoch` + 已见最大 `attempt`：低 attempt 永不覆盖高 attempt、同次运行终态不得复活）、观测修订号（`revision`：可靠视图与可丢 realtime 帧共用同一水位，`viewRevision` 丢弃 `next.getRevision() <= viewRevision`，见 `:130-134`）、realtime 信封序号（`sequence`：只约束可丢通道自身）。
- **它自己登记的缺口（原文 57-60 行）**：「会话世代窗口（已知边界，本批不根治）：世代由可靠通道建立，但**连接层目前不提供会话代号**，已排队进主线程的业务回调也不会因断连作废。因此『上一个连接的大序号』在新连接里仍然显得更新，可能把新世代的清单水位封住。**真正的隔离需要连接层给回调绑定会话 generation**；本类只在可靠通道上接受换代，并如实登记这个窗口，不假装它已经被解决。」
- 另见 43-47 行：「epoch 只由可靠通道建立……realtime 帧必须匹配一个已经由视图或回执建立起来的 epoch，自己不能凭空建立世代；建立之后旧世代的帧一律拒收」「换代由连接层（重连、换世界时的 `clear()`）保证被观察到」。
- **结论**：已提交的 `ConnectionEpoch`/`ProjectionSubscription`（`4acfe7c`）**不是重复机制**，正好补上既有代码点名缺失的『连接层会话 generation』；计划步骤 4「把连接代和规则代写入网络消息与客户端缓存键」与该缺口是同一件事。**不要**再在客户端造第二套水位判定。
- **下一增量（下一窗口执行）**：读 `network/BlueprintPlacementNetwork` 的解码/分发与主线程调度路径（`:438` 解码后 `QzArchitect.proxy.onProjectionView`；查 `addScheduledTask`/`schedule` 一类入口）与 `ServerProjectionRegistry.onPlayerLoggedIn:2438`，确定：①每连接/每登录如何分配会话代号（重连即换代）；②帧与排队回调如何携带该代号；③过期代号的任务在**执行前**被丢弃而不是执行后再纠正。**先写失败测试**：旧会话代号的排队回调（或帧）不得改变新会话建立的观察水位。

### 任务 9 连接层会话代号：可行性结论与增量范围（第 47 轮取证）

**上游事实（Qz-UILib，`D:/Code/MC/Qz-UILib`）**：
- `net/api/NetReceiveContext.java`（57 行）只暴露 `getSide()`/`getSenderPlayer()`/`getSenderPlayerAs()`/`runOnMainThread(Runnable)`，**没有连接/会话标识**，`service` 字段私有且无访问器。
- `net/api/NetService.java`：`sendCapabilityHandshakeToServer()`/`sendCapabilityHandshakeToPlayer(Object)`（`:295/:304`）是**传输层**握手（`sendMeta`），与任务 9 的**内容层**能力清单（内容→能力种类、契约版本、规则代）不同层，**不构成重复**；若将来要让清单上线，现有握手/信封是天然载体（记此备查）。断连由上游内部通知：`net/transport/vanilla/VanillaMixinTransport.java:89-93` → `NetService.onClientDisconnected()`（`:311`，仅失败 pending 请求/流，不携带会话代号）。
- 结论：想从 `NetReceiveContext` 直接拿到会话代号必须**改上游公共 API**（属于「公共兼容承诺」这一高影响边界，需用户确认）。**本轮裁决：不走跨仓改动**，改由业务仓自持会话代号。

**业务仓可用信号（本地即可实现）**：
- 服务端已有钩子：`ServerProjectionRegistry.onPlayerLoggedIn:2438`、`ServerBlueprintLimitRegistry.onPlayerLoggedOut:121`（注释还明确「`NetReceiveContext.runOnMainThread` 队列内，因此同一玩家的连续请求按到达顺序处理」）。
- 客户端：全仓**没有** `ClientDisconnectionFromServerEvent` 监听（grep 无命中），但可本地新增一个断连监听，或复用客户端既有的连接重建路径。
- 排队点（缺口所在）：`network/BlueprintPlacementNetwork.handleInbound:340-355` 与 `handleProgress:357-370` 在**网络线程**取 `frame`/`side`/`sender`/`sequence` 后 `context.runOnMainThread(...)`，**捕获的内容里没有会话代号**，故旧连接的排队任务会在新会话里照常执行 —— 这正是 `ProjectionProgressState` 文档 57-60 行登记的那个窗口。

**本增量范围（下一窗口执行，一个提交）**：
1. 新建 `network/SessionEpochs`（平台无关）：`current()`、`advance()`、`isCurrent(ConnectionEpoch)`；**先写失败测试**（测试类 `SessionEpochsTest`，红用桩、绿用实现，红证据必须是断言失败）。
2. 在 `handleInbound`/`handleProgress` 里于网络线程捕获当前代号，进入 `runOnMainThread` 的 Runnable 内**执行前**校验：非当前代号直接丢弃并记日志。
3. 换代触发点必须同批接上（否则守卫是死代码）：服务端在 `onPlayerLoggedIn`/`onPlayerLoggedOut` 换代（按玩家），客户端在断连事件换代。
4. 完整体检：筛选测试 + `gradlew build` + `git diff --check`，提交信息按计划步骤 4 口径（连接代只用于丢弃过期增量，协议版本常量不动）。

## 任务 9：主体已完成（提交 c6bf3ee、9ae51f2、722adad）

- `722adad`「功能：建立能力协商与投影授权（能力声明上线与每玩家连接代）」：
  - 协议：新增 `KIND_CAPABILITY_DECLARE=43`（C2S），编解码带界（内容 ≤16384、种类 ≤64、模组 ≤1024、文本 ≤256 字节），拒绝重复模组/内容、非法 ContentId、非法环境与尾随字节；新增结果码 `CAPABILITY_REJECTED(5)` 与中英文案。placement VERSION=0 不动。
  - 服务端：新建 `server/ServerSessionRegistry`（每玩家会话：进程级单调连接代 + 最近一次能力协商结果；登出即移除，重登必得新代）。网络线程懒建会话，登录事件前到达的帧不会被丢。
  - 网络：移除全局 serverSession，`captureSession(side, sender)` 在网络线程捕获代号、主线程执行前校验；CREATE 在能力缺失/被拒时回 `CAPABILITY_REJECTED` 并记 warn；其余操作仍走既有归属/作用域检查。
  - 客户端：`ClientBlueprintLimitSync` 在「换了连接」判据上先发能力声明、再发上限请求（可靠通道保序）。
  - 红证据：桩实现下 `77 tests completed, 5 failed`（全部为断言失败）；绿：筛选通过，`gradlew.bat build --no-daemon` BUILD SUCCESSFUL，`git diff --check` 通过。
- 裁决与转移：
  - 授权保护「请求」（内容/库存检查、建造权限），不改变投影视图可见性；`buildView`/`broadcastView` 全局广播语义未动。
  - `ProjectionSubscription`/`authorize(player, projectionId, View, epoch)` 目前只有测试消费者 → 转任务 13（全息/HUD 订阅）接真实消费者；规则代写入读数/客户端缓存键同转任务 13。
  - IMP-3 写侧字符串预算仍未落地（任务 9 的能力声明未涉及 QZBP 写侧），继续作为承接债务，在任务 16 前处置或登记为阻塞。
- 已送独立评审（只读子代理 a46635ee），重点：正常配置下两端清单须协商为 MATCHED，不得误拒 CREATE。

### 任务 9 评审（a46635ee）与修复提交

- 评审结论：正常配置（integrated / 同 jar 专用服）不会误拒 CREATE；另有以下问题，均在「修复：任务 9 评审意见」提交中处理：
  - 会话懒建竞态：旧连接在登出后才读到的帧会为已登出玩家新建会话，重登后被沿用。修复：会话绑定玩家实例；登录事件 `begin(uuid, 实例)` 开会话（同实例懒建的会话沿用，保住首帧声明），网络线程 `epochOf(uuid, 实例)` 对非所属实例返回 null（帧被丢弃）；`end(uuid, 实例)` 只结束所属实例的会话（顶号时旧实例迟到的登出不作废新会话）。残留：旧实例迟到帧懒建的会话按 UUID 占一项，下次登录或停服时清除（已写入类注释）。
  - 重复能力种类被静默去重 → 整帧拒绝；「分配前拒绝」注释改为「限制单帧条目数」。
  - 测试接缝：去掉 `Supplier<CapabilityManifest>` 构造参数，`declare` 直接用本进程冻结快照；测试改用 `ContentRulesTestSupport` 发布规则。
  - 无消费者字段：环境事实从声明帧移除（两端只能声明未知、服务端只用自身环境），删除 `CAPABILITY_MAX_MODS`；编码遇已知环境显式拒绝而非静默丢弃。规则代保留在帧内（生产者为真实快照代号），消费者转任务 13（读数 / 客户端缓存键）；`Result.agreed()`/PARTIAL 同转任务 13 授权消费。
  - 客户端声明与上限请求各自记账、各自重试，互不连带失效。
  - 文案改为与实际判据一致（未声明 / 协议版本或适配契约不一致 / 无共同内容）。
  - 测试：超限用例改为种类数超限且后随足量合法条目（去掉上限检查即解码成功）；新增重复种类拒绝；删除中文诊断字面量断言；新增「两端独立装配（单测只能装配宿主贡献者，原版目录需要方块注册表）必须协商通过」；新增旧实例迟到帧、顶号迟到登出、首帧先于登录三条会话用例。
  - 红证据：新测试先于实现编译失败（`begin(UUID,Object)` 等 18 个找不到符号）；绿：筛选通过，完整 build 1149 测试 0 失败，`git diff --check` 通过。
- 登记为债务 / 待用户确认（未改）：
  - 契约版本是全体贡献者契约拼接串的整体相等比较：将来只在服务端装一个带 `AdapterSupport` 的第三方适配器，会让所有客户端创建被整体拒绝，与「内容取交集、不支持记 PARTIAL」矛盾。当前无任何生产 `AdapterSupport`，恒为 "none"，不会触发；应在首个 `AdapterSupport` 生产者落地时改为按贡献者逐项比较。
  - 判据实际拦不住「内容 id 相同、语义不同」的两个构建（契约恒 none、实验期协议版本不递增）。
  - 新 wire kind 43 与结果码 5（原空码位）属于 wire 协议 / 错误码语义变更：计划批准了能力声明与服务端拒绝，但具体码值需在最终汇报中请用户确认。
  - 门禁只挡 CREATE：能力被拒或未声明的会话仍可对已有投影发操作（沿既有归属/作用域检查）；计划步骤 1「普通客户端不能请求未授权投影」随任务 13 订阅授权落地，勾选时不算完成。
  - `readText` 宽松 UTF-8 替换：只会导致多一次拒绝，不会放行，暂不改。

## 任务 10：持久化投影库存与结算责任（提交 bad94c0，已评审并修复）

- 实现：
  - 新建 `SettlementRecord`（含 `Origin`：来源适配器 ID、契约、有效目标代）、`ReclaimRecord`、`PersistentInventoryLedger`、`InventoryRecovery`；`Projection` 持有责任账（`getInventoryLedger()`），账与容器 B 同一份存档提交。
  - 责任口径：`reserve` 只接受 DELIVERY，按未预留余额从 B 扣款；同键同条款重放返回 false 且不二次扣款，条款不同拒绝；已交付永不返还；无效果只在责任终结时一次性形成一笔返还（每键至多一笔）；`markUnknown` 必须覆盖全部余下单位，转 SETTLING 并记原因，不退款；返还经 `MaterialBuffer.creditReturn` 回到 B，不计入 S。
  - 重放（`InventoryRecovery.replay`）：RESERVED 整笔撤回，ATTEMPTING 余下单位转未知（原因 `interrupted-during-attempt`），SETTLING 原样，最后入账未入账返还；幂等。写前约定写进类注释：生产者在世界写之前先把责任推进到 ATTEMPTING 并落盘。
  - 存档 `ProjectionCodec` VERSION 3→4：在期初余额之后、蓝图之前追加责任段，原样保存键、动作码、材料身份、来源三元组、四个计数、状态码、原因、返还额与未入账返还；解码经 `InventoryTransfer.restore` 逐条重验计数与状态，不一致即损坏；动作码/状态码显式冻结。CLOSING 带未尝试、尝试中或未入账返还时写读两侧都拒绝。
  - `UnitChargeReceipt` 退款向量改为材料账预检时复制的独立不可变向量，不再别名扣款向量（提交阶段仍不分配）。
  - 注册表：装载时先重放再归一在途状态（有改动即落盘）；`lockClosing`（取消 / REMOVE / 停机接管共用）先重放再冻结期初余额；接管中止在途作业后重放（CLOSING 除外）并落盘。重放失败只记录，不阻断装载。
- 证据：
  - 红：桩实现下筛选 47 测试 21 失败（UnsupportedOperationException 与版本/别名断言失败）；注册表接线测试在撤掉接线后 2 失败（`expected:<10> but was:<6>`）。
  - 绿：筛选 63 测试 0 失败；`gradlew.bat build --no-daemon` BUILD SUCCESSFUL，1169 测试 0 失败 3 跳过；`git diff --check` 通过。
- 计划偏离（记录，未请示即采用的最小形状）：
  - `reserve` 多一个 `SettlementRecord.Origin` 参数：计划步骤 3 要求保存来源适配器 ID/契约代与有效目标代，只能在登记时传入；返回 boolean（新扣款 / 幂等重放）而非计划签名中的 `PersistentInventoryLedger`。
  - `replay(ProjectionSnapshot, …)` 映射为 `replay(Projection, …)`：仓内没有 `ProjectionSnapshot` 类型，不为此新建。
  - 未修改 `ProjectionState`、`ProjectionStore`：未出现需要新投影状态或新存储行为的判据（v3 旧档照既有版本拒收链留在原处，已加 v3 拒收用例）。
  - 新增 `server/InventoryReplayWiringTest`（计划未列）：钉住装载与冻结终结责任前的重放接线。
- 承接债务：
  - 责任账尚无生产者（任务 11/12 的容器事务与建造扣款接入）；BUILD 未因 SETTLING 设闸——无解决路径时设闸会永久卡死投影，待生产者与解决路径落地时再定。
  - CLOSING 期间若将来有 SETTLING 被解决为无效果，返还入账会超过冻结期初余额，写侧会拒绝落盘：需在任务 12 生产者落地时定下「终结后的返还归属」（并入交付或记新责任）。
  - 终结条目作为幂等键永久保留，上限 65536 条，满额拒绝新扣款；键粒度由任务 11/12 生产者决定后再评估回收。
  - 已交付 / 未交付 / 未知 / 返还四个合计只有测试消费者，显示消费者随 HUD（任务 13/14）接入。

### 任务 10 评审（a031392f）与修复提交

- 评审结论：无阻断；重要 4 条、次要 8 条。以下在「修复：任务 10 评审意见」提交中处理：
  - 重要 1（删档丢 SETTLING）：取消 `finishClosing` 与 REMOVE `onRemoveSettled` 删档前经 `retainsUnresolvedTransfers` 守卫——仍有未证明效果的责任时保留存档与 CLOSING，回报 `STATE_NOT_ALLOWED`（复用既有码，不新增 wire 码），责任被证明后下一次终结请求删档。账新增 `hasUnresolvedTransfers()`。
  - 重要 2（reserve 布尔歧义）：同键同条款但已离开 RESERVED（尝试中、未知、已终结/已撤回）一律 `IllegalStateException`、零改动；false 只表示「仍为 RESERVED 的重放，扣款仍在，可继续 beginAttempt」。约束任务 11/12 生产者：键必须带每次尝试的代，不能跨重试复用。
  - 重要 3（重放失败仍冻结）：`lockClosing` 改为返回 boolean，自己执行重放，失败即不冻结、不改状态；取消回报 `SERVER_STORAGE_UNAVAILABLE`，REMOVE 在冻结失败时回报存储不可用且不推进 `lastRemoveRequestId`，停机接管记 ERROR 且不落盘。`replayInventory` javadoc 改为如实描述「失败前已收敛的条目留在内存，仍是合法状态」。
  - 重要 4（解码逐状态不变量无证据）：新增 `restoreRejectsCountsThatFitTheChargeButNotTheirState`，每条篡改记录都不超过扣款合计，并先以同形状合法记录做基线；变异验证：把 `InventoryTransfer.restore` 的逐状态判据改为恒真后该用例失败（已还原）。
  - 次要 5：解码同时捕获 `ArithmeticException` 转 IOException。
  - 次要 7：RESERVED / ATTEMPTING / CANCELLED 带原因即拒收。
  - 次要 11：`Origin` javadoc 写明契约代以字符串保存、只做相等比较。
  - 次要 12：`creditReturns` 预检阶段显式检查未决信用凭据（`MaterialBuffer.requireNoPendingCredit` 改为包内可见），新增用例。
- 证据：红——新测试编译失败（`hasUnresolvedTransfers` 找不到符号，3 处）；绿——筛选 55 测试 0 失败；`gradlew.bat build --no-daemon` 1175 测试 0 失败 3 跳过；`git diff --check` 通过。
- 未处理（登记）：
  - 次要 6（责任段字节上界 / 终结条目回收）：随任务 11/12 生产者确定键粒度后再定，已在承接债务中。
  - 次要 8（接管后重放不广播）：调用方随后都会广播，影响小，不改。
  - 次要 9（无消费者 API）：合计与 `reclaims()` 显示消费者随任务 13/14；`resolveUnknown*` 的解决路径随任务 12/13。需在最终汇报请用户在「计划要求分开显示」与「无消费者不建」之间拍板。
  - 次要 10：S 断言在 S 为空的前提下偏弱、v3 伪造旧档用例价值低、`InventoryReplayWiringTest` 反射与临时目录不清理——暂不改，最终评审再看。

## 任务 11：放置桥与流体容器事务（提交 b8514fb）

- 实现：
  - 放置桥单一匹配入口 `matchTarget`：`probeTarget`、`matchesStateBeforeWrite(ObservedWorldCell, 有效目标)`、`matches(ObservedWorldCell, 有效目标)` 共用。液体目标先经同一解释快照观察源性质，非源目标（流动/下落/无法判定）拒绝比较（IAE）而不是答成「已满足」；世界格按源语义比较（任何可证明为同一流体源的状态都算，原版流动水 0 级也是水源）；固体保持方块、精确 metadata、组件存在性/精确组件比较不变。`targetFluid(有效目标)` 给 APPLY 复核用。
  - `PlacementStateResolver.observeFluid(id, state)` 默认 null（不声明源判定的平台无法证明任何液体为源）；`MinecraftContentRules` 覆写为经 FLUID_SOURCE 能力观察（与捕获侧同一入口，坐标恒为原点）。`PlacementTargetResolver.prepare` 在三种模式下一致把非源液体目标判为 UNSUPPORTED。
  - 核心：`ObservedWorldCell`、`VerificationResult`、`PlacementVerification.verify`（跳过类不参与；放置类走端口 `matches`；REMOVE_MATCHED 要求 `isEmpty`；写入成员无绑定即 ISE）；`PlacementObservationPort` 增 `matches`；`PlacementActionPlan.Builder.bind` 为写入成员冻结核对绑定（跳过类 IAE、目标与动作不符 IAE、未登记/重复绑定 ISE），计划只读暴露 `binding(index)`。
  - `InventoryEffect.Disposition`（CHARGED / ALREADY_SATISFIED / AWAITING_MATERIAL / NOT_APPLICABLE），原构造器即 CHARGED；`notCharged` 不带任何计数。
  - 账本合法返回物：`SettlementRecord.LegalReturn`（身份 + 每单位返回数，none 为空）作为冻结条款的一部分（同键重放返回物不同即条款不同）；终结时按 delivered × perUnit 一次形成，`creditReturns` 两条线全量预检后整笔入 B（不计 S）；`requiresReplay`/`pendingSettlements` 计入未入账返回物；扣款前预检 charged × perUnit 可计数（否则 IAE、零改动）；`covers` 只读查 B 余额。存档每条记录末尾追加：存在标志（0/1）、[身份 + 每单位数]、返回物数额、未入账返回物；恢复重验数额 = 终结时 delivered × perUnit、未入账只能为 0 或整笔、none 必须为 0。VERSION 4 未发布，原地扩展。
  - `blueprint/fluid/FluidContainerTransaction`：一个事务 = 一个原供料单位；`of` 要求动作为同一需求、整份消耗且无剩余、非部分充填、返回物身份与声明一致（EMPTY ⇔ 非 null）。`integration/minecraft/PlacementContainerTransaction.freeze` 只读：物品无法还原、容器不支持、流体/容量不符、部分充填一律 UNSUPPORTED，不碰 B。
  - `MinecraftFluidContainerAdapter.legalReturn`（原版：EMPTY → 空桶身份，NONE → null，PARTIAL → IAE）。
  - `MinecraftFluidPlacementAdapter.applyFluid(需求, 事务, WorldWriteContext)`：事务需求不符 IAE → 目标非同流体可证明源 NOT_APPLICABLE → 写前比较已满足 ALREADY_SATISFIED（不扣款不写）→ B 不足 AWAITING_MATERIAL → 扣款（同键已扣 ISE，键须每次尝试新代）→ ATTEMPTING → 写前落盘钩子（false 或抛出即不进世界，证明无效果退原供料）→ 世界写：ACCEPTED 交付并入空桶；NOT_ENTERED 退原供料一次；其余 SETTLING（原因只记异常类名或回执种类以保证有界可编码，完整异常写日志），不退款、不回滚。返还入账失败（溢出/未决信用）留账等重放。
  - 单位契约：原版源液体计价由 1 改为 `VanillaFluidContainerAdapter.BUCKET_UNITS`（一源方块 = 一桶 = 1000 单位），与容器供料同一口径；`VanillaMaterialRulesTest` 改为断言一桶恰好整份满足一个源方块的需求。
- 证据：
  - 红：新测试先于实现编译失败（`ObservedWorldCell`、`PlacementVerification`、`FluidContainerTransaction`、`LegalReturn`、`observeFluid` 覆写等找不到符号 / 不覆盖超类方法）。
  - 绿：筛选 5 个测试类 37 测试 0 失败；`gradlew.bat build --no-daemon` 1204 测试 0 失败 3 跳过；`git diff --check` 通过。
- 计划偏离（记录）：
  - 未新建独立 `PlacementWorldBridge` 接口：桥已是唯一实现，匹配入口加在既有 `PlacementObservationPort`（核心 VERIFY 只依赖端口）。
  - VERIFY 做成核心静态 `PlacementVerification.verify(计划, 端口)`，绑定随计划冻结，不放进桥。
  - 生存模式容器 NBT 省略已由既有模式适配器处理，本任务不改 `MinecraftTileEntityDataAdapter`、`PlacementItemCostResolver`。
  - 创造模式不经过容器事务，由任务 12 编排层绕过；`applyFluid` 与 `verify` 的生产消费者随任务 12 接入。
  - `reclaims()` 仍只列无效果返还，不列合法返回物（二者身份不同，混列会重键）；显示消费者随任务 13/14 定。
- 承接债务（任务 12）：CLOSING 冻结期初余额之后才入账的合法返回物同样会超过期初（与任务 10 债务同源）；每次尝试的转移键代；SETTLING 解决路径。
- 最终汇报需请用户确认：流体单位契约「一源方块 = 1000 单位」。

### 任务 11 评审（独立评审 b8514fb；修复提交 ffcce4c）

- 评审结论：无阻断；重要 1 条、次要 3 条、测试缺口若干，均对照源码核实。
  - 重要 1（REMOVE 遇非源液体硬失败）：属实——REMOVE 的 `slot()` 不经有效目标准备，`probeTarget` 对流动/下落液体目标抛 IAE，被移除循环的 `catch` 转为 `failAt`，与 spec §8「忽略位置不清理已有方块」冲突。修复：`probeTarget`（未经准备的探测入口）对非源液体目标答「不匹配」，移除循环据此跳过；`matches` 与写前比较仍严格拒绝。
  - 次要 2（写前落盘只捕获 RuntimeException）：属实，改为与桥同口径捕获 `RuntimeException | LinkageError | StackOverflowError`，按证明无效果结算。
  - 次要 3（VERIFY 单成员异常中断整段）：属实，`PlacementVerification` 对单成员观察异常记为该成员不一致；缺绑定仍 ISE（结构错误，不是观察失败）。未在 `bind` 处校验目标可比较——核心 `bind` 无从解释液体，准备阶段已排除，VERIFY 兜底即可。
  - 次要 4（flowing_* 0 级源计价缺口）：属实，计价分支按静止流体 id 接受 `flowing_water`/`flowing_lava` 的 0 级；`VanillaCoverageTest` 把 flowing_* 从「无物品边界」移到流体分支（非 0 级仍须显式拒绝并说明原因）。
  - 测试缺口：补 MAY_HAVE_CHANGED 非异常拒绝 → SETTLING（原因 `world-write-rejected`）、写前落盘抛 Error、返还推迟留账、未落盘尝试后账本已终结、重启后 SETTLING → `resolveUnknownDelivered` 合法返回物只形成一次；删去 `BUCKET_UNITS` 自证断言。REMOVE 回归以桥契约测试覆盖（`probeTarget` 答 false 时移除循环的跳过路径已由既有 `removalRetriesUnloadedCellAndPreservesMismatchedWorld` 覆盖）。
- 证据：红——4 个新测试失败（NoClassDefFoundError 穿透、2 处 IAE、flowing_water 计价 UNSUPPORTED）；首次完整 build 暴露 `VanillaCoverageTest` 旧边界断言，按新语义调整；绿——筛选 6 类 101 测试 0 失败；`gradlew.bat build --no-daemon` 1211 测试 0 失败 3 跳过；`git diff --check` 通过。

### 任务 12 侦察结论（先观测后行动）

- **阶段机已存在，且比计划多三个成员**：`server/ServerProjectionRegistry.java:2955` 的 `BuildJob`（包内可见，`implements ProjectionJob, BlueprintJob`）已具 `enum Stage { DEFINITION, PREFLIGHT, APPLY, FINALIZE, NOTIFY, RELEASE, SETTLING, DONE }`（`:2970-2984`），注释（`:2957-2968`）说明相位在有界工作片内循环、`DONE` 只在结算与资源责任全部收敛后设置。计划 371 行的 `BuildStage { PREFLIGHT, APPLY, FINALIZE, VERIFY, NOTIFY, RELEASE }` **缺的正是 VERIFY**。
- **裁决（偏离记录，容器＝任务 12 步骤 3）**：**不新建 `server/BuildStage.java`**。新建平行枚举会与既有 `BuildJob.Stage` 重复，且既有枚举已含 DEFINITION/SETTLING/DONE 三个计划未列的语义；按仓规「上层语义应对齐已存在的实现实体」与「必须优先复用既有能力」，改为**在既有阶段机上补 VERIFY 相位**。若后续证明需要独立文件，再按该容器的评审意见回退。
- **无消费者的已建能力（第一增量的目标）**：`blueprint/placement/PlacementVerification.verify(PlacementActionPlan, PlacementObservationPort)`（`:16`）与 `blueprint/placement/VerificationResult` **全仓无生产调用**（唯一相关命中是 `PlacementActionPlan:79` 调用同类的 `isSkip`）；任务 11 账本亦自记「`applyFluid` 与 `verify` 的生产消费者随任务 12 接入」。
- **第一增量（下一窗口执行，先红后绿）**：把 VERIFY 接进 BUILD 流水线 —— ①读 `BuildJob` 的阶段驱动循环（tick/advance 与各相位处理，`:3195` 附近的 `BlueprintWorkRunner(new PlacementWorkPlan(segments), new BuildOperation())`）与 `server/PlacementJobTest` 的夹具入口（注释 `:2953-2954` 已说明同包用例要驱动真实建造阶段机、注入状态解析端口）；②**先写失败测试**：VERIFY 相位存在且顺序为 FINALIZE → VERIFY → NOTIFY；`VerificationResult` 的 warning/不一致成员**不得**退掉已判成功的单元（对照计划 379 行「VERIFY warning 不退已判成功单元」）；③实现最小接线（VERIFY 消费 `PlacementVerification.verify`，结果并入既有结算/通知路径，不新建并行结算结构）；④筛选测试 + 完整 build + `git diff --check` + 单独提交。

### 任务 12 第一增量旧裁定（已被下述主控更正取代，保留历史）

- 尝试：按计划 379 行「VERIFY warning 不退已判成功单元」，把 `Stage.VERIFY` 插在 FINALIZE 之后、NOTIFY 之前，由 `PlacementVerification.verify(segmentActionPlan, worldObservation)` 做段级核对，只记 warning 样本、不退款。
- **既有裁定反证**：`PlacementJobTest.worldChangesAfterFinalizeDoNotTriggerVerificationOrRefund`（`:1387-1408`，注释原文「FINALIZE后世界变化不再引入VERIFY扫描、漂移警告或退款」）要求 FINALIZE 之后不得再引入核对；实测插入后该用例改报「必须真实推进到目标阶段 expected:<NOTIFY> but was:<DONE>」——阶段粒度变化使 `advanceTo(NOTIFY)` 观察不到 NOTIFY。
- **实测规模**：插入后 `PlacementJobTest` 由「63 tests completed, 1 failed（我的红）」变为「63 tests completed, 21 failed」，多数为 `PLACEMENT_FAILED`。直接原因：`PlacementVerification.verify` 对**没有冻结绑定**的写入成员抛 ISE（其 javadoc 自述「写入成员没有冻结绑定……没有目标就无从核对」），说明段级动作计划在建造路径上并不保证每个写入成员都有绑定。
- **裁定**：**撤销本次接线**（枚举成员、switch 分支、`verifySegment`、`recordVerificationMismatch`、进度映射、导入、新增测试一并撤销），`ServerProjectionRegistry` 恢复原样，`PlacementJobTest` 全绿（`BUILD SUCCESSFUL`）。`PlacementVerification.verify` 的生产消费者不在这里，按计划任务 13 的服务端持久观察（`ProjectionObservationService`/`ObservationInvalidation`）接入，届时另起增量先红后绿。
- **偏离记录（容器＝任务 12 步骤 3）**：任务 12 不新建 `BuildStage`，也不在建造阶段机新增 VERIFY 相位；计划 371 行 `BuildStage` 六成员里，VERIFY 由任务 13 的观察服务承担，其余五成员已由既有 `BuildJob.Stage` 覆盖。
- **本增量唯一有效红证据**：桩状态下 `PlacementJobTest` 63 tests completed, 1 failed，断言消息 `必须真实推进到目标阶段 expected:<VERIFY> but was:<DONE>`。
- **环境踩坑（务必遵守）**：本机 cmd 的当前目录搜索被禁用，`cmd.exe /c gradlew.bat` 报 `'gradlew.bat' is not recognized as an internal or external command`，会让 gradle **根本没启动**而读取到**过期 XML**、把旧结果误读为红。调用 gradle 必须用 `gradlew.bat` 的**绝对路径**（实测绝对路径 EXIT=0）。

### 任务 12 主控更正：恢复瞬时只读 VERIFY

- 旧“不接 VERIFY”裁定已撤销；AGENTS 固定流水线与原计划 371/379 行优先于旧测试。`advanceTo` 未观察到短暂阶段是夹具粒度问题，不能变更规范。
- 在既有 `BuildJob.Stage` 补 `FINALIZE → VERIFY → NOTIFY`，PREFLIGHT 冻结候选写成员有效目标；只核对实际写入成员。观察漂移只记 warning，不退款。逐成员复用 `PlacementVerification`，遵守同一工作预算。
- 来源供料必须实际进入 S/B：容器贡献声明合法样本，流体需求统一转换给现有 escrow、动态补料及材料读数。缺料失败仍保留需求，重新 BUILD 可从真实玩家主物品栏补料。

### 任务 12 实现与验证完成

- 真实行为红：`fluidOnlyBuildWithoutContainerMustNotWriteForFree` 曾在无容器时写世界一次、收费为零；修复后缺料零世界写，需求读数保留，补水桶后实际来源供入 S/B，交付仅返空桶。
- 流体首写前持久 ATTEMPTING；可信无效果返原料一次，新尝试使用新 TransferKey。已知 ACCEPTED/NOT_ENTERED 的结果保存失败，经生产 SETTLING 重试在存储恢复后收敛，不重复写世界或返还。
- 原版同步写没有可信事后回执查询：真正 UNKNOWN 持久未决，重启重放、取消、停机、当前空气或流走不构成无效果证明。直接 resolveUnknownDelivered 仅验证账本 API 与 CLOSING 收款人，不宣称生产恢复能力。
- VERIFY 核对实际成功成员（含跨片伙伴），预检冻结全部候选目标；漂移与可识别的不可读仅计 warning，不追溯退款。修复 FINALIZE 消费 appliedCells 导致核验漏成员，以及终态释放预留误清未消费需求。
- 最终筛选 EXIT=0：4 suites / 72 tests / 0 failures / 0 errors / 0 skipped。完整 build EXIT=0：163 suites / 1221 tests / 0 failures / 0 errors / 3 skipped；统计来自当次 XML 程序汇总。初次完整 build 仅因新增测试通配导入违反 Checkstyle 失败，修复后已全量重跑。
- 未启动实机；任务 13–16 未实施。任务无对应 issue：本仓尚无远端与 issue 体系，本次由编号设计任务派工。原始日志与最终提交哈希见工作站 task-12-report.md。

### 任务 12 首轮评审修复：动态流体付款与 NORMAL 来源供料

- Important 1 有效红：真实 DYNAMIC 在 PREFLIGHT 匹配后、APPLY 前源消失，无容器仍免费写一次；有容器也未在首写前扣除。修复以同代冻结价格识别流体资源，漂移重新登记 D 并选取整件事务；无事务零写、保留需求，有事务复用持久 ATTEMPTING。现有未消费事务参与容器分配，避免重复承诺；未漂移匹配在 DYNAMIC/冻结模式均零费。
- Important 2 有效红：真实 NORMAL 的纯流体来源预算已 VALID、请求 SUCCESS，主栏两水桶仍为两桶。来源预算现独立累计语义流体，物品与流体在同一代次/前缀门整片原子提交；NORMAL 使用同代容器贡献者把预算映射为精确物品需求，以 S 抵扣，经既有 escrow 写入 S/B 与磁盘。实际取走一桶后，B 即使已消费，重复 NORMAL 仍不会过供。
- 持久缓存裁决：当前格式不保存语义流体正文，恢复后 VALID/PARTIAL 主动重算；不能从空物品正文证明蓝图免费。代价是重启首次使用多一次扫描，同会话复用完整语义预算；规则代与预算代在供料提交前再次核对。未修改协议版本。
- Minor：旧测试注释改为 FINALIZE 后瞬时只读 VERIFY 记录漂移 warning、不追溯退款。
- 相关筛选 EXIT=0：7 suites / 175 tests / 0 failures / 0 errors / 0 skipped。最终完整 build（含 checkstyleMain/checkstyleTest）EXIT=0：163 suites / 1225 tests / 0 failures / 0 errors / 3 skipped；当次 XML 程序汇总并归档。流体片溢出、重复/迟到前缀、换代清空、恢复重算与既有普通收费/持久结算均通过。
- 原始红/绿/build 日志、逐次 XML 汇总及最终提交见工作站 task-12-fix-report.md。仅本地增量提交，未实机验证；提交后等待独立复评，未放行任务 13。
