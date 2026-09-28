# 统一可编辑 HUD、源流体建造与动态全息实施计划
> **面向 agent 执行者：** 必需子技能：使用 subagent-driven-development（推荐）或 executing-plans，按任务逐个实施本计划。步骤使用 - [ ] 复选框跟踪。

**目标：** 将已认可的 QZBP 语义兼容、来源追溯、权威捕获、库存恢复与持久结算，与统一可编辑 HUD、仅源流体建造、生存流体容器供料及持久投影动态全息合并为一条可独立执行的实现路径。完成后，服务端以同一代有效目标驱动匹配、计价、安装、观察和结算；客户端只消费服务端事实并通过 Qz-UILib 展示；所有未知、未观察、无效果和渲染降级状态都有可恢复的持久语义。

**架构：** 先建立平台无关的来源/内容/库存/目标/观察/责任值，再由 Minecraft 适配器实现原版和声明支持的 Mod 行为；服务端按冻结的规则代、目标代和责任账本串行推进 BUILD；客户端订阅授权的投影读数和观察增量，使用同一目标分类驱动逐格全息与两个可编辑 HUD。旧的语义兼容计划被本计划任务 1 至任务 12 吸收，本计划是唯一执行入口；该旧文件不再单独执行。

**技术栈：** Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、GTNH 2.9.0-beta-3、JDK 25、jabel、Java 8 bytecode、JUnit 4、Gradle、现有 Qz-UILib 4.11.0-4-0.40+883888b20e-dirty-dev API。客户端 UI 使用 Qz-UILib 的 ClientHudService、HudSpec、HudEditService、HudEditTarget、Signal/Computed、SceneNode 和布局存储；服务端与 blueprint 核心不依赖 UILib、客户端或 GL。

**Spec：**

- [统一可编辑 HUD、源流体建造与动态全息设计](../specs/2026-09-27-hud-source-fluids-live-holograms-design.md)
- [QZBP 语义兼容、权威捕获与库存恢复设计](../specs/2026-09-27-qzbp-semantic-compatibility-design.md)
- [本计划吸收的前置任务底稿](2026-09-27-qzbp-semantic-compatibility.md)

## Global Constraints

