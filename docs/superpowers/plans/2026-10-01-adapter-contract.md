# 适配器语义状态与正常施工 实施计划

> **面向 agent 执行者：** 必需子技能：使用 subagent-driven-development（推荐）或 executing-plans，按任务逐个实施本计划。步骤用复选框（`- [ ]`）语法跟踪。

**目标：** 在 Minecraft 1.7.10 GTNH 环境中，用真实物品和正常初始化施工，统一安全裁决、原版命名状态和材料结算，不克隆机器运行存档。

**架构：** 复用 Definition -> Catalog -> indexed bundle -> RuleSnapshot，在同一主干增加只产出不可变数据的 CONSTRUCTION 能力。可信 Minecraft runner 消费作业绑定的操作者和现有 UnitChargeReceipt；普通方块安装不再经静默 setBlock + 原 TE 恢复。世界观察、成本权威、工作片和 BUILD 结算保持原边界。

**技术栈：** Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、GTNH 2.9.0-beta-3、Gradle 9.3.1、JDK 25/Jabel、Java 8 bytecode、JUnit 4。

**开发模式：** 稳定安全/编码/声明契约采用 test-driven-development；真实 ItemBlock、事件、机器初始化、资源副作用与 Ghost 采用 runtime-driven-development。每个任务再次注明模式，只保留能防真实回归或替代实机验证的测试。

**Spec：** [已认可正式规格](<../specs/2026-10-01-adapter-contract-design.md>)，用户于本轮明确“确认规格”。计划尚未认可；不等同于实现授权。

**基线：** 编写时 main / 23e8762，产品代码仍来自 6c41ba6。执行前重新检查 Git；不覆盖用户新增改动。

## Global Constraints

