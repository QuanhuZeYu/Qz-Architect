# 原版捕获与放置适配器重写实施计划

> **面向 agent 执行者：** 必需子技能：使用 subagent-driven-development（推荐）或 executing-plans，按任务逐个实施本计划。步骤用复选框（`- [ ]`）语法跟踪。用户已选择 A 原生执行；在隔离 worktree 内连续完成本计划，任何子代理派发须先取得用户授权。

**目标：** 按内容族统一原版捕获、状态变换、组件、材料与安装语义，在既有作业框架内忠实恢复可表达的现场，并明确报告不能恢复的内容。

**架构：** 原版作为普通能力贡献者，绑定时以真实注册身份建立唯一内容定义。内容族解释完整 metadata，组件处理器解释 TE 字段，可信宿主负责字节安全与坐标；核心继续负责有效目标、单格/成对安装单元、扣料与结算。最终一次切换新原版 schema，保留独立的非原版宿主兜底。

**技术栈：** Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、GTNH 2.9.0-beta-3；JDK 25、jabel、Java 8 bytecode；JUnit 4、仓库 Gradle wrapper。

**Spec：** [已认可设计规格](../specs/2026-09-26-qz-architect-vanilla-adapters-design.md)。设计与实施计划已认可，按 executing-plans 原生执行。

**观测基线：** main / 632275d；工作目录为 D:/Code/MC/Qz工作站，业务仓为 D:/Code/MC/Qz-Architect。执行时重新读取 Git、[AGENTS.md](../../../AGENTS.md) 与工作站规范，保留协作者改动。以下方法位置以名称为准，行号只帮助定位。

## Global Constraints

- 依赖方向固定 Qz-Architect -> Qz-UILib；不修改依赖、GTNH 基线、发布策略或仓库规范。
- Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、GTNH 2.9.0-beta-3；JDK 25、enableModernJavaSyntax = jabel、Java 8 bytecode。
- 新原版 schema 为 qz_architect:vanilla_1_7_10_block_state，版本 0；唯一属性 qz_architect:metadata，范围 0–15；内容 ID 为真实注册名，empty 沿用通用表示。
- 旧原版格式直接拒绝并提示重新捕获；不升级 QZBP 容器、BlueprintPlacementProtocol.VERSION=0 或捕获协议 2，不保留原版双轨。
- blueprint/** 不引入 Minecraft/Forge；common/server 不引入客户端、LWJGL、GL 或 UILib；usesMixins=false，AT/Coremod/ASM/渲染注入保持关闭。
- 输入经 BlueprintDecodePolicy 与 NbtDepthScanner 分类拒绝；可信服务掌握限额、TE 身份及目标坐标，不能外包插件。模式门控发生在输入校验之后。
- 配置真源 config/qz_architect.yaml，由 QzArchitectConfigSchema 定义、ServerPlacementConfig 读取；不增加 JVM 属性覆盖。
- 捕获每格在主线程一次观察，不承诺选区跨 tick 原子快照；保存真实内容，不回读后来的世界来补件。
- 原版与第三方采用同一选择、校验与优先级；明确拒绝不回落兜底。新旧作业各持自己的规则快照，热循环不重扫注册表。
- 世界写入在服务端主线程串行，多 Run 可轮转；保持 PREFLIGHT → APPLY → FINALIZE → VERIFY → NOTIFY → RELEASE。
- setBlock(flags=0) 后恢复精确 metadata 与允许 TE；onBlockAdded 仍会执行，VERIFY 只作瞬时只读观测，后续按原版规则演化。
- 安装单元首个世界副作用之前扣料；写入/半组/FINALIZE 硬失败只退该单元尚未退的材料，保留现场；成功单元不因后续失败或 VERIFY warning 退款。
- 取消/接管/停机先按当时整组有效目标收敛未决结算，再终态与释放；退款不改累计供入 S，不等于向玩家交付。
- MOVE 只改锚点/边界且零世界写；S/B/预算不因平移变化；终结只向取消者交付最终 B；CLOSING 持久责任不变。
- 生存/冒险容器需求侧丢弃 TE NBT、写侧跳过恢复；创造保留允许克隆，缺生存材料映射不能阻止创造恢复。
- 只新增能防真实回归或替代实机核验的测试，优先扩展现有夹具；不写源码字面快照，不给生产代码加测试专用接口。
- 代码增量完整 build 通过后自动本地提交；不 push/tag/release、不改历史。功能/修复提交引用可用 issue；仓库目前无远端与 issue 体系，编号可用后再要求，不虚构编号。
- runClient*/runServer* 只有用户明确要求才运行；自动化通过不能替代真实注册、回调、后续 tick 与客户端显示证据。
- 禁用审批提示，不设置 sandbox_permissions；PowerShell 只允许启动 Python。临时 Python 脚本置于工作站 temp，开头注册 atexit 自删并用 finally 兜底。

## Review Focus

1. 注册表尚空、模组冒用 minecraft 命名空间、原版明确拒绝：不得缓存空目录、误认身份或回落放行；任务 2、8 覆盖。
2. 输入 NBT 损坏/超限且生存门控会丢组件：必须先拒绝输入，不能借门控跳过校验；任务 5、6 覆盖。
3. 跨 tick 捕获不相容成员、裁域截断、变换后锚点换位：保存现场并诊断，组内零写、零收费、其他合法单元可继续；任务 6、7 覆盖。
4. 双半砖数量、附载物品、多物品原子扣费、世界进度混进物品 NBT、无法计价：预算/预留/扣料/退款数量一致，缺映射不免费，创造仍可恢复；任务 1、3、5、6 覆盖。
5. 首成员已写后第二成员/FINALIZE 硬失败，或取消时目标变化：现场保留、退款一次、S 不变、结算收敛后终态，成功单元不连带退款；任务 6、9 覆盖。

## 文件结构与公共契约

源码根为 src/main/java/club/heiqi/qz_architect，测试根为 src/test/java/club/heiqi/qz_architect；下面每项任务列出完整路径。现有世界桥、游标、预算、作业调度继续使用，不另建安装器或通用规则语言。