- QZBP 直接使用 FORMAT_VERSION=3；捕获协议直接使用 VERSION=2；放置协议直接使用 VERSION=0。未发布阶段可以替换 wire 定义，不增加兼容层、双轨读取或版本迁移分支。
- blueprint/** 的 Java 代码及其端口签名零 net.minecraft、net.minecraftforge 依赖；common/server 不导入客户端、GL 或 UILib 类型。Dedicated server 类加载不能触发客户端初始化。
- 禁止 Mixin、AT、Coremod、ASM；禁止在 Architect 中另建 UI、拖拽、缩放、字体度量或主题系统。所有 UI、编辑、布局和缩放复用 Qz-UILib。
- 服务端是唯一事实源。客户端不能凭渲染匹配授予执行权、修改世界、计价、退款或证明交付；客户端缺包、乱序和渲染失败只能改变展示层。
- 语义链固定为可信观察/解码 → 来源解释 → 显式语义迁移 → 整体空间变换 → 模式有效目标 → 匹配/计价/安装/核对。ConversionResult 只有 UNCLAIMED 能继续候选；LOSSY 默认拒绝执行；FAILED 保留 cause；UNSUPPORTED 与 UNOBSERVED 不得伪装为空气。
- BUILD 只按服务端主线程串行世界写入，阶段固定为 PREFLIGHT → APPLY → FINALIZE → VERIFY → NOTIFY → RELEASE；首个世界副作用前完成该安装单元全额扣款。失败保留现场，不回滚；已交付不退款；证明无效果只返一次；效果未知持久化为 SETTLING。
- DELIVERY 与 RECLAIM 分离。返回物进入投影材料容器并显示，不计入玩家累计供入 S；MOVE 零世界写且不改变 S、B 或来源预算；取消和重启不能复制容器、源物料或返还责任。
- 流体只把可可靠判定的源方块纳入捕获；流动、下落和无法证明为源的状态分别保留为明确忽略或未知，不转成空气，不触发清理；放置旧蓝图时再次过滤非源目标，源方块产生的自然流动不扩张目标。
- 进度按目标位置统计：已满足、待建、内容未完成、待确认、不支持五桶互斥；明确忽略和模式不参与位置排除。区块卸载、订阅停止、观察淘汰、目标/规则代变化和乱序回包都会使旧完成读数失效。
- 新增缓存必须有明确的跳过重算对象、代次/区块失效条件、有界容量和释放动作；不强制加载区块，不每帧全量扫描，不由可见区域外推全局完成。
- 每个实现任务先写能证明真实回归的失败测试，再做最小实现；随后运行筛选测试、仓库完整 build、diff --check 和目标路径审查，最后只提交该任务文件。纯文档阶段不运行产品 build，不把未运行的游戏、runClient*、runServer* 或 Mod 回调验证写成通过。

## Review Focus

- 是否只有一套 QZBP/捕获/放置事实定义，且来源、未知、忽略、UNOBSERVED、LOSSY、FAILED 在编解码、目标、执行和 UI 中保持区分。
- 是否能证明库存守恒和责任守恒：交付成功不退款、无效果只退一次、未知效果进入持久 SETTLING、RECLAIM 不制造 DELIVERY 退款，重启/取消/接管不复制材料。
- 是否在捕获和放置两端都排除非源流体，并区分缺料、不支持、未知效果、自然流走与无效果退款。
- 是否由服务端同代有效目标和观察状态驱动动态全息及 HUD；区块生命周期、局部变化、缓存释放和多个投影之间没有旧读数残留或全局外推。
- 是否所有 UI 编辑、缩放、布局保存和主题/字体/语言变化都经过 Qz-UILib 信号与存储；common/server/dedicated server 没有客户端或 UILib 类加载路径。
- 是否用针对真实回归链路的测试覆盖忽略过滤、语义匹配、流体容器守恒、持久责任重放、观察失效、状态分类和 HUD 关注对象；字面文本/布局快照不作为验收依据。

## 文件职责与依赖顺序

| 阶段 | 核心职责 | 主要文件边界 | 依赖 |
| --- | --- | --- | --- |
| 1 | 来源、捕获、语义、格式 | blueprint/model、blueprint/io、blueprint/adapter、integration/minecraft/vanilla | 无 |
| 2 | 流体和库存值 | blueprint/fluid、blueprint/inventory、blueprint/projection | 阶段 1 |
| 3 | 有效目标和服务端执行 | blueprint/placement、integration/minecraft、server | 阶段 1–2 |
| 4 | 授权观察和网络 | network、server/ServerProjectionRegistry、server/ProjectionStore | 阶段 3 |
| 5 | 客户端全息和 HUD | client/placement、client/render、client/*Hud、client/screen | 阶段 4 |
| 6 | 贯通验证和诊断 | src/test、docs、配置说明 | 阶段 1–5 |

以下任务按依赖顺序执行。每个任务完成后，执行其筛选测试、完整 build、diff 检查并单独提交；任务中的提交信息不引用不存在的 issue，若执行环境提供 issue 编号则在提交标题中补入该编号。

## 任务 1：定义来源观察、内容值和捕获完整性

**文件：**

- 新建 src/main/java/club/heiqi/qz_architect/blueprint/model/BlueprintContent.java、SourceManifest.java、EnvironmentManifest.java、ObservedContent.java、ConversionResult.java。
- 新建 src/main/java/club/heiqi/qz_architect/blueprint/capture/CaptureCell.java、CaptureObservation.java、CaptureCompleteness.java、CaptureIgnoreReason.java。
- 修改 src/main/java/club/heiqi/qz_architect/blueprint/model/ComponentData.java、ContentId.java、Blueprint.java 及现有捕获端口，补充未知和未观察的不可变值语义。
- 新建 src/test/java/club/heiqi/qz_architect/blueprint/model/BlueprintContentTest.java、src/test/java/club/heiqi/qz_architect/blueprint/capture/CaptureCompletenessTest.java。

**接口：**

~~~java
BlueprintContent.state(BlueprintState state, Map<ContentId, ComponentData> components,
    SourceManifest source, CaptureCompleteness completeness);
BlueprintContent.unknown(SourceManifest source, CaptureIgnoreReason reason,
    CaptureCompleteness completeness);
CaptureCell.observed(long localIndex, BlueprintContent content);
CaptureCell.unobserved(long localIndex, String cause);
CaptureCell.ignored(long localIndex, CaptureIgnoreReason reason);
ConversionResult<T>.kind() // UNCLAIMED, SUPPORTED, UNSUPPORTED, LOSSY, FAILED
~~~

- [ ] 步骤 1：先写失败测试。验证 EMPTY、UNKNOWN、UNOBSERVED、IGNORED 不相等；位置缺读保留 UNOBSERVED；unknown schema 和无法判定流体保留原始内容及 cause；BlueprintContent 的相等性包含来源代、组件所有权和 completeness。
- [ ] 步骤 2：运行 BlueprintContentTest 与 CaptureCompletenessTest，确认新类型缺失或断言失败。失败信息必须能区分未观察、明确忽略、未知内容和损坏载荷。
- [ ] 步骤 3：实现不可变值和守恒的 CaptureCell。所有集合复制后冻结；空状态只能由显式清理策略产生；禁止用 null 表示空气、未知、未观察或忽略；ConversionResult.FAILED 原样保留 cause 身份。
- [ ] 步骤 4：把来源和环境快照接入现有 Blueprint、捕获观察端口及诊断文本。来源快照包含 modId、版本、schema、适配器契约代和捕获时间代；执行端不得反向修改来源蓝图。
- [ ] 步骤 5：运行筛选测试、Gradle 完整 build、diff --check；检查 blueprint/** 无平台 import，提交：功能：建立来源观察与内容完整性值。

## 任务 2：建立库存值、字段所有权和交付责任契约

**文件：**

- 新建 src/main/java/club/heiqi/qz_architect/blueprint/inventory/InventoryContents.java、InventoryComponentCodec.java。
- 新建 src/main/java/club/heiqi/qz_architect/blueprint/projection/InventoryTransfer.java、TransferKey.java、InventoryAction.java、SettlementState.java。
- 新建 src/main/java/club/heiqi/qz_architect/blueprint/placement/InventoryEffect.java。
- 修改 src/main/java/club/heiqi/qz_architect/blueprint/model/ComponentData.java 的契约注释；不得引入库存平台类型。
- 新建 src/test/java/club/heiqi/qz_architect/blueprint/inventory/InventoryContentsTest.java、InventoryTransferTest.java。

**接口：**

~~~java
InventoryContents(List<InventoryContents.Slot> slots);
InventoryContents.Slot InventoryContents.Slot.empty(ContentId slot);
InventoryContents.Slot InventoryContents.Slot.present(ContentId slot,
    BlueprintContent item, long count);
InventoryContents.Slot InventoryContents.Slot.unobserved(ContentId slot);
InventoryTransfer InventoryTransfer.reserved(TransferKey key, long chargedCount);
void InventoryTransfer.beginAttempt();
void InventoryTransfer.confirmDelivered(long count);
void InventoryTransfer.confirmNoEffect(long count);
long InventoryTransfer.takeRefundable();
boolean InventoryTransfer.isResolved();
InventoryEffect(TransferKey key, Map<MaterialIdentity, Long> confirmed,
    Map<MaterialIdentity, Long> provenNoEffect, boolean unknown);
~~~

- [ ] 步骤 1：先写失败测试。验证重复槽位、非正 PRESENT 数量、long 溢出、EMPTY 与 UNOBSERVED 相等性错误都会拒绝；确认 5 个单位中交付 3 个后不可退款，剩余 2 个证实无效果后只能领取一次退款。
- [ ] 步骤 2：运行 InventoryContentsTest 与 InventoryTransferTest 确认失败。增加重复回执、回执超额、beginAttempt 后异常、RESERVED 取消和未知效果持久重放用例。
- [ ] 步骤 3：实现 v0 inventory 组件编码。编码稳定槽位 ID、显式空槽、物品语义、数量及已知字段标签；未知 schema 只由外层保留，codec 不猜读；物品自身包不递归计费。
- [ ] 步骤 4：实现责任状态机。每次变更先验证再提交；accounted = delivered + noEffect + unknown 必须等于 charged；DELIVERY 只能从 noEffect 领取退款，RECLAIM 独立记账，不能调用 takeRefundable。
- [ ] 步骤 5：运行筛选测试、完整 build、diff --check；提交：功能：定义库存语义与交付责任。

## 任务 3：接入适配器范围、字段所有权和显式语义迁移

**文件：**

- 新建 src/main/java/club/heiqi/qz_architect/blueprint/adapter/AdapterSupport.java、ContentMigration.java、ContentOwnership.java。
- 修改 src/main/java/club/heiqi/qz_architect/blueprint/adapter/ContributionDescriptor.java、ContributionRegistry.java、RuleSnapshot.java、src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java。
- 新建 src/test/java/club/heiqi/qz_architect/blueprint/adapter/AdapterSupportTest.java、ContentMigrationTest.java。

**接口：**

~~~java
interface ContentMigration {
    ConversionResult<BlueprintContent> migrate(BlueprintContent source,
        SourceManifest origin, EnvironmentManifest target) throws IOException;
}
AdapterSupport.VersionMatcher AdapterSupport.exact(String version);
AdapterSupport.VersionMatcher AdapterSupport.range(String minimum, String maximum,
    Comparator<String> comparator);
boolean AdapterSupport.acceptsSource(EnvironmentManifest source, SchemaRef schema);
boolean AdapterSupport.acceptsTarget(EnvironmentManifest target);
~~~

- [ ] 步骤 1：先写失败测试。验证原始版本可以使用 exact/range matcher；声明匹配但注册绑定缺失为 UNSUPPORTED；两个组件认领同一路径拒绝；UNCLAIMED、SUPPORTED、LOSSY、UNSUPPORTED、FAILED 结果不可混淆。
- [ ] 步骤 2：运行 AdapterSupportTest 与 ContentMigrationTest 确认失败。测试 LOSSY 未获授权不进入执行，FAILED cause 身份保留，未认领结果允许下一个候选继续。
- [ ] 步骤 3：实现范围筛选和字段所有权。复用现有 SchemaRange 与贡献者优先级；版本声明只筛候选，真实内容绑定再验证；同一原生字段不能由两个组件认领；archiveOnly 字段永不用于执行。
- [ ] 步骤 4：把来源/目标环境和 contractVersion 纳入 RuleSnapshot 与缓存身份。旧作业继续使用旧快照；配置/适配器变化生成新代；缓存按快照闭包释放，不以全 Mod 表相等作为兼容门槛。
- [ ] 步骤 5：运行筛选测试、完整 build、diff --check；提交：功能：声明适配范围并接入语义迁移。

## 任务 4：实现原版状态族、物品语义和原生残余证明

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaBlockStateEncoding.java、VanillaStateRule.java、MetadataStateFamily.java（迁移职责后改为 SemanticStateFamily）、BasicStateFamily.java、DirectionalFamily.java、AxisShapeFamily.java、AttachmentFamily.java、RailFamily.java、PairedStructureFamily.java。
- 修改 src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributor.java、VanillaContentCatalog.java、MaterialIdentities.java。
- 新建 src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftItemSemantics.java、NativeReferenceProof.java、vanilla/VanillaItemSemantics.java。
- 扩展 src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaStateFamiliesTest.java、VanillaCoverageTest.java；新建 MinecraftItemSemanticsTest.java。

**接口：**

~~~java
ConversionResult<BlueprintState> VanillaStateRule.capture(ContentId id, int metadata);
ConversionResult<BlueprintContent> MinecraftItemSemantics.capture(ItemStack stack,
    SourceManifest source);
ConversionResult<ItemStack> MinecraftItemSemantics.restore(BlueprintContent item, int count,
    SourceManifest source, NativeReferenceProof proof);
~~~

- [ ] 步骤 1：先写失败测试。覆盖 stairs 朝向/上下半、log 轴/品种、door 两半、rail 形状、压力板触发态、非法 metadata、未解释剩余位、损伤/染色物品和无证明数字引用。
- [ ] 步骤 2：运行 VanillaStateFamiliesTest、VanillaCoverageTest 与 MinecraftItemSemanticsTest 确认缺少持久语义。断言不能只做 encode/decode 镜像，必须检查显式语义属性。
- [ ] 步骤 3：实现 vanilla_block_state v0 和物品语义。metadata 只在 1.7.10 capture/resolve 边界使用；持久值使用命名方向、轴、半部、形状、品种、boolean 和有域整数；根物品 NBT 的 id/Count/Damage 不整包反灌，itemTag 只恢复已验证字段。
- [ ] 步骤 4：实现 NativeReferenceProof。证明只能由本端绑定和字段级规则生成；保存但不能证明跨环境安全的数字引用只能归档，不能生存执行；旧原版实验 schema 不保留兼容读。
- [ ] 步骤 5：运行筛选测试、原版覆盖守卫、完整 build、diff --check；提交：功能：持久化原版方块与物品语义。

## 任务 5：统一 QZBP v3 编解码、索引读取和限额

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/blueprint/io/QzbpCodec.java、BlueprintDecodePolicy.java、NbtDepthScanner.java、BlueprintHeader.java、BlueprintCellCodec.java、src/main/java/club/heiqi/qz_architect/blueprint/library/BlueprintLibrary.java。
- 修改 src/main/java/club/heiqi/qz_architect/integration/QzArchitectConfigSchema.java、ServerPlacementConfig.java。
- 新建 src/test/java/club/heiqi/qz_architect/blueprint/io/SemanticBlueprintFixtures.java、QzbpSemanticPreservationTest.java、QzbpIndexReadTest.java。

**接口：**

~~~java
void QzbpCodec.write(Blueprint value, OutputStream out, BlueprintDecodePolicy policy)
    throws IOException;
Blueprint QzbpCodec.read(InputStream in, BlueprintDecodePolicy policy)
    throws IOException;
BlueprintHeader QzbpCodec.readHeader(InputStream in, BlueprintDecodePolicy policy)
    throws IOException;
~~~

- [ ] 步骤 1：先写失败测试。夹具包含位置 0 缺失、位置 1 已知方块和未知组件、位置 2 未知 schema、源流体忽略、UNOBSERVED 和损坏载荷；保存后重读、流式读取和索引读取必须给出同一 cell 语义。
- [ ] 步骤 2：运行 QzbpSemanticPreservationTest 与 QzbpIndexReadTest 确认 FORMAT_VERSION=3 尚未满足。测试超深 NBT、尺寸/数量/组件预算超限、截断包和未知 schema 的分类拒绝。
- [ ] 步骤 3：实现单一 header/cell 定义。所有读取路径共享字段、代次、来源、忽略原因和未知 payload 规则；未知 schema 原样保留但不自动执行；损坏载荷拒绝，不能过滤成空蓝图。
- [ ] 步骤 4：把 QzArchitectConfigSchema/ServerPlacementConfig 的限额与 NbtDepthScanner 接通。服务端只从 config/qz_architect.yaml 读取，权限 4 的 /qz_architect config 是写入口；删除任何 JVM 系统属性覆盖路径。
- [ ] 步骤 5：运行筛选测试、完整 build、diff --check；提交：功能：统一 QZBP v3 编解码与限额。

## 任务 6：实现原版/适配器流体源语义与容器供料值

**文件：**

- 新建 src/main/java/club/heiqi/qz_architect/blueprint/fluid/FluidRequirement.java、FluidSourceObservation.java、FluidContainerOffer.java、FluidContainerReturn.java、FluidContainerPolicy.java。
- 新建 src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftFluidSourceAdapter.java、MinecraftFluidContainerAdapter.java、src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaFluidSourceAdapter.java、VanillaFluidContainerAdapter.java。
- 修改 src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributor.java、VanillaMaterialRules.java、src/main/java/club/heiqi/qz_architect/integration/minecraft/MaterialPrice.java。
- 新建 src/test/java/club/heiqi/qz_architect/blueprint/fluid/FluidSourceObservationTest.java、FluidContainerPolicyTest.java；扩展 src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRulesTest.java。

**接口：**

~~~java
FluidSourceObservation.source(ContentId fluid, StateValue[] state);
FluidSourceObservation.flowing(ContentId fluid, StateValue[] state);
FluidSourceObservation.unknown(ContentId fluid, String cause, RawContent raw);
FluidRequirement(ContentId fluid, long units, ContentId requirementSchema);
FluidContainerOffer(ContentId container, ContentId fluid, long transferable,
    ContainerKind kind, FluidContainerReturn remainder);
FluidContainerOffer MinecraftFluidContainerAdapter.inspect(ItemStack stack,
    EnvironmentManifest target);
FluidContainerAction MinecraftFluidContainerAdapter.consume(ItemStack stack,
    FluidRequirement requirement);
~~~

- [ ] 步骤 1：先写失败测试。原版 metadata 0 的静态/动态 source 被识别为 SOURCE；flowing 和下落状态为明确忽略；无法可靠判定为 UNKNOWN 并保留 raw/cause；需求按流体和单位描述，不绑定单桶；水桶/岩浆桶消耗后返回空桶。
- [ ] 步骤 2：运行 FluidSourceObservationTest、FluidContainerPolicyTest 和 VanillaMaterialRulesTest 确认当前实现把水/岩浆当作不支持或把 flowing 混入的失败。加入缺料、不支持容器、部分余量容器和非正容量用例。
- [ ] 步骤 3：实现原版适配器。只在 Minecraft/Forge 边界读取 BlockLiquid/实际状态；不把非源视为空气或清理目标；SOURCE、FLOWING、UNKNOWN 进入 BlueprintContent 的显式语义。
- [ ] 步骤 4：实现容器契约。支持原版水桶/岩浆桶及声明可靠的 Mod 容器；区分 REUSABLE、CONSUMABLE、PARTIAL；一次操作前计算完整消耗、剩余和返回物；无法证明余量守恒的容器拒绝。
- [ ] 步骤 5：把源流体价格、返回物和缺料/不支持诊断接入 MaterialPrice/VanillaMaterialRules。流体计价不以单桶作为身份，物品库存中的流体容器仍按精确物品恢复，不同时计作世界源目标供料。
- [ ] 步骤 6：运行筛选测试、完整 build、diff --check；提交：功能：接入源流体语义与容器供料。

## 任务 7：完成权威捕获、同次观察和环境冻结

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/server/CaptureJob.java、CaptureRegionReader.java、CaptureObservationPort.java、CaptureChunkCoordinator.java 及现有捕获协议实现。
- 修改 src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftCaptureWorldBridge.java、MinecraftTileEntityDataAdapter.java、MinecraftFluidSourceAdapter.java。
- 修改 src/main/java/club/heiqi/qz_architect/network/BlueprintCaptureProtocol.java、BlueprintCaptureNetwork.java。
- 新建/扩展 src/test/java/club/heiqi/qz_architect/server/CaptureJobTest.java、CaptureChunkCoordinatorTest.java、src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftCaptureWorldBridgeTest.java。

**接口：**

~~~java
CaptureObservation CaptureObservationPort.observe(long x, long y, long z,
    ObservationRequest request);
CaptureObservation CaptureObservationPort.observeBlockAndOwnedComponents(
    long x, long y, long z, RuleSnapshot snapshot);
CaptureChunkCoordinator.Result finishChunk(CaptureChunk chunk, EnvironmentManifest environment,
    RuleSnapshot snapshot);
~~~

- [ ] 步骤 1：先写失败测试。方块状态与所属 TileEntity 必须来自同次观察；区块部分可读时只标记局部缺失；区块卸载、超时和订阅停止使旧结果失效；TE 所有权由贡献者声明，不能由任意 NBT 猜测；流体 capture 再次排除非源。
- [ ] 步骤 2：运行 CaptureJobTest、CaptureChunkCoordinatorTest 与 MinecraftCaptureWorldBridgeTest 确认失败。验证变化中的方块不会拼接旧 TE，读取异常保留 cause，UNOBSERVED 不能当空气。
- [ ] 步骤 3：实现服务端主线程同次观察与冻结代。捕获开始冻结 SourceManifest、EnvironmentManifest、RuleSnapshot 和适配器契约；每个 cell 保存观察来源、完整性和失效代。
- [ ] 步骤 4：实现捕获协议 VERSION=2 的业务分片、校验、断点续收和整体丢弃。片边界落在 cell，片大小运行态可调但与 BUILD 段独立；失败不能生成半成品蓝图。
- [ ] 步骤 5：运行筛选测试、完整 build、diff --check；提交：功能：完成权威捕获与环境冻结。

## 任务 8：生成同代有效目标、匹配结果和完整需求

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/blueprint/placement/EffectivePlacementTarget.java、TargetProbePort.java、PlacementMode.java、PlacementBlueprints.java、PlacementWorkPlan.java。
- 修改 src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementTargetResolver.java、ResolvedBlockState.java、PlacementTileEntityValidation.java、MaterialPrice.java、BudgetComputation.java。
- 修改 src/main/java/club/heiqi/qz_architect/server/PendingMaterialDemand.java。
- 新建 src/test/java/club/heiqi/qz_architect/blueprint/placement/EffectiveTargetTest.java、PlacementWorkPlanTest.java；扩展 PlacementTargetResolverTest.java、BudgetComputationTest.java。

**接口：**

~~~java
EffectivePlacementTarget resolve(BlueprintContent source, SourceManifest origin,
    EnvironmentManifest target, OrthogonalTransform transform, PlacementMode mode,
    RuleSnapshot rules);
MatchResult TargetProbePort.probe(EffectivePlacementTarget target,
    ObservedWorldCell observed);
PlacementWorkPlan buildPlan(List<EffectivePlacementTarget> targets,
    MaterialPolicy materials, PlacementMode mode);
~~~

- [ ] 步骤 1：先写失败测试。验证语义迁移后再做整体空间变换；模式范围外目标排除；SOURCE 流体生成源需求，FLOWING/明确忽略不进入目标；UNOBSERVED、不支持和 LOSSY 未授权目标不能成为可执行项；方块与其必要组件作为一个位置统计。
- [ ] 步骤 2：运行 EffectiveTargetTest、PlacementWorkPlanTest、PlacementTargetResolverTest 和 BudgetComputationTest 确认失败。加入楼梯方向、TE 所有权、完整需求、关系组、局部跳过、清理空气和流体目标过滤用例。
- [ ] 步骤 3：实现有效目标形成链。来源解释、迁移、变换、模式过滤和关系组必须按固定顺序执行；每个 target 保存 targetGeneration、sourceCell、requiredComponents、executionCapability 和 observationPolicy。
- [ ] 步骤 4：实现精确匹配和计价。匹配按持久语义和必要组件进行；已有目标满足时不扣料、不返桶；不把 rendered model、已付款或曾经写成功当作完成证明；自然流动不加入目标。
- [ ] 步骤 5：实现完整需求和诊断桶。缺料、不支持、待确认、无效目标、明确忽略分别计数；分母只含五个目标桶；未知不降格为 free/air。
- [ ] 步骤 6：运行筛选测试、完整 build、diff --check；提交：功能：建立同代有效目标与精确匹配。

## 任务 9：接入能力协商、服务端授权和连接代

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/blueprint/adapter/RuleSnapshot.java、ContributionRegistry.java、src/main/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocol.java、BlueprintPlacementNetwork.java。
- 新建 src/main/java/club/heiqi/qz_architect/network/CapabilityManifest.java、CapabilityNegotiation.java、ProjectionSubscription.java、ConnectionEpoch.java。
- 修改 src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java、ProjectionStore.java。
- 新建 src/test/java/club/heiqi/qz_architect/network/CapabilityNegotiationTest.java、ProjectionAuthorizationTest.java、ProjectionSubscriptionTest.java。

**接口：**

~~~java
CapabilityManifest serverCapabilities(EnvironmentManifest environment,
    RuleSnapshot snapshot);
CapabilityNegotiation.Result negotiate(CapabilityManifest client,
    CapabilityManifest server);
ProjectionSubscription authorize(EntityPlayerMP player, long projectionId,
    View view, ConnectionEpoch epoch);
void ProjectionSubscription.invalidate(InvalidationReason reason);
~~~

- [ ] 步骤 1：先写失败测试。普通客户端不能请求未授权投影、内容或库存；规则代、维度、玩家权限、重连和策略变化会让订阅失效；旧 connection epoch 的回包不能覆盖新观察。
- [ ] 步骤 2：运行 CapabilityNegotiationTest、ProjectionAuthorizationTest 和 ProjectionSubscriptionTest 确认失败。验证能力声明缺失、契约版本不匹配、视距裁剪外和跨维度请求均被服务端拒绝并保留诊断。
- [ ] 步骤 3：实现能力清单和授权订阅。只公开声明支持的 schema、模型、流体容器、观察粒度和协议能力；服务端以玩家、维度、投影状态、视距和权限生成授权闭包。
- [ ] 步骤 4：把连接代和规则代写入网络消息与客户端缓存键。捕获/放置协议版本常量保持规定值；消息的业务代用于丢弃过期增量，不另造兼容版本。
- [ ] 步骤 5：运行筛选测试、完整 build、diff --check；提交：功能：建立能力协商与投影授权。

## 任务 10：实现投影持久库存、来源责任和重启恢复

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/blueprint/projection/Projection.java、ProjectionCodec.java、ProjectionState.java、MaterialBuffer.java、UnitChargeReceipt.java。
- 新建 src/main/java/club/heiqi/qz_architect/blueprint/projection/PersistentInventoryLedger.java、InventoryRecovery.java、SettlementRecord.java、ReclaimRecord.java。
- 修改 src/main/java/club/heiqi/qz_architect/server/ProjectionStore.java、ServerProjectionRegistry.java。
- 新建 src/test/java/club/heiqi/qz_architect/blueprint/projection/PersistentInventoryLedgerTest.java、InventoryRecoveryTest.java、ProjectionRestartTest.java。

**接口：**

~~~java
PersistentInventoryLedger reserve(TransferKey key, InventoryAction action,
    long count, MaterialIdentity identity);
void PersistentInventoryLedger.commitDelivery(TransferKey key, long count);
void PersistentInventoryLedger.recordNoEffect(TransferKey key, long count);
void PersistentInventoryLedger.markUnknown(TransferKey key, long count, String cause);
List<SettlementRecord> PersistentInventoryLedger.pendingSettlements(long projectionId);
InventoryRecovery.replay(ProjectionSnapshot snapshot, List<SettlementRecord> records);
~~~

- [ ] 步骤 1：先写失败测试。投影重启后保留 RESERVED、ATTEMPTED、UNKNOWN 和 SETTLING；同一 TransferKey 重放幂等；已交付责任不可退，证明无效果责任只能进入一次 RECLAIM；库存已交付、未交付、未知和返回物分开显示。
- [ ] 步骤 2：运行 PersistentInventoryLedgerTest、InventoryRecoveryTest、ProjectionRestartTest 确认失败。覆盖崩溃发生在扣款、世界写、回执、退款入账各边界的重放。
- [ ] 步骤 3：实现投影持久库存和 ledger 原子记录。ProjectionCodec 直接保存责任状态、来源适配器 ID/契约代、unit/action key、有效目标代和结算原因；不能以新规则猜认旧回执。
- [ ] 步骤 4：修正 UnitChargeReceipt 和 MaterialBuffer 的退款语义。refundedAmounts 不得直接别名 chargedAmounts；每个返还项有未领取数量和入账状态；RETURN 物料只进入投影容器，不增加玩家累计供入 S。
- [ ] 步骤 5：实现取消、重启、接管恢复。先重放责任再决定可执行阶段；未知效果保持 SETTLING，不能由当前空槽或自然流体消失证明退款；恢复不能复制源物料、返回物或 RECLAIM。
- [ ] 步骤 6：运行筛选测试、完整 build、diff --check；提交：功能：持久化投影库存与结算责任。

## 任务 11：接通 Minecraft 放置桥、流体 APPLY 和组件 VERIFY

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftPlacementWorldBridge.java、MinecraftTileEntityDataAdapter.java、PlacementTargetResolver.java、PlacementItemCostResolver.java。
- 新建 src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftFluidPlacementAdapter.java、PlacementContainerTransaction.java。
- 修改 src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementActionPlan.java、InventoryEffect.java、PlacementObservationPort.java。
- 新建 src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftFluidPlacementAdapterTest.java、PlacementContainerTransactionTest.java、PlacementWorldBridgeVerificationTest.java。

**接口：**

~~~java
boolean matchesStateBeforeWrite(ObservedWorldCell observed,
    EffectivePlacementTarget target);
InventoryEffect applyFluid(FluidRequirement requirement,
    FluidContainerTransaction transaction, WorldWriteContext world);
VerificationResult verify(PlacementActionPlan action,
    PlacementObservationPort observation);
~~~

- [ ] 步骤 1：先写失败测试。旧蓝图中的 FLOWING/非源流体在 APPLY 前再次排除；SOURCE 只在目标未满足且容器供料成功时写入；已满足目标不扣料、不返桶；缺料等待；不支持容器拒绝并不丢余量。
- [ ] 步骤 2：运行 MinecraftFluidPlacementAdapterTest、PlacementContainerTransactionTest、PlacementWorldBridgeVerificationTest 确认失败。验证方块写、精确 metadata、受控 TE NBT 和流体状态的 VERIFY 是瞬时观察，不能承诺世界不变。
- [ ] 步骤 3：实现 MinecraftPlacementWorldBridge 的单一匹配入口。统一 matchesStateBeforeWrite、matches、tileEntities.matches 和流体适配结果；生存/冒险容器方块需求不带 TileEntity NBT，写入跳过 NBT 恢复；创造模式保留受控克隆。
- [ ] 步骤 4：实现容器事务。操作前锁定完整消耗与合法返回物；世界效果已确认时只交付合法返回物，不返原料；证明无效果时只返原供料一次；回执未知时写 SETTLING。
- [ ] 步骤 5：实现失败保留现场和局部核对。任何异常不回滚已写世界；已写单元继续进入核对/结算；自然流走或被吸收不产生退款；重新观察可使目标重新出现。
- [ ] 步骤 6：运行筛选测试、完整 build、diff --check；提交：功能：接通放置桥与流体容器事务。

## 任务 12：按固定流水线接通 BUILD、付款和持久 SETTLING

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/server/PlacementJob.java、PlacementRunScheduler.java、PlacementSegmentLedger.java、BudgetComputation.java、PendingMaterialDemand.java、ServerProjectionRegistry.java。
- 修改 src/main/java/club/heiqi/qz_architect/blueprint/projection/ProjectionState.java、Projection.java、UnitChargeReceipt.java、MaterialBuffer.java。
- 新建 src/main/java/club/heiqi/qz_architect/server/BuildStage.java、BuildUnitSettlement.java、SettlementScheduler.java。
- 新建 src/test/java/club/heiqi/qz_architect/server/BuildPipelineTest.java、BuildSettlementTest.java、BuildInterruptionRecoveryTest.java。

**接口：**

~~~java
enum BuildStage { PREFLIGHT, APPLY, FINALIZE, VERIFY, NOTIFY, RELEASE }
BuildUnitSettlement preflight(PlacementWorkPlan plan, RuleSnapshot snapshot);
BuildUnitSettlement apply(BuildUnitSettlement unit, PlacementWorldBridge world);
SettlementOutcome settle(BuildUnitSettlement unit, VerificationResult result,
    PersistentInventoryLedger ledger);
void SettlementScheduler.tick(long now, long budgetNanos);
~~~

- [ ] 步骤 1：先写失败测试。首个世界副作用前全额付款；PREFLIGHT 失败不扣料；APPLY/FINALIZE 硬失败保留现场并只返未确认材料；VERIFY warning 不退已判成功单元；完成遍历不能绕过 SETTLING；多个 run 轮转但同一时刻只有一个世界写点。
- [ ] 步骤 2：运行 BuildPipelineTest、BuildSettlementTest、BuildInterruptionRecoveryTest 确认失败。覆盖暂停、取消、接管、停机、区块卸载、部分交付、部分无效果和未知效果。
- [ ] 步骤 3：实现显式阶段迁移。只有服务端主线程迁移 BuildStage；段形状和闭包 floor 在本 run 冻结；低驻留配置不会拆在途工作片；阶段事件区分可靠终态/责任事件和可丢读数事件。
- [ ] 步骤 4：把普通材料和流体容器责任分别收敛。普通材料继续走 MaterialBuffer/UnitChargeReceipt；流体走 InventoryTransfer/SettlementRecord；二者不得通过当前匹配为空互相抵销。
- [ ] 步骤 5：实现 RELEASE 前结算闭环。未决世界判定先进入 SETTLING；后续观察明确 confirmed 或 provenNoEffect 后分别完成 DELIVERY/RECLAIM；只有责任收敛后才发布终态、保存终态并释放运行资源。
- [ ] 步骤 6：运行筛选测试、完整 build、diff --check；提交：功能：接通 BUILD 流水线与持久结算。

## 任务 13：建立服务端持久观察、区块失效和局部刷新协议

**文件：**

- 新建 src/main/java/club/heiqi/qz_architect/server/ProjectionObservationService.java、ObservationGeneration.java、ObservedTargetState.java、ObservationInvalidation.java。
- 修改 src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java、ProjectionStore.java、PlacementRunScheduler.java。
- 修改 src/main/java/club/heiqi/qz_architect/network/BlueprintPlacementProtocol.java、BlueprintPlacementNetwork.java。
- 新建 src/test/java/club/heiqi/qz_architect/server/ProjectionObservationServiceTest.java、ObservationInvalidationTest.java、ProjectionObservationNetworkTest.java。

**接口：**

~~~java
ObservedTargetState observe(Projection projection, TargetRegion region,
    ObservationGeneration generation, ObservationBudget budget);
void invalidateChunk(ProjectionId projection, ChunkPos chunk, InvalidationReason reason);
void invalidateCell(ProjectionId projection, CellKey cell, InvalidationReason reason);
ProjectionReadout readout(ProjectionId projection, View view, ConnectionEpoch epoch);
~~~

- [ ] 步骤 1：先写失败测试。观察结果按位置只属于已满足、待建、内容未完成、待确认、不支持之一；区块卸载/加载、世界变化、目标代变化、订阅停止、MOVE、重连和乱序回包使受影响读数失效；不由已见区域外推全局完成。
- [ ] 步骤 2：运行 ProjectionObservationServiceTest、ObservationInvalidationTest、ProjectionObservationNetworkTest 确认失败。覆盖部分范围、未知组件、库存未同步、方块正确但内容不全、拆掉已建方块后进度下降、非源流体忽略不进入统计。
- [ ] 步骤 3：实现服务端观察快照和局部失效。每个观察块记录 targetGeneration、observationGeneration、chunkEpoch、source/cause；区块失效只清理对应区块及相邻关系组，不重扫无关区域；预算跨 tick 推进。
- [ ] 步骤 4：扩展 BlueprintPlacementProtocol 的 readout/view。带投影 ID、状态、目标桶、有效范围、观察代、可靠诊断和可丢进度；服务器按授权视距裁剪投影，客户端不能请求未授权 cell/库存。
- [ ] 步骤 5：在 ServerProjectionRegistry 的状态变化、区块事件、BUILD 写后和重连入口发布失效/增量。ProjectionState 不因完成一轮扫描就隐藏；BUILD、暂停、缺材料、失败、待结算和本轮结束都继续可观察。
- [ ] 步骤 6：运行筛选测试、完整 build、diff --check；提交：功能：建立持久投影观察与局部失效。

## 任务 14：实现客户端同代目标分类和逐格动态全息

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/client/placement/PlacementGhostPreview.java、PlacementGhostStats.java、ClientPlacementSession.java。
- 新建 src/main/java/club/heiqi/qz_architect/client/placement/ProjectionTargetView.java、TargetRenderState.java、ProjectionObservationClient.java、ProjectionInvalidationQueue.java。
- 修改 src/main/java/club/heiqi/qz_architect/client/BlueprintPreviewRenderer.java、src/main/java/club/heiqi/qz_architect/client/render/PlacementGhostShader.java、PlacementScanContext.java。
- 新建 src/test/java/club/heiqi/qz_architect/client/placement/ProjectionTargetViewTest.java、ProjectionObservationClientTest.java、ProjectionGhostClassificationTest.java。

**接口：**

~~~java
enum TargetRenderState { SATISFIED, MISSING, CONTENT_PENDING,
    UNOBSERVED, UNSUPPORTED, IGNORED }
ProjectionTargetView apply(ProjectionReadout readout, ObservationDelta delta);
ProjectionInvalidationQueue.enqueue(ObservationInvalidation invalidation);
ProjectionGhostStats stats();
void ProjectionTargetView.release();
~~~

- [ ] 步骤 1：先写失败测试。缺块/错态显示目标模型；方块和组件全满足隐藏；方块正确但内容未完成只保留轻量标记；未观察/区块未加载/组件未确认显示待确认；不支持显示位置/范围标记；明确忽略不显示任何目标或冲突。
- [ ] 步骤 2：运行 ProjectionTargetViewTest、ProjectionObservationClientTest、ProjectionGhostClassificationTest 确认失败。覆盖模型缺失/渲染失败降级、旧代乱序、区块卸载后旧已满足失效、手工拆除导致目标重新出现。
- [ ] 步骤 3：改造 PlacementGhostPreview 的扫描器。服务端 readout 是匹配事实；客户端只维护已授权范围内的状态位和 dirty 队列，不再用世界空气检查代替状态匹配；按 cell 预算增量扫描，区块/代失效触发局部重评估。
- [ ] 步骤 4：改造 BlueprintPreviewRenderer。持久投影全息按 TargetRenderState 逐格绘制；保留现有 cell-batched mesh 和冲突编译预算；模型缺失时发位置标记，已满足位置始终隐藏；不引入原版 Tessellator/GUI/GL 旁路。
- [ ] 步骤 5：实现多个投影的可见性和资源释放。由服务端授权视距裁剪；选中投影由控制台驱动，其他授权投影可显示剩余内容但不抢 HUD；投影、订阅、CPU/GPU mesh、dirty queue 在退出世界、断线、失效和替换时成对释放。
- [ ] 步骤 6：运行筛选测试、完整 build、diff --check；提交：功能：实现同代目标动态全息。

## 任务 15：实现 HUD 任务卡片、独立操作提示和 UILib 编辑持久化

**文件：**

- 新建 src/main/java/club/heiqi/qz_architect/client/TaskCardHud.java、OperationHintHud.java、HudContentModel.java、HudFocusController.java、HudLayoutRegistration.java。
- 修改 src/main/java/club/heiqi/qz_architect/client/BuildProgressHud.java、CaptureStatusHud.java、WorldModeHud.java、BuildProgressText.java、CaptureStatusText.java。
- 修改 src/main/java/club/heiqi/qz_architect/client/config/QzArchitectClientConfig.java、ClientProxy.java、ClientBlueprintPlacementController.java、client/placement/ProjectionConsole.java。
- 新建 src/test/java/club/heiqi/qz_architect/client/TaskCardHudTest.java、HudFocusControllerTest.java、HudEditRegistrationTest.java；扩展 BuildProgressHudTest.java、CaptureStatusHudWiringTest.java。

**接口：**

~~~java
HudRegistration TaskCardHud.register(ReadableSignal<HudContentModel> content,
    ReadableSignal<HudFocus> focus, Runnable refreshText);
HudRegistration OperationHintHud.register(ReadableSignal<OperationHintModel> content,
    Runnable refreshText);
HudEditTarget HudLayoutRegistration.taskCardTarget();
HudEditTarget HudLayoutRegistration.operationHintTarget();
void HudFocusController.selectProjection(long projectionId);
void HudFocusController.beginOperation(OperationFocus focus);
void HudFocusController.finishOperation(OperationFocus focus);
~~~

- [ ] 步骤 1：先写失败测试。验证默认右上任务卡片与左下操作提示均可单独显示；捕获、建造和移动有明确标签；条件提示只在阻碍时出现；新操作切到对应投影后保持稳定关注，不按进度变化轮流抢占；关注失效且无活动任务时隐藏。
- [ ] 步骤 2：运行 TaskCardHudTest、HudFocusControllerTest、HudEditRegistrationTest、BuildProgressHudTest 和 CaptureStatusHudWiringTest 确认失败。测试无任务编辑态仍可展示示例，运行态清空信号而不是重复注册；错误与 SETTLING 停止执行后仍保留。
- [ ] 步骤 3：实现统一内容模型和 UILib 运行态注册。TaskCardHud 使用 ClientHudService/HudSpec，OperationHintHud 使用独立稳定 HUD_ID；布局用 SceneNode、Signal/Computed、SceneChromeTokens、字体度量和主题；删除旧捕获状态行/建造进度行/世界模式提示的并行注册，不能同时出现重复旧样式。
- [ ] 步骤 4：实现编辑态。使用 HudEditService/HudEditTarget 注册相同稳定 ID；编辑预览复用实际内容布局，仅换示例数据；requestEdit 无宿主时返回未进入状态，不排队伪造成功；位置/锚点/缩放全部交给 HudLayoutService 和 UILib HudToolbarService.scale，Architect 不保存第二份布局。
- [ ] 步骤 5：实现信号失效和生命周期。主题、字体、语言、绑定、分辨率/缩放、任务关注和连接/换世界都通过信号失效；客户端主线程成对注册/注销；长名称省略或换行不越出屏幕，颜色不是唯一语义。
- [ ] 步骤 6：运行筛选测试、完整 build、diff --check；提交：功能：统一任务卡片与可编辑操作提示。

## 任务 16：补齐诊断、贯通测试、降级守卫和交付验证

**文件：**

- 修改 src/main/java/club/heiqi/qz_architect/client/placement/PlacementFailureText.java、PlacementStatusKeys.java、client/TaskCardHud.java、server/ProjectionObservationService.java、server/SettlementScheduler.java。
- 新建 src/main/java/club/heiqi/qz_architect/diagnostics/ArchitectDiagnostic.java、DiagnosticCategory.java、DiagnosticEvidence.java。
- 新建 src/test/java/club/heiqi/qz_architect/integration/EndToEndSemanticPlacementTest.java、FluidPlacementSettlementTest.java、ProjectionLifecycleTest.java、HudProjectionReadoutTest.java、DiagnosticEvidenceTest.java。
- 修改 docs/README.md，加入统一计划和规格导航；不修改 AGENTS.md、Qz-UILib 用户改动或产品协议版本常量。

**接口：**

~~~java
ArchitectDiagnostic unsupported(ContentId id, String capability, DiagnosticEvidence evidence);
ArchitectDiagnostic pendingObservation(ProjectionId id, ObservationInvalidation invalidation);
ArchitectDiagnostic settling(TransferKey key, String cause, DiagnosticEvidence evidence);
DiagnosticEvidence evidence(Generation source, Generation target,
    List<String> causes, List<String> affectedCells);
~~~

- [ ] 步骤 1：先写贯通失败测试。复用 SemanticBlueprintFixtures 验证：捕获忽略非源流体 → QZBP 往返 → 有效目标过滤 → 精确匹配 → 容器供料 → world write → VERIFY → RETURN/SETTLING；另测规则代变化、区块失效、拆改进度下降、MOVE 零世界写和重启重放。
- [ ] 步骤 2：运行 EndToEndSemanticPlacementTest、FluidPlacementSettlementTest、ProjectionLifecycleTest、HudProjectionReadoutTest 和 DiagnosticEvidenceTest 确认缺口。诊断必须能指出缺料、不支持、待确认、未知效果、源判定不可用和渲染降级的事实证据。
- [ ] 步骤 3：实现诊断分类和 UI 汇总。任务卡片只显示主要阻碍；完整清单留在控制台；错误、待结算、待确认和不支持不能用完成文本覆盖；渲染失败只改变 display evidence，不改变 target/match/charge/settlement。
- [ ] 步骤 4：补齐守卫测试。检查 blueprint 平台独立性、dedicated server 类加载边界、单一协议/格式常量、无强制加载区块、无每帧全量扫描、缓存有界且可释放、客户端无自行结算路径。
- [ ] 步骤 5：运行所有筛选测试和仓库完整 build；再执行 git diff --check、计划/规格链接检查、占位符检查、路径与接口名称检查。仅记录实际输出；由于本阶段不运行 runClient/runServer，视觉、世界流动、Mod 容器回调和游戏内编辑列为待实机验证事实，不得写成 JVM 测试通过。
- [ ] 步骤 6：审阅任务 1–16 与 Review Focus 逐项覆盖，确认所有步骤都有真实文件、接口、失败测试、最小实现和验证动作；只提交本计划相关文档和导航，提交：文档：统一 HUD、源流体与动态全息实施计划。

## 实施后的验收顺序

- [ ] 在干净的目标工作树中核对本计划提交、规格提交 d4467ce 和 Qz-UILib 依赖状态；确认没有覆盖用户已有改动。
- [ ] 运行 Gradle 完整 build，并记录实际测试数量、失败、跳过和警告；JDK25/jabel 产物必须仍是 Java 8 bytecode。
- [ ] 先做服务器侧贯通验证：权限/能力协商、QZBP 读写、原版 source/fluid container、BUILD 结算、重启恢复、SETTLING 重放和 MOVE 零世界写。
- [ ] 再做客户端和游戏内验证：两个 HUD 的运行/编辑/取消/重启布局，任务关注稳定性，多个投影，区块加载/卸载，手工补建/拆除/改错，模型缺失降级，源流体自然流动和返回物显示。
- [ ] 实机验证只能由用户或 CI 决定的 runClient/runServer 执行；计划执行者必须把未执行项明确列为未验证，不能用普通 JVM 替身替代真实 Minecraft/Forge 行为。

## 计划执行边界

本计划提交后先交由使用者评审；在使用者选择“子代理驱动（Subagent-driven）”或“原生执行（Native）”之前，不实施产品代码。选择子代理驱动时，按任务逐个派发并逐任务做规格/质量审查；选择原生执行时，由执行者在隔离 worktree 内按上述复选框推进。两种方式都必须遵守每任务失败测试、筛选测试、完整 build、diff 审查和本地提交的闭环。