- 重点为 Minecraft 1.7.10、Forge 10.13.4.1614、GTNH 2.9.0-beta-3；不修改 [dependencies.gradle](<D:/Code/MC/Qz-Architect/dependencies.gradle>) 的 GTNH 真源或依赖边界。
- blueprint/** 不引入 Minecraft/Forge 类型；平台施工声明、物品解码和 actor 留在 integration/minecraft/**。
- 唯一原版状态 schema 是 qz_architect:vanilla_1_7_10_block_state@1；旧 @0、裸 qz_architect:metadata、缺必填字段拒绝并提示重新捕获。文件/网络协议版本不变。
- 安全门为保守 OR：ContainerGateAdapters 的任一 true 不能被 CLASSIFY 的胜者 false 撤销。失效仅影响新绑定，不能改变在途单元。
- 只走正常物品放置或已验证等价路径；不恢复原 TE，不从源 owner/UUID/formed/库存/储能创建新资产。真实付费物品自身合法 NBT 必须保留。
- 成本与施工声明一致，资源首副作用前扣取；正常 API 消费交给它的那份物品，不额外取玩家/容器第二份。
- 保留 PREFLIGHT -> APPLY -> FINALIZE -> VERIFY -> NOTIFY -> RELEASE；失败单元按既有政策内部返还并保留现场；成功单元与 VERIFY warning 不退款。
- 不新增世界回滚、子事务、通用 UI 宏、操作脚本、全选区逐格施工计划或任意依赖图；MOVE、S/B、CLOSING、取消者交付不变。
- 首批只开放有真实消费方的 ITEM_USE 和既有世界源流体路径；Cover/lens/升级/插入/绑定/扳手操作未经验证一律 UNSUPPORTED，不先建接口大全。
- 默认正常放置只施工空目标或跳过稳定字段已匹配的目标。无法正常局部修复的半组、未经验证的拆卸/替换，在扣料前拒绝；不得用 setBlockToAir 证明所有机器可拆卸。
- common/server 不触发 client-only 类；预览只使用完整 GhostStateView.content 与自有 GhostMesh，不引入 TESR/Tessellator。
- 仅计划阶段更新规格状态、计划和恢复笔记，不修改产品代码或 [AGENTS.md](<D:/Code/MC/Qz-Architect/AGENTS.md>)。执行阶段修改 [AGENTS.md](<D:/Code/MC/Qz-Architect/AGENTS.md>) 的准确替代文字须随计划评审明确认可。
- 不自动启动游戏、runClient/runServer；实机前取得用户对实例和启动的明确授权。缺授权/实例时暂停实机依赖任务，不用纯 JVM 绿灯替代。
- 代码交付增量完整 build 成功才可本地提交；不 push/tag/release，不改历史或删分支。提交有对应 issue 时必须引用，没有则说明原因。
- 不用 PowerShell，不请求 sandbox escalation。命令用已加载用户/系统环境的 Node execFile；保留当前 PATH，补 HOME/USERPROFILE/HOMEDRIVE/HOMEPATH/APPDATA/LOCALAPPDATA。

## Review Focus

- RF1：供应物品身份相同但带额外合法 NBT。需求不能被源 TE 污染，runner 必须使用本次实扣的完整身份，退款不能换成无 NBT 样本。任务 3 契约测试、任务 4 实机观察。
- RF2：模组 API 拒绝后保留/退回输入，或在变世界后抛异常。失败只按原凭据结算一次，不重复入账、不自动重放；无法约束的外部材料访问不开放。任务 4 拒绝/异常场景。
- RF3：门/床一成员已匹配、伙伴缺失，或变换/裁域后只剩半组。不能调用一次双格物品又覆盖匹配成员，不能向域外补件；没有正常修复路径则提前拒绝。任务 5 场景。
- RF4：作业跨 tick 时安全门/映射失效，或操作者离线、权限变化、被接管。冻结事实不换价，实际权限每次动作前重检；无法绑定合法 actor 则保留未决责任，不冒用蓝图 owner。任务 1 冻结测试、任务 4/6 实机。
- RF5：已存在相同型号机器含库存/EU/网络身份，或放置后下一 tick 形成/改状态。只匹配稳定构造/配置字段，不清空已有资产；VERIFY 只诊断，不回写/退款。任务 3/6/7 场景。

## 文件职责与接口

路径均相对仓库根，现有文件的位置以当前源码为准；下面是有明确消费者的新文件，不是备用框架。

| 文件 | 职责 |
| --- | --- |
| [ContainerGateAdapters.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/gate/ContainerGateAdapters.java>) 内新增 Snapshot | 当前绑定的不可变保守事实；不新建第二套注册系统 |
| `integration/minecraft/vanilla/VariantStateFamily.java` | 纯变体双向命名表与合法域 |
| `integration/minecraft/vanilla/GrowthStateFamily.java` | 树叶独立位、树苗成长位、作物阶段等专用语义，不能压成 variant |
| `integration/minecraft/construction/MinecraftConstructionPlan.java` | 构造身份、有效目标、单个物品意图、姿态和既有单格/双格作用域 |
| `integration/minecraft/construction/PlacementPose.java` | 有限点击偏移、面、hit、yaw/pitch/sneaking 参数；不携带玩家 |
| `integration/minecraft/construction/MinecraftConstructionRunner.java` | 同一主线程执行可信正常物品路径，不决定账本终态 |
| `integration/minecraft/vanilla/VanillaConstructionRule.java` | 原版施工目标提炼、物品与姿态映射；复用成本表 |
| `integration/minecraft/gtnh/GtnhContentContributor.java` | 可选 GT/AE 定义在原 ContributionRegistry 的装配入口 |
| `integration/minecraft/gtnh/GregTechConstructionRule.java` | 经目标版本验证的 GT 型号、物品 damage/NBT、方向翻译 |
| `integration/minecraft/gtnh/AppliedEnergisticsConstructionRule.java` | 经目标版本验证的 AE 独立方块身份/朝向翻译，不顺带 multipart |

以上路径前缀均为 src/main/java/club/heiqi/qz_architect/。不拆分 ServerProjectionRegistry 的其它业务，不新增现代平台实现。

### 共享签名

以下为本计划要落地的接口，现有类型保持原包；新类型全部在 integration/minecraft/construction。除现有 ConversionResult 外不新建错误分类体系。

```java
// MinecraftContentCapabilities；能力 ID 为 qz_architect:construction。
public static final Capability<Construction> CONSTRUCTION;
@FunctionalInterface
public interface Construction {
    ConversionResult<MinecraftConstructionPlan> prepare(
        BlueprintContent source, ResolvedBlockState observedState) throws IOException;
}

// MinecraftContentRules；对当前快照选择能力、校验声明并比较独立 COST 胜者。
public ConversionResult<MinecraftConstructionPlan> prepareConstruction(
    BlueprintContent source) throws IOException;

// MinecraftConstructionPlan：全部防御复制；仅 ITEM_USE，无开放 World 回调。
public enum Operation { ITEM_USE }
public static MinecraftConstructionPlan itemUse(
    ContentId constructionType, BlueprintContent target,
    MaterialPrice price, MaterialRequirement placementItem,
    PlacementPose pose, RelativeOffset[] members);
public ContentId constructionType();
public BlueprintContent target();
public MaterialPrice price();
public MaterialRequirement placementItem();
public PlacementPose pose();
public RelativeOffset[] members();
public Operation operation();

// PlacementPose：clickOffset 相对安装单元锚点，不是任意坐标写入许可。
public static PlacementPose of(RelativeOffset clickOffset, int side,
    float hitX, float hitY, float hitZ, float yaw, float pitch, boolean sneaking);
public RelativeOffset clickOffset();
public int side();
public float hitX(); public float hitY(); public float hitZ();
public float yaw(); public float pitch(); public boolean sneaking();

// MinecraftConstructionRunner；它从 receipt 的真实 chargedAmounts 解码输入。
public EffectOutcome apply(WorldServer world, EntityPlayerMP actor,
    int x, int y, int z, MinecraftConstructionPlan plan, UnitChargeReceipt receipt);
```

约定：计费模式必须有属于当前 run/单元的未决 receipt，校验由现有 BuildJob/MaterialBuffer 执行，runner 不自行伪造或结算凭据。创造模式 receipt 为 null 且必须核对 actor 当前实际模式与 run 的收费政策相符；构造栈使用 plan.price().items() 中唯一的 RequiredItemStack 的 item/damage/itemTag 创建，并验证 placementItem 匹配；只包含目标需要的合法身份/配置，不使用 source TE。操作消耗与既有计价矢量对应；本批 ITEM_USE 仅开放一个安装物品、数量 1、无额外工具/资源输出的已验证操作。其它资源操作继续走已有流体事务或拒绝，不擅改 MaterialBuffer 的全额失败返还。

成员数组只允许原点单成员，或原点加既有 ContentRelations 的唯一伙伴；不能表达任意图。点击邻块只为正常物品定位，不授权激活/修改邻块容器；正常 tick 邻域演化另属模组行为。只读准备确定一个姿态，不把多次尝试点击当求解器。

## 任务 1：冻结安全事实并接入最终 OR 判定

**开发模式：** test-driven-development。防 CLASSIFY 覆盖真实容器门的回归，不扩展其它安全服务。

**文件：**
- 修改 [ContainerGateAdapters.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/gate/ContainerGateAdapters.java>)。
- 修改 [TrustedComponentServices.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/TrustedComponentServices.java>)、[MinecraftContentRules.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java>)、[MinecraftContributions.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContributions.java>)、[HostContentContributor.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/HostContentContributor.java>)。
- 测试 [ContainerGateAdaptersTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/gate/ContainerGateAdaptersTest.java>)、[MinecraftContentRulesTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRulesTest.java>)。

**接口：** 消费现有 BlockIdentityResolver、MinecraftRegistryView.blocks()、CLASSIFY、RuleSnapshot 和安全门 revision/fingerprint。产出 ContainerGateAdapters.snapshot(Map<ContentId, Block>) -> Snapshot，Snapshot.isContainer(Block, int) -> boolean；可信服务通过 TrustedComponentServices.containerGate() -> ContainerGateAdapters.Snapshot 提供本绑定的 Snapshot；MinecraftContentRules 的 trustedGate 字段只持有这份不可变事实。

- [ ] 在 ContainerGateAdaptersTest 的现有进程状态收尾下添加冻结行为测试，在 MinecraftContentRulesTest 的真实 bundle 用例中让高优先级 CLASSIFY 对门控方块返回 false；断言 rules.isContainer 仍 true，生存/冒险需求与执行都使用该事实。

```java
// 位于已有 ContainerGateAdaptersTest；PLAIN 与进程状态夹具已存在。
@Test public void boundGateFactsDoNotChangeAfterInvalidation() {
    int[] enabled = { 1 };
    ContainerGateAdapters.register(new ContainerGateAdapter() {
        @Override public String id() { return "test:frozen_gate"; }
        @Override public boolean isContainer(Block block, int metadata) {
            return block == PLAIN && enabled[0] == 1;
        }
    });
    Map<ContentId, Block> blocks = Collections.singletonMap(ContentId.parse("test:plain"), PLAIN);
    ContainerGateAdapters.Snapshot first = ContainerGateAdapters.snapshot(blocks);
    enabled[0] = 0;
    ContainerGateAdapters.invalidate();
    ContainerGateAdapters.Snapshot second = ContainerGateAdapters.snapshot(blocks);
    assertTrue(first.isContainer(PLAIN, 0));
    assertFalse(second.isContainer(PLAIN, 0));
}
```

- [ ] 运行 gradlew.bat test --tests '*ContainerGateAdaptersTest' --tests '*MinecraftContentRulesTest'；确认新增 API 缺失/错误 OR 的失败，不把 bootstrap 缺失算 RED。
- [ ] 在绑定期对当前真实注册 Block 的 metadata 0..15 固化门控结果，存于有界不可变 Snapshot；未知 Block/越界 metadata 在进入本查询前由解析校验拒绝。HostContentContributor 的绑定期 gate 数组也改为消费同一 trusted Snapshot，不再独立热读生成第二份安全事实；模式/生产计价只消费最终判定，低层遗留的实时辅助入口不能接回在途作业。安全签名与既有失效链相连，无语义签名仍不能伪造跨重启命中。

```java
// MinecraftContentRules 的现有 isContainer；selectedContainer 按原 CLASSIFY 选择路径取得。
return trustedGate.isContainer(state.getBlock(), state.getMetadata()) || selectedContainer;
```

- [ ] 运行上述定向测试及 gradlew.bat build；增加旧快照保留事实、新快照重新绑定的断言，核对原代价/TE安全行为未被取消。
- [ ] 仅暂存本任务文件，本地提交“修复：冻结容器安全门并保留保守并集”。有对应 issue 时附编号；没有则交付说明记明仓库当前无对应 issue。

## 任务 2：原版 @1 命名状态与完整合法域

**开发模式：** test-driven-development。纯状态逻辑可稳定复现 tallgrass 缺字段、残余位和 opaque 变换回归；真实注册覆盖保留 bootstrap 门槛。

**文件：**
- 新建 `VariantStateFamily.java`、`GrowthStateFamily.java`（路径见文件职责）。
- 修改 [BasicStateFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/BasicStateFamily.java>)、[MetadataStateFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/MetadataStateFamily.java>)、[VanillaBlockStateEncoding.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaBlockStateEncoding.java>)、[VanillaStateRule.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaStateRule.java>)、[VanillaContentCatalog.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalog.java>)、[VanillaContentContributor.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributor.java>)。
- 按实际字段修改 [DirectionalFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/DirectionalFamily.java>)、[AxisShapeFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/AxisShapeFamily.java>)、[AttachmentFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/AttachmentFamily.java>)、[RailFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/RailFamily.java>)、[LiquidStateFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/LiquidStateFamily.java>)、[PairedStructureFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/PairedStructureFamily.java>)；不合并其空间语义。
- 修改 [LegacyBlockStateAdapter.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/LegacyBlockStateAdapter.java>)。
- 测试 [VanillaContentContributorTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributorTest.java>)、[VanillaCoverageTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaCoverageTest.java>)；新建同目录 `VanillaStateDomainTest.java`；扩展 [LegacyBlockStateAdapterTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/LegacyBlockStateAdapterTest.java>) 的行为测试，不新建源码文本断言。

上述生产路径前缀 src/main/java/club/heiqi/qz_architect/，测试前缀 src/test/java/club/heiqi/qz_architect/。

**接口：** 消费现有 VanillaStateRule.capture/resolve/transform、命名 StateValue 与 ContentRelations。产出 VariantStateFamily(ContentId id, Map<Integer, String> variants) 和包内合法域查询 VanillaStateRule.legalMetadata(ContentId id) -> int[]；专用族也从字段声明导出域，不保留另一份 allowed 位图权威。

- [ ] 新增最小行为样例；测试必须读取捕获出的 variant，再核对独立预期 metadata，不只做自身往返。对旧 @0、@1 裸 metadata、缺属性、额外属性、错类型各有拒绝输入。

```java
@Test public void tallgrassRequiresNamedVariant() throws Exception {
    ContentId id = ContentId.parse("minecraft:tallgrass");
    Map<Integer, String> variants = new LinkedHashMap<>();
    variants.put(0, "dead_bush");
    variants.put(1, "grass");
    variants.put(2, "fern");
    VariantStateFamily family = new VariantStateFamily(id, variants);
    BlueprintState fern = family.capture(id, 2).value();
    assertEquals(StateValue.token("fern"), fern.getPropertyValue(0));
    assertEquals(2, family.metadata(fern));
    BlueprintState missing = BlueprintState.content(VanillaBlockStateEncoding.SCHEMA, id,
        new ContentId[0], new StateValue[0]);
    assertThrows(IOException.class, () -> family.metadata(missing));
}
```

- [ ] 运行 gradlew.bat test --tests '*VanillaStateDomainTest' --tests '*VanillaContentContributorTest'；确认目标字段/拒绝行为失败，而非夹具注册失败。
- [ ] 将 SCHEMA 改为 @1；去掉 MetadataStateFamily 的 hasMetadata 兼容分派以及 tallgrass 无属性默认支路。纯零态只声明 meta 0；纯变体来自双向表；树叶种类/持久/衰减、树苗种类/成长、作物阶段、红石强度各自保留独立字段。schema 与完整键集先校验，字段重新编码后必须无残余位。transform/resolve 都使用严格 metadata(state) 路径，不能直接调用 semanticMetadata 绕过 schema 检查。

```java
// MetadataStateFamily：resolve 是平台观察编码，不授予施工资格。
if (!VanillaBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
    throw new IOException("原版状态格式不受支持，请重新捕获蓝图");
}
int metadata = semanticMetadata(state);
if (metadata < 0 || metadata > 15) {
    throw new IOException("原版命名属性不完整或值域非法");
}
return metadata;
```

- [ ] 从 resolve 移除“施工不可达”判断，移到任务 3 的施工准备；合法运行态仍可捕获、解析。未知 opaque 非 identity 返回 UNSUPPORTED；identity 只维持观察，不能授权施工。方向/附着/双格给一个独立预期例及逆变换，合法域检查不靠拒绝后 continue。
- [ ] 改 VanillaCoverageTest：从声明合法域逐项真实 capture -> token -> transform -> resolve -> cost；不可施工由施工域另断言拒绝，不裁掉 capture 样本。bootstrap 未就绪明确 skip 与未验收，不输出“完整原版覆盖”。
- [ ] 运行 gradlew.bat test --tests '*Vanilla*' --tests '*LegacyBlockState*'，再 gradlew.bat build；仅提交本任务文件：“重构：原版状态统一为严格命名 @1 契约”。

## 任务 3：施工声明、有效目标和成本同源校验

**开发模式：** test-driven-development。验证数据契约、未知必要字段拒绝以及真实材料身份，暂不把任何 runner/mock 写入视为施工验收。

**文件：**
- 新建 `MinecraftConstructionPlan.java`、`PlacementPose.java`、`VanillaConstructionRule.java`（路径见文件职责）。
- 修改 [MinecraftContentCapabilities.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentCapabilities.java>)、[MinecraftContentRules.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java>)、[PlacementTargetResolver.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementTargetResolver.java>)、[PlacementItemCostResolver.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementItemCostResolver.java>)、[VanillaMaterialRules.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRules.java>)、[VanillaContentDefinition.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentDefinition.java>)、[VanillaContentContributor.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributor.java>)。
- 测试现有 [PlacementTargetResolverTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/PlacementTargetResolverTest.java>)、[MaterialIdentityRequirementTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/blueprint/projection/MaterialIdentityRequirementTest.java>)；扩展 [VanillaMaterialRulesTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRulesTest.java>)、[VanillaContentContributorTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributorTest.java>)；新建 `integration/minecraft/construction/MinecraftConstructionPlanTest.java`。

生产/测试路径前缀同任务 2。

**接口：** 消费任务 1 的最终安全事实、任务 2 的严格观察值与现有 COST；产出共享签名中的 CONSTRUCTION、prepareConstruction 与不可变 plan。PlacementTargetResolver.prepare/prepareMaterialBudget 保持原返回类型，但消费 plan.target()；整个 source 先过可信校验，不能先丢 TE 再推断型号。

- [ ] 覆盖 RF1：写声明防御复制、非法姿态、非法作用域测试；在现有真实原版 Fixture 中新增“炉子构造目标不包含 BurnTime/Items，但保留方向”“未知必要字段拒绝”“已有同构造机器库存不参与匹配”的用例。对供料物品附合法 item NBT，assert MaterialIdentities.toStack(keyOf(actual), 1) 的 key 仍相等。

```java
@Test public void placementPoseRejectsNonFiniteOrInvalidInputs() {
    RelativeOffset origin = new RelativeOffset(0, 0, 0);
    assertThrows(IllegalArgumentException.class,
        () -> PlacementPose.of(origin, 6, .5f, .5f, .5f, 0, 0, true));
    assertThrows(IllegalArgumentException.class,
        () -> PlacementPose.of(origin, 1, .5f, .5f, .5f, Float.NaN, 0, true));
}
```

- [ ] 运行 gradlew.bat test --tests '*MinecraftConstructionPlanTest' --tests '*PlacementTargetResolverTest' --tests '*VanillaMaterialRulesTest'；确认目标契约失败。
- [ ] 注册 CONSTRUCTION 在同一个 indexed bundle/schema 选择中。plan 数据只允许已受信 ITEM_USE，target 是稳定构造/已验证配置，不携带 source TE。按内容明确区分必要构造信息、支持配置、顶层排除运行字段；损坏、未知必要数据、不可操作配置不能改成普通“不需要 TE”。
- [ ] 使用同一冻结映射生成 COST 与构造物品；选择后仍比较独立 COST 胜者的 requirements()、fluidRequirements() 与 plan 的相应值，检查 placementItem 数量、成员及物品合法性。创造也必须做此校验，资源收费在 BuildJob 的模式政策处决定。

```java
// prepareConstruction 已拿到选中的 plan 与独立 COST price 后：
if (!price.requirements().equals(plan.price().requirements())
    || !price.fluidRequirements().equals(plan.price().fluidRequirements())) {
    return ConversionResult.unsupported("施工声明与材料计价不一致");
}
```

- [ ] 明确“观察运行位”和“施工目标”区别：capture 完整保留；只有规则正面声明排除的运行字段才从目标提炼中去除。若目标仍请求 powered/growth 等不可正常达到值则拒绝，不写 metadata 实现。lit_furnace 的正常新建身份可明确映射 furnace，并声明燃烧是排除运行态；不得泛化为抹去未知字段。
- [ ] 流体仍走既有 FLUID_SOURCE/FLUID_CONTAINER，不能因为没有 ITEM_USE 声明将可靠源拒绝或猜 meta 0。HostContentContributor 不默认授予未知 mod CONSTRUCTION。空格、预算 S 和模式收费边界保持原语义。
- [ ] 同一新有效目标用于匹配、需求及 VERIFY；比较观测侧也通过已绑定构造规则提炼稳定字段，不直接比较原 TE，且不因此操作既有库存/EU。默认无已验证配置支持时，有配置请求就 UNSUPPORTED。
- [ ] 运行 gradlew.bat test --tests '*MinecraftContentRulesTest' --tests '*PlacementTargetResolverTest' --tests '*MaterialIdentityRequirementTest' --tests '*MinecraftConstructionPlanTest' --tests '*Vanilla*'，再 gradlew.bat build；提交“重构：加入不可变施工声明与统一目标计价”。此增量仅是数据契约，不声明正常放置已完成。

## 任务 4：正常放置 runner 接入凭据及 BUILD

**开发模式：** runtime-driven-development。正常权限/事件/物品 hook/失败返还依赖真实 Forge；沿用现有结算回归，不用 mock setBlock 验证等价。

**文件：**
- 新建 `MinecraftConstructionRunner.java`（路径见文件职责）。
- 修改 [MinecraftPlacementWorldBridge.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftPlacementWorldBridge.java>)、[PlacementStateResolver.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementStateResolver.java>)、[SurvivalModeAdapter.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/SurvivalModeAdapter.java>)、[AdventureModeAdapter.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/AdventureModeAdapter.java>)、[CreativeModeAdapter.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/CreativeModeAdapter.java>)、[PlacementModeAdapter.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementModeAdapter.java>)。
- 修改 [ServerProjectionRegistry.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java>) 的 BuildJob 初始化、PREFLIGHT、chargeUnit、writeUnit/writeMember、FINALIZE/verification target 与未决收口；不改 MOVE/取消交付。
- 修改 [AGENTS.md](<D:/Code/MC/Qz-Architect/AGENTS.md>) 的两条旧规则及模式/门控/世界桥最近注释；采用任务 7 中给出的准确替代范围，与本任务行为同时提交，不等到最终验收才同步。
- 复用 [BuildPipelineTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/server/BuildPipelineTest.java>)、[BuildSettlementTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/server/BuildSettlementTest.java>)、[BuildInterruptionRecoveryTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/server/BuildInterruptionRecoveryTest.java>)、[MaterialBufferRefundTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/blueprint/projection/MaterialBufferRefundTest.java>)，按实机发现的稳定账本反例扩展，不新增生产 mock 接口。

**接口：** 消费任务 3 plan、MaterialIdentities.toStack(MaterialIdentity, long)、UnitChargeReceipt.getChargedAmounts()、当前 actor 与现有 EffectOutcome；产出共享 apply 签名。主编排以 work slice/单元生命周期保留计划，不全域常驻。

- [ ] 经用户授权锁定测试实例和 Forge/GTNH jar；先手放石块、带名称的箱子和炉子，再运行现状投影同输入，记录 item/meta/NBT、目标朝向、权限事件、物品余额与 TE 默认值。日志写已有 latest.log，精确版本/操作结论写最近源码注释，不新建长期流水报告。
- [ ] 在安装单元边界和正常物品 hook 加临时日志：run/unit、actor profile、operation、来源精确身份、扣料前后、hook 调用次数、输入栈前后、EffectOutcome/settlement。手放与投影都须看到对应初始化/事件；缺少日志命中先修观测，不能据此宣布等价。
- [ ] 在当前 jar 源码中跟踪服务端正常右键链，以 ItemStack.tryPlaceItemIntoWorld 及它的 Forge 放置事件为起点，核对调用者还承担哪些 PlayerInteract/权限检查；runner 采用完整验证后的等价链。单纯调用 ItemBlock.placeBlockAt 或 World.setBlock 不足。actor 必须绑定当前作业操作者；不先验强制 FakePlayer，也不能从源 owner 借权限。
- [ ] runner 只接收本单元已扣/托管的输入，按 receipt 的实际身份还原 ItemStack，不用报价样本替换实际 NBT；它不直接从玩家背包或投影容器再取料。不允许物品从其它未授权槽取材料。姿态/临时持物上下文退出时收尾，不把恢复上下文扩成 world rollback；不能证明副作用与权限等价的物品暂不开放。
- [ ] 替换普通 BUILD 的静默安装/metadata 恢复/原 TE apply。PREFLIGHT 冻结完整 plan 与 scope，首副作用前 chargeUnit；APPLY 每个 plan 只调用一次。在既有 PendingUnit 保留进入/效果状态，FINALIZE 读取既有结果而不再次进入 hook；可能改变的拒绝/异常不可自动重放。FINALIZE 只完成已声明正常收尾，不再再次放置或复制 TE。现有世界观察桥可继续观察/只读 VERIFY，旧写入口无生产消费方则删除，不留兼容施工支路；已有流体消费者不得被误删。
- [ ] 以箱子/炉子验证初始化、朝向和实际供料 NBT；事件取消验证零变世界且凭据返还一次。测试区可恢复的开发期异常在进入 hook 后触发，确认 MAY_HAVE_CHANGED、保留现场、不自动重放，关闭异常开关后重试只重新匹配当前世界。
- [ ] 覆盖 RF2：拒绝后的输入留存/返还仍属于同一凭据，不在模组返回物和核心全额返还中重复入账；首批操作不得有未管理掉落/空容器/工具耗用。实测发现额外输出或暗取材料就关闭该声明，不能用“两次扣料再补一次”支持它。失败补偿不是原子安装，原允许保留现场的政策不改。
- [ ] 覆盖 RF4：权限取消、actor 离线/接管/停机时，不换成蓝图 owner 或假 operator；待结算单元先按既有政策收敛，再发布终态和 release。跨 tick 失效后当前 plan/价格不变，新 run 使用新绑定。
- [ ] 运行 gradlew.bat test --tests '*BuildPipelineTest' --tests '*BuildSettlementTest' --tests '*BuildInterruptionRecoveryTest' --tests '*MaterialBufferRefundTest'，再 gradlew.bat build；关闭临时探针与故障注入，在交付配置同场景复测。记录实际边界后提交“重构：BUILD 使用正常物品施工与实扣凭据”。缺实机证据不得把本任务标完成。

## 任务 5：原版施工域、方向和成对物品的实机闭环

**开发模式：** runtime-driven-development。输入姿态、支撑、同步双格写和自然演化不能只由 metadata 算法证明。

**文件：** 修改 `integration/minecraft/vanilla/VanillaConstructionRule.java`、[VanillaMaterialRules.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRules.java>)、[PairedStructureFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/PairedStructureFamily.java>)、[DirectionalFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/DirectionalFamily.java>)、[AxisShapeFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/AxisShapeFamily.java>)、[AttachmentFamily.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/AttachmentFamily.java>)；必要的单元检查留 [ServerProjectionRegistry.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java>)。测试沿用 `VanillaStateDomainTest.java`、[VanillaContentContributorTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributorTest.java>)、[VanillaCoverageTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaCoverageTest.java>) 与 [BuildSettlementTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/server/BuildSettlementTest.java>) 的纯契约部分。

**接口：** 消费同一 ITEM_USE plan、稳定有效目标、ContentRelations、单元 receipt。产出各已验证族的正常放置姿态；无通用 setMetadata 或动作重试。

- [ ] 实机依次手放并捕获：tallgrass 的三个变体、wool 两种颜色、两种木种、log 不同轴、上/下 slab、两个朝向的 stairs、墙上 torch、可施工 rail、门和床。库存不足/非法支撑作为拒绝输入；先确认供料物品与世界 metadata 的映射，不把世界 metadata 直接当物品 damage。
- [ ] 对同批目标旋转/镜像后投影，观察稳定方向/轴/形态；姿态求解由族规则产生确定输入，事件前只读验证支撑/作用域。现有 Ghost 同时显示完整目标，不强写变换后的 metadata。无法正常放置的姿态提前拒绝。
- [ ] 检查树叶持久/衰减、树苗成长、作物成长、红石强度可捕获但不一定可施工；独立执行 task 2 合法域测试，确保支持范围收窄没有偷偷减少编码域。只对已声明运行态作目标政策排除，其余不可操作的明确拒绝。
- [ ] 门/床一个物品一次创建整个双格单元，chargeUnit 一次、hook 一次、partner 不再单独调用；VERIFY 保留逐成员只读诊断，不改成功判据。记录安装次数和实际物品差值。
- [ ] 覆盖 RF3：裁域半组、变换后不闭合、已有一个匹配成员、伙伴格被占用。无正常完整施工/局部修复证明则整组拒绝，已存在成员不被覆盖，选区外不补件。测试取消落在组外迁移点，不能半组之间主动 yield。
- [ ] 验证可靠水/熔岩源仍由现有流体协议消费，流动/下落目标在写前拒绝；液体自然变化只产生 VERIFY 诊断。保留 TE tank/mana/essentia 与世界液体源的区分。
- [ ] 运行 gradlew.bat test --tests '*Vanilla*' --tests '*BuildSettlementTest'，再 gradlew.bat build；关闭临时日志后同场景复测，在对应族/规则注释记录实例、日期、验证范围，提交“完善：原版正常施工姿态与双格单次消费”。

## 任务 6：GT 与 AE 首批机器正常新建证明

**开发模式：** runtime-driven-development。精确 GTNH jar 尚未锁定；上游 commit 是侦察证据，不是兼容验收。此任务不自动宣称全部 GT/AE/Chisel/Botania/TC 支持。

**文件：**
- 新建 `GtnhContentContributor.java`、`GregTechConstructionRule.java`、`AppliedEnergisticsConstructionRule.java`（路径见文件职责）。
- 修改 [MinecraftContributions.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContributions.java>) 的可选装配、[MinecraftRegistryView.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftRegistryView.java>) 的必要可信映射；复用现有 TE 编码服务、成本/transform/CLASSIFY 接口，不再加通用私有 NBT fallback。
- 有可稳定复现的真实输入时扩展 [MinecraftContentRulesTest.java](<D:/Code/MC/Qz-Architect/src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRulesTest.java>)；无需为 mod 初始化模拟一套注册世界。

**接口：** 在同 ContributionRegistry 的有限真实 ID 集合绑定 CAPTURE/RESOLVE/TRANSFORM/RELATIONS/COST/CLASSIFY/CONSTRUCTION。内容 schema 为 qz_architect:gtnh_construction_state@1；内容 type 使用真实方块命名身份，GT machine_type 是从该实例可信机器注册表取得的具名 token，orientation 为已验证具名方向。数字 machine ID/item damage 只在平台映射边界使用，不作为持久注册身份。

- [ ] 取得用户授权实例的精确 GT5U/AE2 jar 版本与 hash，再针对一台 GT LV 单块机器及 AE2 独立方块机器建立手放基准。GT 观察正常 ItemMachines 初始化的型号/朝向；AE 观察正常 ItemBlock 初始化、orientation、当前 profile owner 与 onPlacement。AE cable/multipart 不作为独立方块伪装支持。
- [ ] 在当前 jar 对照侦察的 ItemMachines.placeBlockAt 与 AEBaseItemBlock/onPlacement；记录正常入口与可安全读的类型字段。不猜上游字段名等于安装版本，不调用 createAndLoadEntity/readFromNBT 恢复源机器。
- [ ] 最小贡献者只声明真实验证过的型号/独立方块 ID；GT 的内部机器编号从稳定命名注册映射到物品 damage/NBT，名称不存在/冲突/映射非唯一则 UNSUPPORTED。不以译名或任意序号生成持久 type；精确版本没有稳定命名映射就拒绝该型号，不能降低规格。
- [ ] 捕获型号、方向及已验证配置，完整 source TE 仍经可信安全校验；正常构造栈不含源库存/EU/进度/owner/formed。执行通过任务 4 runner 调用本次实际机器物品，保留该物品自身合法数据。非默认配置若没有已验证正常设置路径，在准备阶段给出明确原因，不静默删掉。
- [ ] 在独立存档中给源机器加入库存/能量或运行进度，投影后与同物品手放基准比较新建默认值；对带合法 NBT 的真实付费机器物品重复一次，观察保留其自身数据而非源机器数据。GT 型号和 AE actor 初始化均需实际命中 hook。
- [ ] 覆盖 RF5：已有同型号、方向/配置匹配的机器含资产时再次 BUILD，应跳过，不清空、不复制、不收第二份材料；正常下一 tick 形成/网络加入不被 VERIFY 重写。AE 源 owner 不同于当前操作者，放置必须表现为后者正常创建语义，权限拒绝不能被代理绕过。
- [ ] 验证旋转/镜像：能正常实现的姿态使用明确转换；不能实现则拒绝，不能 opaque 原值标 SUPPORTED。未装 mod 时 common/dedicated server 不加载其 client/API 类；可选定义按真实注册身份索引，不扫全注册表试写。
- [ ] Chisel 变体、Botania 花型/lens、TC 精华/过滤作为边界输入：没有独立验证声明的 construction 必须 UNSUPPORTED，不能套基座物品、恢复原 TE 或把 mana/essentia 计成 Forge Fluid。保留已有观察/专门 Ghost 可用性，不以拒绝施工抹掉 capture 语义。
- [ ] 运行 gradlew.bat test --tests '*MinecraftContentRulesTest' --tests '*BlueprintPlatformIndependenceTest'，再 gradlew.bat build；停用诊断后复测同机器/权限场景。对应规则源码注释记精确 jar、成功范围与拒绝范围，提交“功能：GTNH 首批机器正常物品施工”。只通过上游阅读或 JVM 测试不可提交为已验收能力。

## 任务 7：交付配置验收与现行契约同步

**开发模式：** runtime-driven-development。集成阶段检查用户实际工作流，复用已有回归，不新增源码字面快照。

**文件：**
- 复核任务 4 已同步的 [AGENTS.md](<D:/Code/MC/Qz-Architect/AGENTS.md>) §高影响安全边界两条施工/NBT规则（准确范围见下方）；修改 [内容贡献者接入.md](<D:/Code/MC/Qz-Architect/docs/使用文档/内容贡献者接入.md>) 的施工声明与真实接入例。
- 契约注释更新到 [PlacementStateResolver.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementStateResolver.java>)、[MinecraftPlacementWorldBridge.java](<D:/Code/MC/Qz-Architect/src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftPlacementWorldBridge.java>)、`construction/MinecraftConstructionPlan.java`、`MinecraftConstructionRunner.java`、`vanilla/VanillaConstructionRule.java`、两个 GTNH 规则，及实际改动的模式/组件接口。
- 客户端仅在完整 content 的新 schema/配置预览不通时修复现有解析入口；不新增 custom renderer 或跨仓 UILib 改动。
- 恢复笔记只记录执行终态与验收缺口，不写新的长期施工流水。

**接口：** 只消费前六任务能力；不增加 wire 错误码/新版本。诊断沿现有有界事件，至少携带内容/schema、单元位置、能力/阶段、原因。

- [ ] 以交付配置串起 capture -> QZBP 写读 -> transform -> Ghost -> material budget -> BUILD -> VERIFY；旧 @0 蓝图给出重新捕获原因，不保留兼容支路。验证空内容、坏 payload、超限/身份不符没有降为空气或免费目标。
- [ ] 在创造/生存/冒险各放普通块、容器和已验证机器：创造仅免收费，构造/配置/权限/事件仍验证；生存/冒险资源只消费一次且遵守模式限制。对不受支持的 owner/部件/配置/绑定请求，观察既有诊断，不虚构成功。
- [ ] 覆盖 RF5：任务 5 液体、任务 6 机器在正常 tick 后可能变化，VERIFY warning 不改账、不重写进度/formed。取消/接管/停机未决责任仍先收敛后终态；MOVE 平移零世界写且 S/B 不变，CLOSING 与取消者最终 B 交付沿既有回归检查。
- [ ] 目标实例有 Angelica 时检查 desktop Ghost 实际模型、方向与重载；默认不支持的 custom 模型维持明确 unsupported 预览，不使用 TESR。另在用户授权 dedicated server 启动中核对 common 类加载；未运行不写已通过。
- [ ] 核对任务 4 对 [AGENTS.md](<D:/Code/MC/Qz-Architect/AGENTS.md>) 的改动仅把“先 setBlock(flags=0) 再恢复 metadata/NBT”替换为“APPLY 执行已声明正常物品/操作路径，FINALIZE 只做已验证正常收尾；不恢复源运行态”；保持原单元首写收费、失败内部返还、保留现场、S/B/MOVE/CLOSING文字。把“创造维持 NBT 克隆”替换为“所有模式不恢复源 TE；创造仅依资源政策免收费，合法构造、权限事件仍校验；容器安全判定使用冻结的保守 OR”。本计划评审时明确确认这两处替代，不扩大修改范围。
- [ ] 接入指南给一个真实原版例和一个已验收 GT/AE 例：同 bundle 的身份/状态/成本/声明、实际执行入口、真实物品消费与错误范围；不展示不可执行的假插件或允许 World 写闭包。历史 spec 保留作历史，只在现行指南引用新规格。
- [ ] 运行 gradlew.bat build；阅读实际测试 XML 中失败/错误/skip 以及完整 diff，核对 blueprint 无平台类型、client边界、价格/失败政策、无旧写兜底。测试 skip 和未授权实机分别列明，不拿没有异常当通过。
- [ ] 在被验证规则源码注释记录精确版本及范围；临时断言/探针关闭后复测关键输入。完整分支独立评审通过并消化发现后，本地提交“文档：同步正常施工契约与适配器接入指南”；提交仅任务文件，不 push/tag/release。

## 规格覆盖与完成边界

| Spec 章节 | 实施与证据 |
| --- | --- |
| 1 目标/范围、2 权威边界 | 任务 1/3/4；同注册主干、真实单元凭据与 owner-thread |
| 3 安全裁决 | 任务 1 OR/冻结；任务 3/4 同目标/需求/执行 |
| 4 @1 状态与变换 | 任务 2 编码域；任务 5 施工域，不相互替代 |
| 5 施工目标 | 任务 3 提炼与拒绝；任务 6 型号/asset/actor 实测 |
| 6 声明与可信执行 | 任务 3 同 COST；任务 4 runner；任务 6 真实 GT/AE |
| 7 材料与 BUILD | 任务 4 receipt/异常/返还；任务 5 双格单次消费 |
| 8 模式/旧规则替代 | 任务 4 模式接线及 AGENTS 同步；任务 7 复核与模式验收 |
| 9 关系/流体/client/版本预留 | 任务 5 双格/源流体；任务 6 mod边界；任务 7 Ghost/server，不新增现代端口 |
| 10 诊断 | 任务 2/3 的准备拒绝；任务 4 效果分类；任务 7 用户诊断 |
| 11 验收等级 | 每任务标明 TDD/运行时；任务 7 完整 build 和交付配置复测 |
| 12 接入/完成边界 | 任务 7 指南、源码注释、分支独立评审 |

这是一条共享接口高度相依的施工纵向链，不拆成可独立实施的多个子项目；任务 1/2 的数据改动可以各自评审，任务 3 后按依赖推进。没有真实 runner 消费、一次正常物品初始化或 GT/AE 目标版本证据时，不把能力令牌或空声明算完成。

最终“完成”要求：计划认可及执行方式已选；代码完整 build；定向行为回归通过；当前 GTNH 实例正常放置/权限/资源及 GT/AE 首批证明通过；交付配置复测、独立评审和源码/指南契约同步。若实例/启动授权缺失，报告“代码检查范围完成，实机验收未完成”，保持实机依赖项未勾选，不改变标准。