| 单元 | 职责 |
| --- | --- |
| integration/minecraft/ResolvedBlockState.java | 公共宿主解析结果，只包含 Block 与完整 metadata，脱离旧适配器嵌套类型。 |
| integration/minecraft/vanilla/VanillaBlockStateEncoding.java | 原版状态编码与严格格式检查；不判断每族安装合法性。 |
| integration/minecraft/vanilla/VanillaContentCatalog.java、VanillaContentDefinition.java | 绑定时按真实身份建立唯一目录，并组合状态族、TE 字段规则、材料规则。 |
| integration/minecraft/vanilla/VanillaStateRule.java、VanillaComponentRule.java | 临时语义解释接口，不保存重复朝向权威，不接触世界写入。 |
| integration/minecraft/vanilla/*Family.java | 基础/运行、轴形态、朝向、附着、轨道、成对结构的专用规则。 |
| integration/minecraft/vanilla/VanillaTileEntityRules.java、VanillaMaterialRules.java | 按 TE 类型解释持久字段与空间字段；从目标提取物品可表达数据。 |
| integration/minecraft/HostContentContributor.java、TrustedComponentServices.java | 非原版宿主兜底与所有内容共用的可信服务，独立于原版目录。 |
| integration/minecraft/PlacementTargetResolver.java | 只读准备：完整校验、转换结果、模式门控与宿主解析共同产生一次性有效目标。 |
| blueprint/placement/EffectivePlacementTarget.java、PlacementDiagnostic.java | 平台无关的有效内容与有界诊断数据；无 Block、World、NBT 类型。 |

关键接口在所属任务中给出。接口片段是实现契约，不是测试专用抽象；若实施时发现现有端口已能表达同一语义，直接复用并同步计划引用，不建立同义的第二套模型。

## 执行与验证约定

每任务按“回归用例 → 定向验证 → 实现 → 定向验证 → 完整 build → 本地 commit”推进。代码片段均使用所在类正常 imports。初次测试应以新 API 缺失或明确行为断言失败为红灯；依赖下载、环境异常、夹具注册缺失不能冒充预期红灯。

下列定向命令均在实施 worktree 根执行；每任务收尾执行 `gradlew.bat build`，预期退出码 0、测试和 check 无失败。执行者通过 Python subprocess.run 参数数组调用 wrapper，不依赖系统 Gradle或 shell=True。首次实现用 using-git-worktrees 创建隔离 worktree，复核本地依赖件与 JDK；不得清理已有 worktree。

每个增量完成后从当前 diff 枚举实际改动的任务文件，以明确路径参数传给 git add；再运行 `git diff --cached --check`、`git diff --cached --stat`，确认没有夹带文件后使用各任务指定中文提交标题。

| 任务 | 定向命令 |
| --- | --- |
| 1 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolverTest" --tests "club.heiqi.qz_architect.server.PlacementJobTest" --tests "club.heiqi.qz_architect.server.BudgetComputationTest"` |
| 2 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaBlockStateEncodingTest" --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaContentCatalogTest" --tests "club.heiqi.qz_architect.integration.minecraft.MinecraftContentRulesTest" --tests "club.heiqi.qz_architect.blueprint.adapter.ContributionRegistryTest"` |
| 3 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaStateFamiliesTest" --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaMaterialRulesTest" --tests "club.heiqi.qz_architect.blueprint.transform.OrthogonalTransformTest"` |
| 4 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaAttachmentRulesTest" --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaStateFamiliesTest"` |
| 5 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaTileEntityRulesTest" --tests "club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapterTest" --tests "club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecsTest"` |
| 6 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.PlacementTargetResolverTest" --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaAssemblyRulesTest" --tests "club.heiqi.qz_architect.server.PlacementJobTest" --tests "club.heiqi.qz_architect.server.BudgetComputationTest"` |
| 7 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.CaptureRecoveryInspectorTest" --tests "club.heiqi.qz_architect.integration.minecraft.MinecraftContentRulesTest" --tests "club.heiqi.qz_architect.server.PlacementJobTest"` |
| 8 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.*Test" --tests "club.heiqi.qz_architect.integration.minecraft.MinecraftContentRulesTest" --tests "club.heiqi.qz_architect.blueprint.BlueprintPlatformIndependenceTest"` |
| 9 | `gradlew.bat test --tests "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaCoverageTest" --tests "club.heiqi.qz_architect.server.PlacementJobTest" --tests "club.heiqi.qz_architect.server.BudgetComputationTest"` |

## 任务 1：公共宿主状态与可计数的材料需求

**新建：** `src/main/java/club/heiqi/qz_architect/integration/minecraft/ResolvedBlockState.java`。
**修改：** [LegacyBlockStateAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/LegacyBlockStateAdapter.java)、[MinecraftContentCapabilities.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentCapabilities.java)、[MinecraftContentRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java)、[PlacementStateResolver.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementStateResolver.java)、[MinecraftPlacementWorldBridge.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftPlacementWorldBridge.java)、[MinecraftTileEntityDataAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftTileEntityDataAdapter.java)、[MaterialPrice.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MaterialPrice.java)、[RequiredItemStack.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/RequiredItemStack.java)、[MaterialIdentities.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MaterialIdentities.java)、[MaterialRequirements.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MaterialRequirements.java)、[PlacementItemCostResolver.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementItemCostResolver.java)、[MinecraftContributions.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContributions.java)、[TransformedPlacementCursor.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/TransformedPlacementCursor.java)、[BlueprintBlockAccess.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/client/BlueprintBlockAccess.java)、[MinecraftGhostModelResolver.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/client/MinecraftGhostModelResolver.java)、[ServerProjectionRegistry.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java)、[PendingMaterialDemand.java](../../../src/main/java/club/heiqi/qz_architect/server/PendingMaterialDemand.java)、[PlacementTileEntityValidation.java](../../../src/main/java/club/heiqi/qz_architect/server/PlacementTileEntityValidation.java)、[BudgetEnvironment.java](../../../src/main/java/club/heiqi/qz_architect/server/BudgetEnvironment.java)、[BudgetComputation.java](../../../src/main/java/club/heiqi/qz_architect/server/BudgetComputation.java)。
**测试：** [MinecraftContentRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRulesTest.java)、[PlacementItemCostResolverTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/PlacementItemCostResolverTest.java)、[PlacementJobTest.java](../../../src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java)、[BudgetComputationTest.java](../../../src/test/java/club/heiqi/qz_architect/server/BudgetComputationTest.java)。

**消费：** 现有 MaterialRequirement、MaterialIdentity、UnitChargeReceipt、RequiredItemStack.requirement()。**产出：** ResolvedBlockState(Block,int)、getBlock()/getMetadata()；RequiredItemStack.ofItemTag(Item,int,int,NBTTagCompound)、getCount()/getItemTag()；MaterialPrice.of(Item,int,int,NBTTagCompound)、ofItems(List<RequiredItemStack>)、items()、requirements()。MaterialPrice 是一个安装单元的不可变需求集合；items() 返回不可变列表，requirements() 返回按需求身份合并的 Map<MaterialRequirement,Long>。原有 of 重载默认数量 1；free() 为空集合，只表示明确无需材料，不能表示缺映射。MinecraftContentRules.cost(BlueprintContent,ResolvedBlockState) 与 PlacementItemCostResolver.resolve(BlueprintContent,ResolvedBlockState) 统一返回 ConversionResult<MaterialPrice>，逐条验证注册身份并保留不支持/失败分类；旧原版规则暂以单元素集合接入，任务 8 再一次切换。

- [x] 抽取旧 ResolvedState 为独立 final 类型，全量替换生产与测试引用；保留 Block 身份及 metadata 语义，不把原版族类型暴露到公共 API。
- [x] 在材料回归夹具中先钉住数量与身份分离：需求数量不同仍匹配同一物品；数量参与汇总/扣料，不参与物品身份。

```java
Item item = new Item() {};
RequiredItemStack required = RequiredItemStack.ofItemTag(item, 3, 2, null);
assertEquals(2, required.getCount());
assertTrue(required.matches(new ItemStack(item, 1, 3)));
MaterialRequirements amounts = new MaterialRequirements();
amounts.add(required);
assertEquals(2, amounts.entries().iterator().next().getCount());
```

- [x] 运行 PlacementItemCostResolverTest，确认新数量断言先失败；实现正数数量检查、防御复制和物品根标签匹配。ofItemTag 使用 MaterialIdentities.ROOT_TAG，旧 TE 工厂继续使用 BLOCK_ENTITY_TAG；二者不能混淆。无标签需求仍不要求物品没有标签。
- [x] 修改 MaterialRequirements.add(required) 读取 getCount()；有显式 count 的 add 重载把它视为总数量，不再乘一次。PendingMaterialDemand.add(long anchor, MaterialPrice price) 按安装单元保存完整需求 map，resolve(anchor) 原子移除该单元的所有数量，不能再按单个 key 减 1。segmentRequired 遍历 items() 聚合；预算和 chargeUnit 使用 requirements() 的完整 map，全部需求一起预留/扣除，缺任一物品时零写入。消费与退款继续使用原凭据记录的真实精确物品，不重造物品。

```java
MaterialPrice price = MaterialPrice.ofItems(Arrays.asList(
    RequiredItemStack.ofItemTag(baseItem, 0, 1, null),
    RequiredItemStack.ofItemTag(payloadItem, 0, 2, null)));
Map<MaterialRequirement, Long> amounts = price.requirements();
assertEquals(Long.valueOf(1L), amounts.get(MaterialIdentities.requirementOf(price.items().get(0))));
assertEquals(Long.valueOf(2L), amounts.get(MaterialIdentities.requirementOf(price.items().get(1))));
```

- [x] 上述 baseItem/payloadItem 使用现有夹具中两个已注册且身份不同的物品；新增多物品原子性用例：缺附载物品时不扣基础物品；完整收费后失败则每项按原凭据退一次。将既有单物品成功/退款需求改成数量 2，断言预算、预留、首写扣料与退款均为 2，退款重复调用不增加余额、S 不变。加总使用 Math.addExact，溢出走现有硬失败出口。
- [x] 运行上述材料、预算和 PlacementJobTest；运行完整 build。提交：`重构：解耦宿主状态并贯通材料数量`。

## 任务 2：新状态格式、绑定目录与宿主边界

**新建：** `src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaBlockStateEncoding.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalog.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentDefinition.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaStateRule.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaComponentRule.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/HostContentContributor.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/TrustedComponentServices.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaBlockStateEncodingTest.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalogTest.java`。
**修改：** [MinecraftContributions.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContributions.java)、[MinecraftRegistryView.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftRegistryView.java)、[VanillaBlockCatalog.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/VanillaBlockCatalog.java)。
**测试：** [MinecraftContentRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRulesTest.java)、[ContributionRegistryTest.java](../../../src/test/java/club/heiqi/qz_architect/blueprint/adapter/ContributionRegistryTest.java)。

**消费：** ResolvedBlockState；现有 Capture/Resolve/Transform/Relations/Cost/Classify 能力和 RuleSnapshot。**产出：** VanillaBlockStateEncoding.encode(ContentId,int)、metadata(BlueprintState) throws IOException；VanillaContentCatalog.bind(MinecraftRegistryView)、definition(ContentId)；下面的数据规则与定义组合。

```java
interface VanillaStateRule {
    ConversionResult<ResolvedBlockState> resolve(BlueprintState state, Block registeredBlock) throws IOException;
    ConversionResult<BlueprintState> transform(BlueprintState state,
        OrthogonalTransform transform) throws IOException;
    ContentRelations relations();
}
interface VanillaComponentRule {
    ConversionResult<ComponentData[]> transform(BlueprintContent source,
        BlueprintState targetState, OrthogonalTransform transform) throws IOException;
}
// VanillaContentDefinition 保存注册 ID、Block、上述两个规则及 Cost/Classify 实现；
// capture(ResolvedBlockState observed, ComponentData[] components) 只编码这一份观察。
// resolve 由定义传入绑定时已核对的 registeredBlock，族规则不重新查询全局注册表。
```

- [x] 编码测试遍历 metadata 0–15，断言只保存一个属性；负数、16、非整数、额外属性、错误 schema/version 必须拒绝。可存储但该族非法的 metadata 留给解析/安装能力判定，不在编码时擅自改值。

```java
for (int metadata = 0; metadata < 16; metadata++) {
    BlueprintState state = VanillaBlockStateEncoding.encode(
        ContentId.parse("minecraft:stone"), metadata);
    assertEquals(1, state.getPropertyCount());
    assertEquals(metadata, VanillaBlockStateEncoding.metadata(state));
}
```

- [x] 运行 VanillaBlockStateEncodingTest，确认失败后实现唯一 schema 和 metadata 编码。状态内容 ID 必须保持原始注册名；不序列化 direction、axis、role、opaque 副本。
- [x] 从现有绑定提取通用可信服务和非原版兜底，原版新绑定先不接入生产入口。目录在真实 registry 绑定时按 Blocks 对象身份确认原版，再核对真实注册名；同名不同对象、继承同类均不自动认领。
- [x] 删除静态空目录永久缓存；注册未就绪时明确拒绝本次绑定，后续正常初始化可重新绑定。每个原版身份必须唯一归属，重复与缺失定义报绑定错误，不能默认 INVARIANT。
- [x] 在已有 ContributionRegistryTest 夹具增加：明确 UNSUPPORTED 不触发低优先级实现；同一 ID 多能力按既有选择生效；失效后旧快照仍用旧闭包，新快照获得新数据。目录测试分别建立未就绪与已就绪观察，不靠全局修改注册表污染其他测试。
- [x] HostContentContributor 保留非原版原有 schema/metadata/TE 语义，选择器明确排除原版对象和旧原版身份；TRUST 对所有内容仍可选，不依赖原版目录。原版身份拒绝后不得向 host 再发起选择。
- [x] 运行 VanillaBlockStateEncodingTest、VanillaContentCatalogTest、MinecraftContentRulesTest、ContributionRegistryTest；完整 build 后提交：`重构：建立原版状态定义与独立宿主绑定`。

## 任务 3：基础、运行、轴与形态内容族

**新建：** `src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/BasicStateFamily.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/AxisShapeFamily.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/DirectionalFamily.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRules.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaStateFamiliesTest.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRulesTest.java`。
**修改：** [VanillaContentCatalog.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalog.java)、[VanillaContentDefinition.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentDefinition.java)。
**参照：** [VanillaBlockCatalog.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/VanillaBlockCatalog.java)、[LegacyBlockStateAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/LegacyBlockStateAdapter.java)、[PlacementItemCostResolver.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementItemCostResolver.java)。

**消费：** VanillaStateRule、VanillaBlockStateEncoding、MaterialPrice。**产出：** 各族实现 resolve/transform/relations；VanillaMaterialRules.price(BlueprintContent,ResolvedBlockState) 返回 ConversionResult<MaterialPrice>。每个目录条目显式选择族和材料规则，不按类名猜规则。

- [x] 从真实原版 Blocks 身份逐项分配目录：基础/颜色/种类、作物阶段、液体 level、红石强度与亮灭身份；柱轴、石英、楼梯、半砖、铁砧、蘑菇形态、传送门轴；六向/水平朝向方块。只把证明不含空间语义的条目标为恒等映射。
- [x] 先给轴和形态规则写独立预期案例。下例使用一份完整 metadata 记录，期望来自原版位定义，不从被测规则计算。

```java
BlueprintState input = VanillaBlockStateEncoding.encode(ContentId.parse("minecraft:log"), 5);
AxisShapeFamily family = new AxisShapeFamily();
ConversionResult<BlueprintState> result = family.transform(input, OrthogonalTransform.quarterTurnY());
assertEquals(ConversionResult.Kind.SUPPORTED, result.kind());
assertEquals(9, VanillaBlockStateEncoding.metadata(result.value()));
assertEquals(input, family.transform(result.value(), OrthogonalTransform.quarterTurnY().inverse()).value());
```

- [x] 运行 VanillaStateFamiliesTest，确认新规则缺失/预期失败后实现规则。临时语义从输入 metadata 解码；只替换已解释位，保留种类、开关、强度和阶段。映射结果不在原版合法域则返回带理由的 UNSUPPORTED；恒等变换同样验证可恢复性。
- [x] 给楼梯上下翻转、半砖上下、石英轴、铁砧方向/损坏、蘑菇内外形态、水平朝向变成竖直等分别加入独立输入/预期；逆变换只补充性质验证，不代替这些案例。
- [x] 实现材料语义：亮灭熔炉/红石灯/红石火把归一物品；作物按种子/作物物品而非生长 metadata；双半砖归一半砖物品与数量 2。液体、火、传送门等无普通安装物品的状态按实际映射返回不可计价，绝不能 item==null → free；创造是否收费由核心模式决定。

```java
// price 的返回值先由内容族判定是否有合法安装物品。
if (item == null) return ConversionResult.unsupported("No material mapping for " + content.getState().getType());
return ConversionResult.supported(MaterialPrice.of(item, damage, count, itemTag));
```

- [x] 在 VanillaMaterialRulesTest 复用真实物品映射可用的夹具，断言双半砖=同变体半砖 2、作物阶段不改变种子、点燃身份不改变材料；测试注册表为空时只验证纯映射数据，不把未注册对象声称为真实注册集成通过。
- [x] 对随机/计划刻上下文逐项检查：可由当前状态正常继续演化就支持；需要缺失计划刻才能完整构造的特殊运行状态保存数据并给出具体不支持原因，不整体关闭运行状态族。
- [x] 运行 VanillaStateFamiliesTest、VanillaMaterialRulesTest 和既有变换测试；完整 build 后提交：`功能：实现原版基础与形态内容族`。

## 任务 4：附着、连接与轨道规则

**新建：** `src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/AttachmentFamily.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/RailFamily.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaAttachmentRulesTest.java`。
**修改：** [VanillaContentCatalog.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalog.java)。
**测试：** [VanillaStateFamiliesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaStateFamiliesTest.java)。

**消费：** VanillaStateRule、OrthogonalTransform.transformDirection/transformDirectionMask。**产出：** AttachmentFamily、RailFamily 的完整状态映射；普通支撑条件不返回装配成员。

- [x] 添加火把/按钮附着面、按钮按下位、拉杆附着面与旋转轴、活板门上下/开启、藤蔓多面、轨道直线/弯道/升降/供电的独立案例。轨道类型决定合法形态域，动力轨不得接受普通轨弯道。

```java
RailFamily family = new RailFamily();
BlueprintState rail = VanillaBlockStateEncoding.encode(ContentId.parse("minecraft:rail"), 2);
ConversionResult<BlueprintState> turned = family.transform(rail, OrthogonalTransform.quarterTurnY());
assertEquals(3, VanillaBlockStateEncoding.metadata(
    family.transform(rail, OrthogonalTransform.mirrorX()).value()));
assertEquals(5, VanillaBlockStateEncoding.metadata(turned.value()));
assertEquals(ConversionResult.Kind.UNSUPPORTED,
    family.transform(rail, OrthogonalTransform.quarterTurnX()).kind());
```

- [x] 运行 VanillaAttachmentRulesTest，先观察规则/断言失败，再实现几何面与轴变换。角度可表达但无原版 metadata 编码时整格拒绝，不改成附近“看起来差不多”的状态。
- [x] 用现有主轴旋转/镜像生成闭包，验证受支持结果逆变换恢复完整 metadata；独立预期固定升东轨→升南轨、X 镜像→升西轨以及供电位保持。生成闭包的程序去重矩阵，不凭固定数量声称全覆盖。
- [x] 支撑在既有执行点检查；禁止为了支撑主动补写选区外，普通相邻方块、双箱、红石连接不升级成 AssemblyGroup。目标被回调改变仍遵循既有硬失败/瞬时核对语义。
- [x] 运行 VanillaAttachmentRulesTest、VanillaStateFamiliesTest；完整 build 后提交：`功能：实现原版附着与轨道空间变换`。

## 任务 5：原版 TE 字段规则与物品数据边界

**新建：** `src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaTileEntityRules.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaTileEntityRulesTest.java`。
**修改：** [VanillaContentCatalog.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalog.java)、[VanillaContentDefinition.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentDefinition.java)、[VanillaMaterialRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRules.java)、[MinecraftTileEntityDataAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftTileEntityDataAdapter.java)、[TileEntityCodec.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/te/TileEntityCodec.java)、[TileEntityCodecs.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/te/TileEntityCodecs.java)。
**测试：** [MinecraftTileEntityDataAdapterTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftTileEntityDataAdapterTest.java)、[TileEntityCodecsTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/te/TileEntityCodecsTest.java)。

**消费：** VanillaComponentRule、可信组件服务、既有 TileEntityCodec.onCapture/onApply。**产出：** VanillaTileEntityRules.forEntityId(String, MinecraftTileEntityDataAdapter) 返回对应 VanillaComponentRule，第二参数是当前快照的可信服务；组合变换先得到目标 state，再变换组件，保持组件身份。通用安全封装仍由 MinecraftTileEntityDataAdapter 独占。

- [x] 按持久化类型逐项列出规则：Chest/Hopper/Furnace/Trap/Dropper/Cauldron、Sign/Skull/Music/RecordPlayer/FlowerPot/EnchantTable/Beacon/MobSpawner/Comparator/DLDetector/Control/EnderChest、Piston。实体字符串以 1.7.10 实际 writeToNBT/register 映射复核，不仅凭此清单拼写。
- [x] 在现有 TE 夹具先添加头颅地面 Rot 与墙面朝向的组合变换，以及告示牌文字、熔炉进度、唱片/花盆负载的保留断言。原版持久字段相同而未持久动画不同不能声称运行过程一致。

```java
// source/targetState 来自头颅夹具，trusted 是当前绑定的 MinecraftTileEntityDataAdapter。
VanillaComponentRule rule = VanillaTileEntityRules.forEntityId("Skull", trusted);
ConversionResult<ComponentData[]> transformed = rule.transform(source, targetState,
    OrthogonalTransform.quarterTurnY());
assertEquals(ConversionResult.Kind.SUPPORTED, transformed.kind());
assertEquals(source.getComponents().length, transformed.value().length);
for (ComponentData component : transformed.value()) trusted.validate(component);
```

- [x] 运行 VanillaTileEntityRulesTest 与 MinecraftTileEntityDataAdapterTest，观察预期失败，再把旧 transformSkull 的字段解释迁到对应原版规则；安全预算、深度、尾随、TE id 与坐标写入继续复用可信层。每份空间字段只变换一次，变换后重新检查预算。
- [x] 替换“整份 TE NBT 当物品 NBT”的原版路径：世界朝向/坐标/燃烧进度不进物品需求；头颅类型/玩家数据仅按真实原版物品格式进入根标签；容器内容受模式门控。花盆中的物品、唱片机内唱片等未被门控的可携带负载，以 MaterialPrice.ofItems 同时计入基础物品和附载物品；空负载只计基础物品。不能漏算附载，也不能因为旧接口只支持一种物品就把本可计价的状态判为不可恢复；确实无合法物品映射时才返回不支持计价，创造仍按恢复能力处理。
- [x] 末影箱只恢复方块本身持久数据，不复制玩家库存；命令方块保留既有权限约束；动态活塞需检查嵌套状态、方向、进度与成员闭包的必要运行上下文，证据不足时报具体不可恢复原因。稳定活塞另由任务 6 接入。
- [x] 复用限额夹具覆盖边界内/超限、错误实体 id、尾随字节、目标坐标重定位；同一恶意组件在创造与生存都必须先被拒绝，不能被门控掩盖。无需为每个无特殊字段 TE 重复同构测试。（可信层回归已通过；模式调用链矩阵随任务 6/8 接入。）
- [x] 运行 VanillaTileEntityRulesTest、MinecraftTileEntityDataAdapterTest、TileEntityCodecsTest；完整 build 后提交：`功能：统一原版组件变换与物品数据语义`。

## 任务 6：有效目标、成对结构与共享计价路径

**新建：** `src/main/java/club/heiqi/qz_architect/blueprint/placement/EffectivePlacementTarget.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementTargetResolver.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/PairedStructureFamily.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaAssemblyRulesTest.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/PlacementTargetResolverTest.java`。
**修改：** [MinecraftContentRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java)、[PlacementModeAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementModeAdapter.java)、[CreativeModeAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/CreativeModeAdapter.java)、[SurvivalModeAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/SurvivalModeAdapter.java)、[AdventureModeAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/AdventureModeAdapter.java)、[TransformedPlacementCursor.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/TransformedPlacementCursor.java)、[MinecraftPlacementWorldBridge.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftPlacementWorldBridge.java)、[ScopedPlacementCursor.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/placement/ScopedPlacementCursor.java)、[AssemblyGroup.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/placement/AssemblyGroup.java)、[ServerProjectionRegistry.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java)、[BudgetComputation.java](../../../src/main/java/club/heiqi/qz_architect/server/BudgetComputation.java)、[BudgetEnvironment.java](../../../src/main/java/club/heiqi/qz_architect/server/BudgetEnvironment.java)、[VanillaContentCatalog.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalog.java)。
**测试：** [PlacementJobTest.java](../../../src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java)、[BudgetComputationTest.java](../../../src/test/java/club/heiqi/qz_architect/server/BudgetComputationTest.java)。

**同时修改：** [TargetProbePort.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/placement/TargetProbePort.java)。

**消费：** 已安全校验且变换的 BlueprintContent、冻结规则与模式、ContentRelations、PlacementGroupSource。**产出：** EffectivePlacementTarget(BlueprintContent,ContentId[],TargetProbePort.Comparison)、getContent()/getOmittedComponents()/getComparison()；PlacementTargetResolver.prepare(BlueprintContent transformed, PlacementModeAdapter mode) throws IOException 与 prepareMaterialBudget(BlueprintContent transformed) throws IOException 均返回 ConversionResult<EffectivePlacementTarget>。模式新增 requiresMaterials()；创造 false，生存/冒险 true。prepareMaterialBudget 固定采用现有生存/冒险容器门控口径，和 prepare 共用内部处理函数，不构造虚假玩家。EffectivePlacementTarget 只保存不可变通用内容、明确省略的组件 ID 与比较方式。

- [x] 给现有成对测试加“缺件/成员冲突/跨片/部分匹配/镜像锚点换位/数量 2”的用例；给有效目标加同一熔炉内容在生存与创造下的匹配、价格、组件写入一致性用例。

```java
ConversionResult<EffectivePlacementTarget> result = resolver.prepare(transformed, mode);
if (result.kind() == ConversionResult.Kind.SUPPORTED) {
    BlueprintContent effective = result.value().getContent();
    ResolvedBlockState resolved = rules.resolve(effective);
    ConversionResult<MaterialPrice> demand = mode.requiresMaterials()
        ? rules.cost(effective, resolved) : ConversionResult.supported(MaterialPrice.free());
    // 只有 demand 为 SUPPORTED 才可进入安装；其他分类按任务 7 传播。
    // effective、比较方式与完整需求进入同一个工作片准备结果。
}
```

- [x] 运行 PlacementTargetResolverTest、VanillaAssemblyRulesTest 与相关 PlacementJobTest，先观察预期失败。实现 prepare 顺序：验证原输入及转换输出 → 分类 → 按模式去除允许省略的组件 → 再验证 → 解析有效状态；不能把 FAILED、损坏或超限压成 unsupported/null。
- [x] 门、床、双层植物、稳定伸出活塞基座/头实现相对位置、角色、相容性、成本锚点与顺序。门镜像调整铰链；活塞核对朝向、extended/sticky 与头部类型。普通邻接不成组，缩回活塞按单格处理；运动活塞不因稳定对通过就放行。
- [x] 从捕获内容建立关系，变换后重算伙伴位置并复核闭合；组员各自有效目标与组件全部预检通过才计价/写入。锚点统一给整组成本，成员侧不收费；不从世界补成员，不主动越界写入。成对接口仍为现有 RelativeOffset/AssemblyGroup，不增加任意依赖图。
- [x] 为 TargetProbePort.Comparison 增加 HOST_COMPONENT_PRESENCE：在 state/metadata 匹配后，由宿主 resolved block 的 hasTileEntity 判定应有 TE，忽略省略组件的数据。省略 TE NBT 不等于要求世界不存在 TE；箱子/熔炉生存模式必须验证这一点。精确组件与普通无组件目标仍使用原有比较方式。
- [x] 把现有 BUILD 作业的 prepare、probe、FINALIZE、VERIFY 与中止读回改为消费工作片内同一有效目标及比较方式；不得在各阶段重复调用 restoreTileEntityData 得到不同门控结论。缓存限于已有工作片/闭包生命周期，不驻留全蓝图。
- [x] BudgetComputation 使用 prepareMaterialBudget，保留源基准预算的生存材料口径；复用 BUILD 的组检查/计价函数，先验证组再累加锚点完整需求集合。生存/冒险 BUILD 的同一内容必须得到相同有效目标及需求；创造 BUILD 按创造有效目标准备、直接免材料，不因源预算中不可计价项拒绝恢复。模式造成的省略/不计价须显示清楚；源预算不随当前玩家模式/位置/平移改变，不改 S/B 契约。预算政策与规则快照冻结并进入签名，其他政策不得误用缓存。
- [x] 更新 BudgetEnvironment 的旧实现类名指纹及 policyFingerprint，包含内容定义/物品数量/组件规则/有效目标政策；仅在绑定失效时重算，旧作业不切换到新价格。
- [x] 对第二成员写失败和 FINALIZE TE 硬失败验证：锚点现场保留、全组本次收费按凭据退一次、成功前组不退款、S 不变；取消/接管/停机复用现有待结算路径，按同一整组有效目标收敛后发终态。
- [x] 运行 PlacementTargetResolverTest、VanillaAssemblyRulesTest、PlacementJobTest、BudgetComputationTest；完整 build 后提交：`功能：统一有效目标与原版组合安装计价`。

## 任务 7：恢复诊断贯穿捕获、转换与作业结果

**新建：** `src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementDiagnostic.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/CaptureRecoveryInspector.java`、`src/test/java/club/heiqi/qz_architect/integration/minecraft/CaptureRecoveryInspectorTest.java`。
**修改：** [PlacementSlot.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementSlot.java)、[TransformedPlacementCursor.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/TransformedPlacementCursor.java)、[MinecraftContentRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java)、[MinecraftWorldCaptureSource.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftWorldCaptureSource.java)、[ServerBlueprintCaptureManager.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerBlueprintCaptureManager.java)、[ClientBlueprintCaptureController.java](../../../src/main/java/club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java)、[ServerProjectionRegistry.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java)。
**测试：** [MinecraftContentRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRulesTest.java)、[PlacementJobTest.java](../../../src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java)。

**消费：** ConversionResult.Kind、原始内容身份/源位置/目标位置、装配关系与已有作业事件/结果通道。**产出：** PlacementDiagnostic(ContentId,long,long,String,String,String)：内容 ID、源索引、目标索引、阶段、组标识、原因；PlacementSlot.getDiagnostic()。索引到坐标由已知蓝图维度/投影锚点转换。CaptureRecoveryInspector 检查存储后的 CellSource 与已绑定 MinecraftContentRules，不读 World。

- [x] 在游标回归夹具返回 UNSUPPORTED、LOSSY、FAILED 三种结果，先断言原因和阶段能到达最终结果，FAILED 原始 cause 未被抹去；LOSSY 未授权时不写入。位置/组可定位且明细受现有限额约束。

```java
switch (converted.kind()) {
    case SUPPORTED: return PlacementSlot.supported(converted.value());
    case UNSUPPORTED: return PlacementSlot.unsupported(diagnostic);
    case LOSSY: return PlacementSlot.unsupported(lossyDiagnostic);
    case FAILED: throw new IOException(converted.diagnostic(), converted.cause());
    default: return PlacementSlot.unsupported(unclaimedDiagnostic);
}
```

- [x] 运行 MinecraftContentRulesTest 与 CaptureRecoveryInspectorTest，确认预期失败；实现时复用 PlacementSlot.supported(BlueprintContent)，新增携带诊断的不支持工厂。不能用无原因 unsupported 槽位吞掉分类。
- [x] 捕获单格一次读取 block、metadata、TE，构造不可变观察并交定义编码；通用可信组件服务先规范化/校验，异常使捕获失败。避免原版规则再单独从 World 读取另一个时刻的方块状态。
- [x] 在捕获完成前对已保存 CellSource 做预算化恢复检查，沿既有分片/游标生命周期推进；组合截断与冲突只增加恢复诊断，不改内容、不扩大选区。检查不重新读世界；跨 tick 不相容夹具中断言原观察两成员仍保留。
- [x] 有效但不可恢复的单元整组跳过，其余合法单元继续；严格占位冲突策略仍按现有语义处理，不能把能力不足冒充占位冲突。安全拒绝/FAILED 则进入硬失败收口，保留此前已完成单元。
- [x] 使用既有事件/结果说明携带总数与有界详情；没有可容纳文本的 wire 字段时在现有本地结果/服务端日志保留详情，使用既有不完整结果语义，不偷偷改错误码。用户可看到存在未恢复项，不能显示“完整还原”。
- [x] 运行 CaptureRecoveryInspectorTest、MinecraftContentRulesTest、PlacementJobTest；完整 build 后提交：`功能：保留原版恢复能力诊断与失败分类`。

## 任务 8：一次切换新原版贡献者并清理旧路径

**新建：** `src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributor.java`。
**修改：** [MinecraftContributions.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContributions.java)、[MinecraftContentRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java)、[MinecraftWorldCaptureSource.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftWorldCaptureSource.java)、[TransformedPlacementCursor.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/TransformedPlacementCursor.java)、[PlacementItemCostResolver.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementItemCostResolver.java)、[MinecraftTileEntityDataAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftTileEntityDataAdapter.java)、[BlueprintBlockAccess.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/client/BlueprintBlockAccess.java)、[MinecraftGhostModelResolver.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/client/MinecraftGhostModelResolver.java)、[ServerBlueprintCaptureManager.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerBlueprintCaptureManager.java)、[ClientBlueprintCaptureController.java](../../../src/main/java/club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java)、[ServerProjectionRegistry.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java)、[PlacementTileEntityValidation.java](../../../src/main/java/club/heiqi/qz_architect/server/PlacementTileEntityValidation.java)、[BudgetEnvironment.java](../../../src/main/java/club/heiqi/qz_architect/server/BudgetEnvironment.java)、[BudgetComputation.java](../../../src/main/java/club/heiqi/qz_architect/server/BudgetComputation.java)。
**清理：** [LegacyBlockStateEncoding.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/capture/LegacyBlockStateEncoding.java)、[LegacyBlockStateAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/LegacyBlockStateAdapter.java)、[VanillaBlockCatalog.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/VanillaBlockCatalog.java)。
**测试：** [MinecraftContentRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRulesTest.java)、[LegacyBlockStateAdapterTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/LegacyBlockStateAdapterTest.java)、[LegacyBlockStateEncodingTest.java](../../../src/test/java/club/heiqi/qz_architect/blueprint/capture/LegacyBlockStateEncodingTest.java)、[BlueprintPlatformIndependenceTest.java](../../../src/test/java/club/heiqi/qz_architect/blueprint/BlueprintPlatformIndependenceTest.java)。

**消费：** 任务 1–7 全部规则与公共端口。**产出：** VanillaContentContributor.register(ContributionRegistry)，按普通 bundle 绑定 CAPTURE/RESOLVE/TRANSFORM/RELATIONS/COST/CLASSIFY；所有原版入口只认新 schema。

- [x] 用贡献者集成夹具写旧原版 schema 拒绝测试，覆盖捕获后的恒等安装、预算、旋转和预览解析；非原版旧宿主内容按原有语义仍可解析。伪装为原版的模组注册项不能自动获得原版定义。

```java
ConversionResult<BlueprintContent> result = rules.transform(oldVanilla,
    OrthogonalTransform.identity());
assertEquals(ConversionResult.Kind.UNSUPPORTED, result.kind());
assertTrue(result.diagnostic().contains("重新捕获"));
assertEquals(0, hostFallbackInvocationCount);
```

- [x] 运行 MinecraftContentRulesTest，确认先失败；将生产 registerVanilla 切为新贡献者，TRUST 与 Host 独立注册。原版每能力仍遵守公共优先级，第三方指定能力覆盖照常生效；不能因原版内部统一定义强制要求插件覆盖整套能力。
- [x] 非原版确实还需要的旧格式字段与编码迁到 HostContentContributor 所属宿主实现，保留非原版格式语义；移除旧适配器中的原版规则和嵌套状态类型。删旧测试时将有价值回归迁到新族测试，不丢回归。
- [x] 统一捕获控制器、服务端输入验证、预算、放置、客户端预览与环境签名；旧原版拒绝显示重新捕获理由，不能变空气。核心不 import 原版目录，也不残留旧类名字符串的指纹漏项。
- [x] 搜索 LegacyBlockStateAdapter、LegacyBlockStateEncoding、VanillaBlockCatalog 的生产引用逐条审查；新原版路径不得依赖它们。删除已无调用的旧原版实现，保留文档中的历史描述只能明确标为历史。
- [x] 复用 BlueprintPlatformIndependenceTest 与仓库 dedicated-server 类加载守卫，确认新 shared 类型不会拉起客户端；预览仅消费规则产物，不增加渲染管线改动。
- [x] 运行所有新增原版测试、MinecraftContentRulesTest、BlueprintPlatformIndependenceTest；完整 build 后提交：`重构：切换原版适配器并移除旧原版编码`。

## 任务 9：覆盖收口、完整验证与接入说明

**新建：** `src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaCoverageTest.java`。
**修改：** [README.md](../../../docs/README.md)、[README.md](../../../README.md)。
**测试：** [VanillaContentCatalogTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalogTest.java)、[VanillaStateFamiliesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaStateFamiliesTest.java)、[VanillaAttachmentRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaAttachmentRulesTest.java)、[VanillaTileEntityRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaTileEntityRulesTest.java)、[VanillaAssemblyRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaAssemblyRulesTest.java)、[VanillaMaterialRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRulesTest.java)、[MinecraftContentRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRulesTest.java)、[PlacementJobTest.java](../../../src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java)、[BudgetComputationTest.java](../../../src/test/java/club/heiqi/qz_architect/server/BudgetComputationTest.java)。

**消费：** 绑定时真实目录与前述验证结果。**产出：** 每个已注册原版身份的捕获、恒等解析、变换、组件、关系、材料能力结论；自动化/集成/实机证据分别标记。清单从目录派生，不维护另一份静态“总数”。

- [ ] 覆盖守卫对真实目录每个身份要求唯一非空定义，并检查其能力项有明确结论。缺实现不能被写成合法 UNSUPPORTED；每条受限结论必须归因于具体不可表达姿态、模式限制、组合不完整或缺失运行上下文。

```java
for (ContentId id : registeredVanillaIds) {
    VanillaContentDefinition definition = catalog.definition(id);
    assertNotNull("Missing vanilla definition: " + id, definition);
}
assertEquals(registeredVanillaIds.size(), distinctDefinitionIds.size());
```

- [ ] 纯 JVM 注册表为空时不得让上述断言空循环变绿：使用现有集成初始化或明确将真实注册覆盖标记为尚未验证；纯规则测试仍独立执行。不能为通过守卫给生产路径塞虚构注册项。
- [ ] 审查八类验收：基础变体、朝向轴形态、附着连接、成对结构、运行状态、容器机器 TE、其他原版 TE、活塞临时状态。检查每个身份的完整 metadata 保留与材料结论，而非仅统计文件或方法实现。
- [ ] 执行 `gradlew.bat build`，预期退出码 0、所有测试/check 通过；记录命令、退出码与报告路径。验证安全失败不被弱模式吞掉、退款单元不重复返还、预览同 schema、模式切换不复用错误预算。已通过的检查不无故重复。
- [ ] 更新使用说明：旧原版蓝图需重新捕获；“保存成功”不等于“完整恢复”；生存/冒险容器省略项；真实受限状态与诊断入口。把字段位定义、运行上下文判断和局部失败原因放入对应源码注释；接入说明展示普通贡献者、唯一内容定义与可信服务边界。
- [ ] **实机未验证（未获本轮授权，作为后续验收项保留）**。实机仅在用户另行授权后进行：代表样例包含门铰链/床/双植物/稳定与运动活塞、上下楼梯/升降轨、地面与墙面头颅、燃烧熔炉/箱子、液体/红石/作物、告示牌/花盆/唱片机。记录捕获内容、恒等及可表达旋转/镜像、模式、缺件、失败现场与后续 tick；逐项区分瞬时恢复与自然演化。未运行项保留“未验证”，不据此声称全部原版实机通过。
- [ ] `git diff --check` 与当前 Git 状态复核，通过后提交：`文档：记录原版适配器能力与验证边界`。若本任务包含测试代码，则提交前同样要求完整 build；汇总实现完成项、受限能力、实机待证项、提交与 issue 状态。

## 自审映射与交接

| 规格主题 | 承担任务 | 核验依据 |
| --- | --- | --- |
| 唯一权威、真实身份与快照 | 1、2、8 | 编码往返、唯一目录、旧格式拒绝、失效闭包 |
| 内容族与变换完整性 | 3、4、5 | 独立预期、逆变换、非方向位、组件空间字段 |
| 捕获真实现场与不补件 | 6、7 | 保存后的内容检查、跨 tick 冲突、裁域零写 |
| 有效目标、材料数量与模式 | 1、3、5、6 | 需求/匹配/写入一致、双半砖与附载数量、原子扣费、无映射非免费 |
| 成对安装与失败结算 | 6、7、9 | 整组预检、唯一成本锚点、硬失败退款、收敛终态 |
| 扩展边界与宿主安全 | 2、5、8 | 选择不回落、可信服务共享、限额/坐标、平台守卫 |
| 完整覆盖与证据分层 | 9 | 实际注册目录、完整 build、授权后的实机记录 |

本次计划编写只修改计划、规格状态与导航，不修改产品代码。建议在当前会话原生执行：接口在内容规则、材料、预算与作业之间紧密相连，串行推进可减少上下文复制；子代理方案可选，但必须由用户授权。按 writing-plans 的执行交接要求，计划审阅及执行方式确定后，才创建实施 worktree 并启动任务 1。
