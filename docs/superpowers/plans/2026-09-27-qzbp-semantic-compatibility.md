# QZBP 语义兼容、权威捕获与库存恢复实施计划

> **面向 agent 执行者：** 使用者评审通过后，使用 executing-plans 在当前会话原生执行，按任务逐个实施。步骤用复选框（`- [ ]`）语法跟踪。当前只授权编写计划，尚未授权实施；不派发子代理。

**目标：** 在 Minecraft 1.7.10 端实现语义优先的 QZBP、来源追溯、多人权威捕获与可结算的容器库存恢复，未知内容局部保留、局部跳过。

**架构：** 扩展既有 ContributionRegistry、RuleSnapshot、BlueprintContent、QZBP、捕获作业和投影生命周期。来源解释与迁移先生成不可变目标，再统一驱动变换、匹配、计价和安装；库存用独立交付责任承接副作用与失败。核心只定义值、政策和端口，Minecraft 层翻译注册表、NBT、世界与容器调用。

**技术栈：** Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、GTNH 2.9.0-beta-3；JDK 25、jabel、Java 8 bytecode、JUnit 4、Gradle。

**Spec：** [已认可的语义兼容与内容恢复规格](../specs/2026-09-27-qzbp-semantic-compatibility-design.md)，包括第 9 节库存交付与失败结算。

**状态：** 计划待评审；下列类型、签名与行为为拟实施内容，不能当作现存 API 或已通过测试的功能。起点为 codex/vanilla-adapters 的 5f03349；编写前工作树干净。原版适配器此前的实机与独立评审缺口未因此消除。

## Global Constraints

- [仓库协作约束](../../../AGENTS.md) 保持适用，不修改该文件；已认可规格只对新增库存交付的退款语义作明确细化。
- Minecraft 1.7.10、Forge 10.13.4.1614、MCP stable_12、GTNH 2.9.0-beta-3；不交付其他 MC 运行端或实际跨版本内容映射。
- 依赖方向 Qz-Architect → Qz-UILib；blueprint 核心零 Minecraft、Forge、NBT 活对象依赖；common/server 不触发客户端、LWJGL、GL 或 UILib 初始化。
- 复用现有注册、能力 bundle、规则快照、装配组、分片接收与账本；不建立第二套适配器框架或下载器。
- 本轮不改发布策略：QZBP FORMAT_VERSION = 3，捕获协议 VERSION = 2，放置协议 VERSION = 0；直接修订未发布定义，无旧实验格式兼容读、双版本分派或迁移层。
- 状态、组件及物品数据只有一个执行所有者；原始诊断档案不能覆盖已解释字段；完整 Mod 列表不能证明任意原始 NBT 的数字引用可跨环境复用。
- 未观察状态与空气不同；缺失位置禁止破坏、清理、覆盖。合法未知数据读、复制、浏览、重存不丢失。
- 默认不执行 LOSSY；FAILED 保留 cause，不降为 UNSUPPORTED，也不触发“成功”兜底。缺能力跳过单元，已知装配组整组跳过；材料暂缺继续等待。
- 所有匹配、价格、安装、核对消费同一代有效目标；来源预算独立于当次需求；MOVE 零世界写，不因平移改变 S/B 或预算。
- 世界写在服务端主线程串行，沿 PREFLIGHT → APPLY → FINALIZE → VERIFY → NOTIFY → RELEASE；首副作用前扣足本单元完整需求；失败保现场，不回滚。
- 库存已交付不退款；证实未交付只退一次；效果不明持久保留责任，不自动重写或退款；未决责任收敛前不得终态或释放，取消与 CLOSING 不能绕开。
- 可信解码继续使用 BlueprintDecodePolicy 与 NbtDepthScanner；新增来源、诊断、槽位、凭据受同等限额、无溢出预算和有界生命周期约束。
- 不开启 Mixin、AT、Coremod、ASM；不自动运行 runClient/runServer，不合并、push、tag、release，不未经许可派发子代理。
- 测试只保护真实行为与故障边界，不以源码文本匹配、实现镜像、覆盖率或替身冒充实机证据。代码增量完整 build 成功后才本地提交；纯文档可免 build。

## Review Focus

1. 无 itemTag 的库存目标误吃带名字、附魔或机器数据的物品：必须精确匹配“没有标签”，任务 9 的 exactTagAbsence 用例钉住。
2. 抽走已交付物品的漏斗使槽位随后为空：不能据此退款或重复写入；任务 2、8、11 的 confirmedDeliverySurvivesEmptySlot 和重启用例钉住。
3. 旧连接的迟到能力回包或服务端撤销权限：不能污染新连接、绕过当次授权或退回客户端；任务 7 的 staleConnectionAndPolicy 测试钉住。
4. 双箱合并视图与破坏回调共同复制库存：每半箱只保存自己的槽位，旧内容只入账一次；任务 6、10 的 localChestSlots 与 breakCallbackDoesNotDuplicate 钉住。
5. 相同数字物品 ID 在不同来源注册表指向不同物品：禁止按目标数字解释；任务 4、5 的 nativeReferenceRequiresProof 与未知数据重存测试钉住。

## 文件职责与任务依赖

已有根包为 `src/main/java/club/heiqi/qz_architect/`，以下记作 J；测试根为 `src/test/java/club/heiqi/qz_architect/`，以下记作 T。新文件清单中的 J/T 必须展开成这两个完整路径。文件清单是职责入口，修改构造器时同刀迁移全部编译调用点，不保留只为旧实验协议服务的重载。

| 所有者 | 文件与职责 | 下游 |
| --- | --- | --- |
| 任务 1 | model 下来源清单、捕获问题、显式 UNOBSERVED；cell 保存每格事实 | 3、5、6、9 |
| 任务 2 | inventory 下库存语义；projection 下库存交付事实与合法结算 | 4、5、8、9、10 |
| 任务 3 | adapter 范围筛选、字段所有权、显式迁移，沿原 registry 注册 | 4、6、9 |
| 任务 4 | vanilla 状态族语义；Minecraft 物品翻译与原生残余证明 | 6、9、10 |
| 任务 5 | 唯一 QZBP 定义、索引、轻量读取与限额 | 6、7、8、12 |
| 任务 6 | 同次原生观察、局部缺失、环境冻结、TE 所有权分离 | 7、9、10 |
| 任务 7 | 能力协商、服务端授权、连接与策略失效 | 12 |
| 任务 8 | 投影持久库存责任、材料分配拆分、重启与取消恢复 | 10、11 |
| 任务 9 | 有效目标、完整需求、精确匹配、局部跳过 | 10、11 |
| 任务 10 | 原版容器受控回收和库存交付的平台实现 | 11 |
| 任务 11 | BUILD 编排接通；普通费用与库存分别收敛 | 12 |
| 任务 12 | 用户诊断、贯通验证、当前能力与证据说明 | 交付 |

本规格的存储、捕获和恢复共用来源、完整性、库存与责任模型，不拆成各自锁定一套数据定义的独立计划。按上表顺序实施，每项都有可独立否决的行为交付；任务 11 完成前不得把缺少持久交付能力的容器启用为生存可恢复。

## 通用验证与提交动作

每个任务遵循：先增加文中真实行为用例并确认失败 → 最小生产实现 → 运行该任务筛选测试 → 完整 build → 检查 diff 与 Git 状态 → 仅提交任务文件。测试编译失败只证明新接口缺失；实现后仍须核对行为断言实际执行，不能把 skipped 当通过。

终端操作先写工作站 temp 下自清理 Python 脚本；PowerShell 只执行 `python <脚本路径>`。脚本模板如下，test_filter 与 task_files 分别用对应任务给定值、该任务实际修改的显式路径列表；禁止 git add 全仓。每一步调用一次脚本，禁止把失败测试与提交串成无条件流程。

```python
import atexit
from pathlib import Path

def cleanup(path=Path(__file__)):
    try:
        path.unlink(missing_ok=True)
    except OSError:
        pass

atexit.register(cleanup)
try:
    import os, subprocess, sys
    repo = Path("D:/Code/MC/Qz-Architect/.worktrees/vanilla-adapters")
    # argv 从下列动作中选一个：参数数组，不拼 shell 字符串。
    argv = sys.argv[1:]
    subprocess.run(argv, cwd=repo, env=os.environ.copy(), check=True)
finally:
    cleanup()
```

动作参数：

```text
gradlew.bat test --tests <任务给定的筛选器> --console=plain
gradlew.bat build --console=plain
git diff --check
git diff -- <任务实际修改的显式路径>
git status --short --branch
git add -- <任务实际修改的显式路径>
git diff --cached --check
git diff --cached --name-only
git commit -m <任务给定的中文提交信息>
```

这里的参数槽是执行时的文件集合，不是未定义的生产接口。继续继承系统环境，不更改 JAVA_HOME；只在有新失败、代码变化或未决风险时扩大或重复测试。

---

### 任务 1：来源与捕获完整性成为平台无关事实

**文件：**

- 新建：`J/blueprint/model/EnvironmentManifest.java`、`SourceManifest.java`、`CaptureIssue.java`（后两者同目录）。
- 修改：[BlueprintHeader.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/model/BlueprintHeader.java)、[BlueprintState.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/model/BlueprintState.java)、[BlueprintContent.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/model/BlueprintContent.java)、[CubicCell.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/model/CubicCell.java)。
- 修改：[DenseBlueprintCellSource.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/capture/DenseBlueprintCellSource.java)、[ObservationResult.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/capture/ObservationResult.java)、[TransformedBlueprintMaterializer.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/TransformedBlueprintMaterializer.java)。
- 测试新建：`T/blueprint/model/CaptureFactsTest.java`；扩展现有 cell、capture、transform 行为测试。

**接口：** 消费现有 BlueprintState、ComponentData、SchemaRef；产出：

```java
EnvironmentManifest EnvironmentManifest.known(String mc, String loader, String loaderVersion,
    Map<String, String> modVersions);
EnvironmentManifest EnvironmentManifest.unknown();
Map<String, String> EnvironmentManifest.modVersions();
EnvironmentManifest SourceManifest.environment();
// unknown 是信息缺失，不是一组能匹配任何版本的通配符。
SourceManifest(CaptureOrigin origin, EnvironmentManifest environment, List<AdapterUse> uses);
// CaptureOrigin 是 SourceManifest 的嵌套 enum：INTEGRATED_SERVER、DEDICATED_SERVER、CLIENT、UNKNOWN。
// AdapterUse 是嵌套不可变类：(ContentId adapterId, String contractVersion, List<SchemaRef> schemas)。
CaptureIssue(ContentId part, CaptureIssue.Kind kind, String reason);
// Kind：STATE_MISSING、COMPONENT_MISSING、ADAPTER_UNSUPPORTED、ADAPTER_FAILED。
BlueprintState BlueprintState.unobserved();
boolean BlueprintState.isUnobserved();
BlueprintContent(BlueprintState state, ComponentData[] components, CaptureIssue[] issues);
CaptureIssue[] BlueprintContent.getCaptureIssues();
SourceManifest BlueprintHeader.getSourceManifest();
BlueprintHeader(ContentId id, String name, long sizeX, long sizeY, long sizeZ,
    long originX, long originY, long originZ, SourceManifest source);
CubicCell(BlueprintState[] palette, PaletteIdVolume ids, int[] componentIndices,
    ComponentData[][] components, int[] issueIndices, CaptureIssue[][] issues);
CaptureIssue[] CubicCell.getCaptureIssues(int localIndex);
```

- [ ] **步骤 1：写缺失与空状态行为用例。** 以下断言之外，构造一个有已知状态、失败 TE 和正常邻格的 cell，确认逐格取回后问题与完整事实分别保留；改变输入数组不能改变已构造值。

```java
@Test public void missingObservationIsNotAir() {
    BlueprintState missing = BlueprintState.unobserved();
    assertTrue(missing.isUnobserved());
    assertFalse(missing.isEmpty());
    assertNotEquals(BlueprintState.empty(), missing);
    BlueprintContent value = new BlueprintContent(missing, new ComponentData[0],
        new CaptureIssue[] { new CaptureIssue(ContentId.parse("qz_architect:state"),
            CaptureIssue.Kind.STATE_MISSING, "state read failed") });
    assertEquals(CaptureIssue.Kind.STATE_MISSING, value.getCaptureIssues()[0].kind());
}
```

- [ ] **步骤 2：运行 `*CaptureFactsTest` 并记录具体失败。** 预期新接口缺失或旧模型不能保留缺失事实，不接受环境初始化失败作为目标红灯。
- [ ] **步骤 3：实现明确的 UNOBSERVED 变体与不可变清单。** UNOBSERVED 无伪造注册名、schema、metadata；内容身份访问与 EMPTY 一样不得伪造值。环境原始版本串原样保存，Mod ID 去重并稳定排序，重复 ID 拒绝；允许未知字段的工厂必须显式表明未知。CaptureIssue 的 `kind()`、`part()`、`reason()` 为只读访问器。

```java
// 新状态分支不得复用 isEmpty()；消费者在访问 getType() 前先分类。
switch (state.getKind()) {
    case UNOBSERVED: /* 传递缺失事实，不生成清理意图 */ break;
    case EMPTY:     /* 保持现行显式空气语义 */ break;
    case CONTENT:   /* 按已观察内容处理 */ break;
    default: throw new IllegalStateException("Unknown state kind");
}
```

- [ ] **步骤 4：让每格问题沿 cell、复制、空间变换传播。** cell 增加受限的稀疏 CaptureIssue 表；位置由 cell 索引持有，不在问题中复制绝对坐标。变换映射位置与锚点，保持来源清单不变；缺失状态不能落入清空气分支。捕获端的租约照旧幂等关闭。
- [ ] **步骤 5：运行筛选测试与完整 build。** 迁移所有状态 kind 分支和头构造调用；生产头必须传实际来源，合成测试可显式 UNKNOWN。暂未接线的 codec 必须显式拒绝新的未支持字段，不能静默写丢，任务 5 同刀完成格式。
- [ ] **步骤 6：审阅并提交。** 提交信息：`功能：表达蓝图来源与捕获缺失事实`。

### 任务 2：库存值、字段所有权与交付事实契约

**文件：**

- 新建：`J/blueprint/inventory/InventoryContents.java`、`InventoryComponentCodec.java`。
- 新建：`J/blueprint/projection/InventoryTransfer.java`、`TransferKey.java`、`InventoryAction.java`；`J/blueprint/placement/InventoryEffect.java`（动作回执值，供任务 8、10 共用）。
- 修改：[ComponentData.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/model/ComponentData.java) 的组件契约注释；不让该通用类导入库存平台类型。
- 测试新建：`T/blueprint/inventory/InventoryContentsTest.java`、`T/blueprint/projection/InventoryTransferTest.java`。

**接口：** 消费任务 1 的 BlueprintContent；库存物品自身用同一语义内容模型，但禁止把方块库存当物品根 NBT 隐式展开。产出：

```java
InventoryContents(List<InventoryContents.Slot> slots);
InventoryContents.Slot InventoryContents.Slot.empty(ContentId slot);
InventoryContents.Slot InventoryContents.Slot.present(ContentId slot, BlueprintContent item, long count);
InventoryContents.Slot InventoryContents.Slot.unobserved(ContentId slot);
// Slot 的 kind() = EMPTY/PRESENT/UNOBSERVED；id()、item()、count() 按分支访问。
List<InventoryContents.Slot> InventoryContents.slots();
ComponentData InventoryComponentCodec.encode(InventoryContents value);
InventoryContents InventoryComponentCodec.decode(ComponentData value, BlueprintDecodePolicy policy)
    throws IOException;
TransferKey(long projectionId, UUID runId, long unitId, long actionId);
InventoryAction(TransferKey key, InventoryAction.Direction direction,
    int dimension, int x, int y, int z, ContentId slot, MaterialIdentity identity, long count);
// 不可变动作描述；Direction = DELIVERY/RECLAIM。坐标为目标世界格，槽位是该格本地槽位。
// 来源适配器 ID/契约和冻结代由所属 unit 一同持久保存，重启不能以新规则猜认旧回执。
InventoryTransfer InventoryTransfer.reserved(TransferKey key, long chargedCount);
void InventoryTransfer.beginAttempt();
void InventoryTransfer.confirmDelivered(long count);
void InventoryTransfer.confirmNoEffect(long count);
long InventoryTransfer.takeRefundable();
boolean InventoryTransfer.isResolved();
// confirmDelivered/confirmNoEffect 接受该 key 的累计数：相同值幂等，回退/合计超额拒绝。
// 只记录 DELIVERY 数量责任；任务 8 绑定一个动作的一种精确身份与槽位。
// RECLAIM 由账本独立记录，不能调用 takeRefundable 产生退款。
InventoryEffect(TransferKey key, Map<MaterialIdentity, Long> confirmed,
    Map<MaterialIdentity, Long> provenNoEffect, boolean unknown);
Map<MaterialIdentity, Long> InventoryEffect.confirmed();
Map<MaterialIdentity, Long> InventoryEffect.provenNoEffect();
// 不可变回执，每个 action 一个身份；构造验证非负数量，账本验证计划上限和累计单调性。
```

- [ ] **步骤 1：写库存与结算行为测试。** 重复槽位、非正 PRESENT 数量、数量溢出拒绝；EMPTY 与 UNOBSERVED 不相等。交付测试如下，另验证确认部分交付后其余部分可保持不明或证实无效，不能多报数量。

```java
@Test public void confirmedDeliveryNeverBecomesRefundable() {
    InventoryTransfer transfer = InventoryTransfer.reserved(
        new TransferKey(1L, new UUID(0L, 1L), 2L, 3L), 5L);
    transfer.beginAttempt();
    transfer.confirmDelivered(3L);
    assertFalse(transfer.isResolved());
    assertEquals(0L, transfer.takeRefundable());
    transfer.confirmNoEffect(2L);
    assertEquals(2L, transfer.takeRefundable());
    assertEquals(0L, transfer.takeRefundable());
    assertTrue(transfer.isResolved());
}
```

- [ ] **步骤 2：运行 `*InventoryContentsTest` 与 `*InventoryTransferTest` 确认红灯。** 增加重复回执、回执超额、beginAttempt 后异常以及无世界调用的 RESERVED 取消退款。
- [ ] **步骤 3：实现规范库存值与受限组件编码。** 稳定槽位 ID、显式空槽、物品数量、物品语义与自身组件参与相等；编码含已知字段标签，未知 schema 仅由外层保留，不能在本 codec 中猜读。组件 schema 采用 `qz_architect:inventory` v0，物品自身包不递归计费。
- [ ] **步骤 4：实现守恒的交付责任状态机。** 同一动作由 RESERVED 进入 ATTEMPTED 后，未确认部分变为 UNKNOWN。已交付数只增不减；证实无效的数量仅允许一次返还。不提供“观察到空槽就撤销交付”的接口。

```java
// 每次变更先验证，再提交字段；中间异常不留下部分算术变更。
long accounted = Math.addExact(delivered, Math.addExact(noEffect, unknown));
if (accounted != charged) throw new IllegalStateException("Inventory responsibility mismatch");
// takeRefundable 只领取 noEffect 中尚未领取部分；后续持久账本原子包围领取与 B 入账。
```

- [ ] **步骤 5：通过上述筛选与完整 build。** 此处只交付值与政策，不能宣称已具备崩溃恢复；生产调用由任务 8 持久账本唯一持有。
- [ ] **步骤 6：审阅并提交。** 提交信息：`功能：定义库存语义与交付责任`。

### 任务 3：范围声明、所有权与显式语义迁移

**文件：**

- 新建：`J/blueprint/adapter/AdapterSupport.java`、`ContentMigration.java`、`ContentOwnership.java`。
- 修改：[ContributionDescriptor.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/adapter/ContributionDescriptor.java)、[ContributionRegistry.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/adapter/ContributionRegistry.java)、[RuleSnapshot.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/adapter/RuleSnapshot.java)、[MinecraftContentRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java)。
- 测试新建：`T/blueprint/adapter/AdapterSupportTest.java`、`ContentMigrationTest.java`（同目录）。

**接口：** 消费 EnvironmentManifest、SourceManifest、现有 SchemaRange 与 ConversionResult；产出：

```java
interface ContentMigration {
    ConversionResult<BlueprintContent> migrate(BlueprintContent source, SourceManifest origin,
        EnvironmentManifest target) throws IOException;
}
interface AdapterSupport.VersionMatcher { boolean matches(String rawVersion); }
AdapterSupport.VersionMatcher AdapterSupport.exact(String version);
AdapterSupport.VersionMatcher AdapterSupport.range(String minimum, String maximum,
    Comparator<String> comparator); // 闭区间；比较器由适配器声明，不能假设 SemVer。
boolean AdapterSupport.acceptsSource(EnvironmentManifest source, SchemaRef schema);
boolean AdapterSupport.acceptsTarget(EnvironmentManifest target);
// AdapterSupport 构造参数：来源与目标 EnvironmentMatcher、既有 SchemaRange、String contractVersion。
// EnvironmentMatcher 是嵌套函数接口：boolean matches(EnvironmentManifest environment)。
// ContentOwnership 构造参数：Map<ContentId, Set<String>> executableFields，Set<ContentId> archiveOnly。
// 同一原生字段路径被多个组件认领时拒绝绑定；archiveOnly 组件永不用于执行。
```

- [ ] **步骤 1：写范围、所有权和迁移行为用例。** 不相关 Mod 的版本变化不影响只依赖 minecraft 的声明；声明匹配但注册绑定缺失仍 UNSUPPORTED；两个组件认领同一路径失败；未认领、已拒绝与异常三者不同。

```java
@Test public void rawVersionsNeedNoSemver() {
    assertTrue(AdapterSupport.exact("2.9.0-beta-3").matches("2.9.0-beta-3"));
    assertFalse(AdapterSupport.exact("2.9.0-beta-3").matches("2.9.0-beta-4"));
    assertTrue(AdapterSupport.range("r2", "r9", Comparator.naturalOrder()).matches("r5"));
}
```

- [ ] **步骤 2：运行 `*AdapterSupportTest`、`*ContentMigrationTest` 确认失败。** 用测试贡献者返回准确、有损、不支持、故障四类迁移；源值保持相等，LOSSY 无授权不进入目标，FAILED 的 cause 身份不变。
- [ ] **步骤 3：在既有 descriptor/bundle 中加入声明与迁移能力。** 复用 SchemaRange 与现有选择优先级；版本声明先筛候选，再实际逐内容绑定；同名注册 ID 不自动跨 schema 接受。ContentOwnership 的字段路径是适配器内部声明，不在核心中解析 NBT。

```java
// 接入既有能力选择链：仅 UNCLAIMED 可继续找候选。
switch (migration.kind()) {
    case SUPPORTED: return migration;
    case LOSSY: return migration; // 核心政策决定是否授权，平台不直接执行。
    case UNSUPPORTED: return migration;
    case FAILED: return migration;
    case UNCLAIMED: break;
    default: throw new IllegalStateException("Unknown conversion kind");
}
```

- [ ] **步骤 4：把来源与目标环境放入规则绑定输入与缓存身份。** 旧作业保持原快照；配置/适配器变更生成新代，有界缓存随闭包释放。完整环境用于追溯，兼容键只含声明依赖与契约，禁止全 Mod 表相等门槛。
- [ ] **步骤 5：运行筛选与完整 build，保留 registry 原有冲突、失败不发布测试。** 测试迁移包仅证明入口，不能写成另一个 MC 运行端已适配。
- [ ] **步骤 6：审阅并提交。** 提交信息：`功能：声明适配范围并接入语义迁移`。

### 任务 4：原版状态族与物品改为持久语义

**文件：**

- 修改：[VanillaBlockStateEncoding.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaBlockStateEncoding.java)、[VanillaStateRule.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaStateRule.java)、[MetadataStateFamily.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/MetadataStateFamily.java)（迁移职责后改名 SemanticStateFamily）。
- 修改：[BasicStateFamily.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/BasicStateFamily.java)、[DirectionalFamily.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/DirectionalFamily.java)、[AxisShapeFamily.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/AxisShapeFamily.java)、[AttachmentFamily.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/AttachmentFamily.java)、[RailFamily.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/RailFamily.java)、[PairedStructureFamily.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/PairedStructureFamily.java)。
- 修改：[VanillaContentContributor.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributor.java)、[VanillaContentCatalog.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentCatalog.java)、[MaterialIdentities.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MaterialIdentities.java)。
- 新建：`J/integration/minecraft/MinecraftItemSemantics.java`、`NativeReferenceProof.java`；新建 `J/integration/minecraft/vanilla/VanillaItemSemantics.java`。
- 测试：扩展 [VanillaStateFamiliesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaStateFamiliesTest.java)、[VanillaCoverageTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaCoverageTest.java)；新建 `T/integration/minecraft/MinecraftItemSemanticsTest.java`。

**接口：** VanillaStateRule 增加 `ConversionResult<BlueprintState> capture(ContentId id, int metadata)`；继续保留现有 resolve/transform/relations 签名。MinecraftItemSemantics 暴露：

```java
ConversionResult<BlueprintContent> capture(ItemStack stack, SourceManifest source);
ConversionResult<ItemStack> restore(BlueprintContent item, int count, SourceManifest source,
    NativeReferenceProof proof);
// 构造 MinecraftItemSemantics(RuleSnapshot rules, EnvironmentManifest target)。
// NativeReferenceProof：只由本端绑定取得的字段级证明；不能用“Mod 表一致”工厂伪造。
```

- [ ] **步骤 1：增加持久语义用例。** 已知 stairs 的朝向/上下半、log 轴和品种、door 两半角色、rail 形状、压力板触发态分别用显式预期属性断言；再经过旋转/镜像与恢复验证原生结果。不只做 encode/decode 镜像往返。

```java
@Test public void oakStairsPersistDirectionAndHalf() throws Exception {
    VanillaStateRule rule = new AxisShapeFamily();
    BlueprintState state = rule.capture(ContentId.parse("minecraft:oak_stairs"), 4).value();
    Map<ContentId, StateValue> values = new HashMap<>();
    for (int i = 0; i < state.getPropertyCount(); i++)
        values.put(state.getPropertyKey(i), state.getPropertyValue(i));
    assertEquals(StateValue.direction(StateValue.Direction.EAST),
        values.get(ContentId.parse("qz_architect:facing")));
    assertEquals(StateValue.token("upper"), values.get(ContentId.parse("qz_architect:half")));
}
```

- [ ] **步骤 2：运行 `*VanillaStateFamiliesTest` 与 `*MinecraftItemSemanticsTest`。** 增加非法值、未识别剩余位、损伤物品、染色变体、数字 ID 环境不一致用例；捕获原生数字引用而无证明时保存但拒绝生存执行。
- [ ] **步骤 3：各族实现真正持久语义。** 状态 schema 统一为 `qz_architect:vanilla_block_state` v0，各族限定属性集合；朝向用 Direction、轴/半部/形状/品种用命名值、开关用 boolean、等级/年龄用有域整数。材料变体不是 MC metadata 的别名。位布局只在 1.7.10 capture/resolve 边界；transform 操作语义值。

```java
// 方块族持久化示例；完整属性集合由具体族验证。
return BlueprintState.content(SCHEMA, id,
    new ContentId[] { FACING, HALF },
    new StateValue[] { StateValue.direction(facing), StateValue.token(upper ? "upper" : "lower") });
```

- [ ] **步骤 4：完整迁移目录覆盖，不局限示例方块。** 对现有族逐条原生合法域写语义属性；门、床、活塞头/延伸、tripwire、压力板、探测轨道保留已有拒绝与触发态约束。未解释位放受来源约束的独立残余，已解释位不能仍由完整 metadata 覆盖。旧原版实验 schema 不保留兼容读。
- [ ] **步骤 5：物品身份经注册名和声明语义构造。** 已知 variant/damage 由 VanillaItemSemantics 编解码；根物品 NBT 的 id/Count/Damage 不整包反灌，itemTag 保留自身数据。未知嵌套 NBT 不猜数字字段；能证明的字段显式迁移，无法证明的原始引用保留但不给跨环境执行许可。恢复顺序为绑定 Item → 构造数量/语义 damage → 设置已验证 itemTag。
- [ ] **步骤 6：运行筛选、原版覆盖守卫和完整 build。** 覆盖守卫枚举实际目录身份和 metadata 域；它是遗漏检测，不把穷举相等当独立行为证据；真实注册未引导的 skip 如实保留。
- [ ] **步骤 7：审阅并提交。** 提交信息：`功能：持久化原版方块与物品语义`。

### 任务 5：统一 QZBP 保存来源、缺失事实与未知内容

**文件：**

- 修改：[QzbpBinaryCodec.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/io/QzbpBinaryCodec.java)、[QzbpCodec.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/io/QzbpCodec.java)、[IndexedBlueprint.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/io/IndexedBlueprint.java)、[QzbpCellRanges.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/io/QzbpCellRanges.java)、[BlueprintDecodePolicy.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/io/BlueprintDecodePolicy.java)。
- 修改：[BlueprintLibrary.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/library/BlueprintLibrary.java)、[QzArchitectConfigSchema.java](../../../src/main/java/club/heiqi/qz_architect/integration/QzArchitectConfigSchema.java)、[ServerPlacementConfig.java](../../../src/main/java/club/heiqi/qz_architect/integration/ServerPlacementConfig.java)。
- 新建测试：`T/blueprint/io/QzbpSemanticPreservationTest.java`。

**接口：** 消费任务 1、2 的值；继续提供 `QzbpCodec.write(Blueprint, OutputStream, BlueprintDecodePolicy)`、`Blueprint QzbpCodec.read(InputStream, BlueprintDecodePolicy)`、`BlueprintHeader QzbpCodec.readHeader(InputStream, BlueprintDecodePolicy)`；所有读取路径共用同一份头与 cell 定义，不能漏改流式/索引读取。

- [ ] **步骤 1：添加保存后重读的行为用例。** 新建测试工具 `T/blueprint/io/SemanticBlueprintFixtures.java`，public final 类中提供以下工厂；测试类静态导入它，任务 8 复用同一夹具。位置 0 缺失，位置 1 为已知方块及未知组件，位置 2 为未知 schema。无需 MC 注册表。

```java
public static Blueprint fixture() {
    SourceManifest source = new SourceManifest(SourceManifest.CaptureOrigin.DEDICATED_SERVER,
        EnvironmentManifest.known("1.7.10", "forge", "10.13.4.1614",
            Collections.singletonMap("test", "opaque-version+1")), Collections.emptyList());
    BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:semantic"), "fixture",
        3L, 1L, 1L, 0L, 0L, 0L, source);
    BlueprintState known = BlueprintState.content(
        new SchemaRef(ContentId.parse("qz_architect:vanilla_block_state"), 0),
        ContentId.parse("minecraft:stone"), new ContentId[0], new StateValue[0]);
    BlueprintState unknown = BlueprintState.content(new SchemaRef(ContentId.parse("test:future"), 7),
        ContentId.parse("test:unknown"), new ContentId[] { ContentId.parse("test:mode") },
        new StateValue[] { StateValue.token("future") });
    PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(4096, 4);
    for (int i = 0; i < 4096; i++) ids.append(i < 3 ? i + 1 : 0);
    ComponentData opaque = new ComponentData(ContentId.parse("test:opaque"),
        new SchemaRef(ContentId.parse("test:component"), 8), "test-opaque", new byte[] { 1, 2, 3 });
    CaptureIssue issue = new CaptureIssue(ContentId.parse("test:other"),
        CaptureIssue.Kind.COMPONENT_MISSING, "serializer failed");
    CubicCell cell = new CubicCell(new BlueprintState[] {
        BlueprintState.empty(), BlueprintState.unobserved(), known, unknown }, ids.freeze(),
        new int[] { 1 }, new ComponentData[][] { { opaque } },
        new int[] { 1 }, new CaptureIssue[][] { { issue } });
    return Blueprint.builder(header).append(cell).build();
}
```

```java
@Test public void unknownContentSurvivesReadAndResave() throws Exception {
    Blueprint original = fixture();
    ByteArrayOutputStream first = new ByteArrayOutputStream();
    QzbpCodec.write(original, first, BlueprintDecodePolicy.defaultPolicy());
    Blueprint decoded = QzbpCodec.read(new ByteArrayInputStream(first.toByteArray()),
        BlueprintDecodePolicy.defaultPolicy());
    ByteArrayOutputStream second = new ByteArrayOutputStream();
    QzbpCodec.write(decoded, second, BlueprintDecodePolicy.defaultPolicy());
    Blueprint resaved = QzbpCodec.read(new ByteArrayInputStream(second.toByteArray()),
        BlueprintDecodePolicy.defaultPolicy());
    assertEquals(original, resaved);
    assertEquals(original.getHeader().getSourceManifest(), decoded.getHeader().getSourceManifest());
    assertEquals(original.getCell(0L), decoded.getCell(0L));
}
```

- [ ] **步骤 2：运行 `*QzbpSemanticPreservationTest` 确认失败。** 同一个输入由普通、流式、索引和轻量头读取；另构造未知结构标签、重复 Mod ID、非法 UTF-8、截断、超限问题文本、负/溢出库存数量。合法未知 schema 通过，未知结构标签或伪造长度分类拒绝；测试不能只比输出字节。
- [ ] **步骤 3：修订唯一未发布格式。** 头包含来源清单；状态新增 UNOBSERVED 标签；cell 独立记录问题表，组件仍为有边界的 opaque payload。未知身份/schema 的 payload 原样保留，存储层不调恢复适配器。库存 codec 的已知解析与外层存储解耦。

```java
// 所有新增可变长度读取在分配前计账；复用既有 VarInts 与 policy，禁止先 new 再检查。
long nextBytes;
try { nextBytes = Math.addExact(consumedBytes, payloadBytes); }
catch (ArithmeticException overflow) { throw new MalformedBlueprintException("Payload size overflow"); }
if (payloadBytes < 0L || nextBytes > byteLimit)
    throw new BlueprintTooLargeException("Semantic payload limit exceeded");
consumedBytes = nextBytes;
```

- [ ] **步骤 4：扩展限额与轻量路径。** 新增来源条目数、每格问题数与问题文本累计限额，并纳入 schema/ServerPlacementConfig、policy.semanticSignature() 与会话快照；沿原配置值域策略，不擅自收紧现有默认。来源字符串也计入现有字符串总预算，库存 payload 也计入组件字节预算。轻量头不解析 cell，索引跳过仍校验长度；库复制/重存保留来源与不完整标记。
- [ ] **步骤 5：运行筛选与完整 build。** 此时移除任务 1 对新字段的暂时显式拒写；未发布旧实验字节没有兼容承诺，不自动 bump VERSION，不保存双读分支。
- [ ] **步骤 6：审阅并提交。** 提交信息：`功能：在 QZBP 中保留来源与不完整内容`。

### 任务 6：同次观察、局部失败与库存来源

**文件：**

- 新建：`J/integration/minecraft/MinecraftEnvironmentSnapshot.java`、`MinecraftInventoryCapture.java`。
- 修改：[MinecraftWorldCaptureSource.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftWorldCaptureSource.java)、[MinecraftContentRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRules.java)、[MinecraftTileEntityDataAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftTileEntityDataAdapter.java)、[HostContentContributor.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/HostContentContributor.java)。
- 修改：[VanillaTileEntityRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaTileEntityRules.java)、[ServerBlueprintCaptureManager.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerBlueprintCaptureManager.java)、[ClientBlueprintCaptureController.java](../../../src/main/java/club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java)。
- 扩展测试：[MinecraftWorldCaptureSourceTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftWorldCaptureSourceTest.java)；新建 `T/integration/minecraft/MinecraftInventoryCaptureTest.java`。

**接口：** 消费任务 1、3、4；保持 LocalContentSource.readContent 的返回型，BlueprintContent 已能携带缺失事实。产出：

```java
EnvironmentManifest MinecraftEnvironmentSnapshot.capture();
InventoryContents MinecraftInventoryCapture.capture(IInventory inventory,
    SourceManifest source, boolean authoritative) throws IOException;
// 构造器 MinecraftInventoryCapture(MinecraftItemSemantics items)。
// 与 MinecraftContentRules 同次取得的 TileEntity 传入；不通过坐标再次读世界。
```

- [ ] **步骤 1：为同次观察与局部错误写行为测试。** 在现有 World 替身中记录 getBlock/getBlockMetadata/getTileEntity 次数与调用线程；TE.writeToNBT 在写入一项后抛异常，预期只保留完整方块状态与 COMPONENT_MISSING，半成品 NBT 不进入结果；相邻格仍成功。

```java
@Test public void clientInventoryObservationIsNotKnownEmpty() throws Exception {
    InventoryBasic inventory = new InventoryBasic("capture", false, 1);
    ContributionRegistry registry = new ContributionRegistry();
    registry.freeze();
    MinecraftInventoryCapture capture = new MinecraftInventoryCapture(
        new MinecraftItemSemantics(registry.snapshot(), EnvironmentManifest.unknown()));
    // 无物品规则的合法快照；客户端仍须报告未观察，不能把空视图当权威空气。
    InventoryContents result = capture.capture(inventory,
        new SourceManifest(SourceManifest.CaptureOrigin.CLIENT,
            EnvironmentManifest.unknown(), Collections.emptyList()), false);
    assertEquals(InventoryContents.Slot.Kind.UNOBSERVED, result.slots().get(0).kind());
}
```

- [ ] **步骤 2：运行 `*MinecraftWorldCaptureSourceTest`、`*MinecraftInventoryCaptureTest` 确认失败。** localChestSlots 用两个各自有不同物品的 TileEntityChest 验证各半只保存自身槽位，不使用 InventoryLargeChest；已选适配器 FAILED 的 cause 与诊断仍可见，不能改记原生捕获成功。
- [ ] **步骤 3：在所属逻辑线程冻结环境与规则，再逐格读原生快照。** 环境来自实际端的 Loader 完整已加载 Mod 列表（含原始 version），MC/加载器版本来自运行端；参与编码的 AdapterUse 在冻结代内汇总，分片 manifest 只能包含该会话的 schema/契约，汇总不允许混代。

```java
// 独立临时对象；失败时不发布在途 NBT，不能复用半写缓冲。
NBTTagCompound complete = new NBTTagCompound();
te.writeToNBT(complete);
complete.removeTag("x");
complete.removeTag("y");
complete.removeTag("z");
// 到此仍需执行既有深度、身份与大小校验，随后才编码 ComponentData。
```

- [ ] **步骤 4：拆分语义库存与可执行残余。** 已适配原版 TE 的 Items 字段只归库存组件；移除执行残余中的重复库存路径，配置单独保留。完整原始诊断归档用 archiveOnly 声明，明确不参与执行。通用 IInventory 只能证明可读槽位，未知 TE 的其他字段不授予生存恢复。客户端通用观察不能确认服务端库存，槽位与相关配置注明缺失。
- [ ] **步骤 5：划清局部与作业失败。** 局部 serializer 异常隔离为问题；全局 I/O、边界超限、线程违规、无法隔离的运行故障终止作业。跨 tick 不重读补齐关系成员；区域不是原子快照。只在完整保存、边界校验成功后发布业务“不完整”蓝图。
- [ ] **步骤 6：运行筛选与完整 build，提交。** 提交信息：`功能：捕获库存语义并保留局部缺失`。

### 任务 7：明确能力协商与多人服务端授权

**文件：**

- 新建：`J/blueprint/capture/CaptureRoute.java`、`J/network/CaptureCapabilityProtocol.java`、`CaptureCapabilityNetwork.java`（后者同 network）、`J/client/capture/CaptureConnectionState.java`、`J/integration/RemoteCaptureEvidence.java`。
- 修改：[QzArchitect.java](../../../src/main/java/club/heiqi/qz_architect/QzArchitect.java)、[BlueprintCaptureNetwork.java](../../../src/main/java/club/heiqi/qz_architect/network/BlueprintCaptureNetwork.java)、[BlueprintCaptureProtocol.java](../../../src/main/java/club/heiqi/qz_architect/network/BlueprintCaptureProtocol.java)、[ClientBlueprintCaptureController.java](../../../src/main/java/club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java)、[CaptureReception.java](../../../src/main/java/club/heiqi/qz_architect/client/capture/CaptureReception.java)、[ServerBlueprintCaptureManager.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerBlueprintCaptureManager.java)。
- 修改：[QzArchitectConfigSchema.java](../../../src/main/java/club/heiqi/qz_architect/integration/QzArchitectConfigSchema.java)、[ServerPlacementConfig.java](../../../src/main/java/club/heiqi/qz_architect/integration/ServerPlacementConfig.java)。
- 新建测试：`T/blueprint/capture/CaptureRouteTest.java`、`T/network/CaptureCapabilityProtocolTest.java`；扩展 [CapturePlatformWiringTest.java](../../../src/test/java/club/heiqi/qz_architect/server/CapturePlatformWiringTest.java)。

**接口：** CaptureRoute 是独立于平台的确定性政策：

```java
CaptureRoute.Decision CaptureRoute.decide(CaptureRoute.Evidence evidence, boolean accepted);
// Evidence：COMPATIBLE_ALLOWED、EXPLICIT_ABSENT、EXPLICIT_INCOMPATIBLE、DENIED、UNKNOWN、FAILED。
// Decision：SERVER、CLIENT、PENDING、REJECT。
long CaptureConnectionState.beginConnection();
void CaptureConnectionState.disconnect();
boolean CaptureConnectionState.accept(long connectionEpoch, long policyRevision,
    CaptureRoute.Evidence evidence);
// 网络 capability 响应持 epoch 回显、服务端 policyRevision、捕获契约集合、允许/拒绝原因。
void RemoteCaptureEvidence.observeRegistration(NetworkManager manager, String operation,
    Set<String> channels, Side receivingSide);
void RemoteCaptureEvidence.connected(NetworkManager manager, String connectionType);
// 仅接收 Side.CLIENT 的连接公告；初始完整公告与后续增量必须区分。
```

- [ ] **步骤 1：按规格路由表写政策测试。** 用以下锚点再覆盖允许、明确拒绝、契约不兼容、受理后失败；用同一真实协议 codec 编解码 capability 请求/响应，不止测字符串路由。

```java
@Test public void unknownDoesNotFallBack() {
    assertEquals(CaptureRoute.Decision.PENDING, CaptureRoute.decide(CaptureRoute.Evidence.UNKNOWN, false));
    assertEquals(CaptureRoute.Decision.CLIENT, CaptureRoute.decide(CaptureRoute.Evidence.EXPLICIT_ABSENT, false));
    assertEquals(CaptureRoute.Decision.REJECT, CaptureRoute.decide(CaptureRoute.Evidence.EXPLICIT_ABSENT, true));
}
@Test public void staleConnectionAndPolicy() {
    CaptureConnectionState state = new CaptureConnectionState();
    long first = state.beginConnection();
    state.disconnect();
    long second = state.beginConnection();
    assertFalse(state.accept(first, 2L, CaptureRoute.Evidence.COMPATIBLE_ALLOWED));
    assertTrue(state.accept(second, 4L, CaptureRoute.Evidence.DENIED));
    assertFalse(state.accept(second, 3L, CaptureRoute.Evidence.COMPATIBLE_ALLOWED));
}
```

- [ ] **步骤 2：运行 `*CaptureRouteTest`、`*CaptureCapabilityProtocolTest`、`*CapturePlatformWiringTest` 确认失败。** 增加非 owner 的合法多人玩家、无权限玩家、维度不符、已离线、策略刚撤销及缺片/哈希失败不发布案例。验证初始完整公告缺标记可回退、只有增量公告不推断缺失、服务器列表探测不污染连接、旧 manager 公告不能改变新连接；有标记但业务查询超时保持 UNKNOWN。
- [ ] **步骤 3：沿 UILib NetService 注册独立 capability fetch 端点。** 通用握手仅证明传输层；业务端点返回捕获契约与策略 revision。另在双方初始化时用 Forge newEventDrivenChannel 注册仅作公告的 `QZ|CAP2` 标记，该通道不传业务数据；标记存在只允许发起 UILib 能力查询，不代表授权。RemoteCaptureEvidence 在 FML bus 订阅 CustomPacketRegistrationEvent、ClientConnectedToServerEvent 和断开事件。1.7.10 的 FMLHandshakeServerState.START 发送完整 channelNamesFor(SERVER)，事件携带实际 NetworkManager；保存该 manager 的初始 REGISTER，连接完成时才封存为来源证据。已确认完整公告不含标记或连接类型为 VANILLA，才产生 EXPLICIT_ABSENT；未收到初始完整公告、异常/重连或只见增量公告均为 UNKNOWN。后续 REGISTER/UNREGISTER 是增量，撤销标记使现有能力失效，不重用旧许可。候选连接记录有界并在失败/断开时清除；manager 身份与本地 epoch 一并核验。不要使用 @NetworkCheckHandler 存取路由状态：其契约同时覆盖服务器列表探测，不提供连接身份。

```java
// CaptureRoute.decide 的失败闭合分支；后续 switch 完整覆盖 Evidence。
if (accepted && evidence != CaptureRoute.Evidence.COMPATIBLE_ALLOWED)
    return CaptureRoute.Decision.REJECT;
switch (evidence) {
    case COMPATIBLE_ALLOWED: return CaptureRoute.Decision.SERVER;
    case EXPLICIT_ABSENT:
    case EXPLICIT_INCOMPATIBLE: return CaptureRoute.Decision.CLIENT;
    case UNKNOWN: return CaptureRoute.Decision.PENDING;
    case DENIED:
    case FAILED: return CaptureRoute.Decision.REJECT;
    default: throw new IllegalStateException("Unknown capture evidence");
}
```

- [ ] **步骤 4：替换仅单人房主可用的服务端 scopeFailure。** 配置使用 `capture.multiplayer.enabled` 与 `capture.multiplayer.minimumPermissionLevel`；前者默认 false，后者默认 4，值域 0–4，服主可明确开放普通玩家。单人 owner 保持现行许可；每次服务端受理、首次观察和策略变更检查身份/维度/限额。撤销不静默沿用缓存，旧会话无法维持授权则明确终止。配置只经既有 YAML/schema/服务端快照，命令改配置仍需权限 4。
- [ ] **步骤 5：将环境清单绑定到作业 manifest 与分片接收。** 服务端清单不能被本地清单替换；会话 ID、连接 epoch、规则代、完整性/哈希共验。复用 CaptureReception 与既有分片驱动，不接受客户端数据填补服务端缺失，不对受理后失败自动重试另一来源。策略更改通知与连接断开使协商状态失效。
- [ ] **步骤 6：运行筛选与完整 build。** 尽量用真实网络 codec + 回调分派替身覆盖接线；专用服类加载与真实 Forge 生命周期留实机验证，不声称替身已覆盖端到端网络。
- [ ] **步骤 7：审阅并提交。** 提交信息：`功能：协商并授权多人权威蓝图捕获`。

### 任务 8：库存责任与材料账同次持久化

**文件：**

- 新建：`J/blueprint/projection/InventoryLedger.java`、`J/server/InventorySettlement.java`。
- 修改：[MaterialBuffer.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/projection/MaterialBuffer.java)、[UnitChargeReceipt.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/projection/UnitChargeReceipt.java)、[Projection.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/projection/Projection.java)、[ProjectionCodec.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/projection/ProjectionCodec.java)、[ProjectionStore.java](../../../src/main/java/club/heiqi/qz_architect/server/ProjectionStore.java)、[RefundObservationStore.java](../../../src/main/java/club/heiqi/qz_architect/server/RefundObservationStore.java)。
- 新建测试：`T/server/InventorySettlementTest.java`、`T/server/ProjectionInventoryPersistenceTest.java`；扩展 [ProjectionModelTest.java](../../../src/test/java/club/heiqi/qz_architect/blueprint/projection/ProjectionModelTest.java)。

**接口：** 消费任务 2 的 TransferKey、InventoryTransfer；一个动作只含一个本地槽位的一种精确 MaterialIdentity，多个动作组成 unit 的向量。InventoryLedger 持有交付数量责任、回收事实及实际扣款身份，适配器不能改账。产出：

```java
MaterialBuffer.UnitPayment MaterialBuffer.consumeReservedSplit(long unitId,
    Map<MaterialRequirement, Long> installation,
    Map<TransferKey, Map<MaterialIdentity, Long>> inventory);
// UnitPayment 为 MaterialBuffer 的嵌套不可变类：installation() 返回 UnitChargeReceipt，
// inventory() 返回按动作分配的实际扣款向量（每个动作仅一个身份）。
// UnitPayment 同时携带候选 B 与原投影 revision；prepare 校验并持久发布，不能把已发布 B 再扣一次。
// 一次分配完整需求，再分类，禁止两次抢同一余额。
InventoryLedger Projection.getInventoryLedger();
void ProjectionStore.saveInventoryBarrier(File worldDirectory, Projection projection) throws IOException;
InventorySettlement(File worldDirectory, Projection projection);
void InventorySettlement.prepare(MaterialBuffer.UnitPayment payment,
    List<InventoryAction> actions) throws IOException;
// 验证每个 DELIVERY 描述与 payment 的 key/精确身份/数量完全相符。
void InventorySettlement.beforeAttempt(TransferKey key) throws IOException;
void InventorySettlement.delivered(TransferKey key, long count) throws IOException;
void InventorySettlement.noEffect(TransferKey key, long count) throws IOException;
void InventorySettlement.refundProven() throws IOException;
boolean InventoryLedger.hasUnresolved();
Set<TransferKey> InventoryLedger.keys();
InventoryTransfer InventoryLedger.get(TransferKey key); // 返回防御副本
void InventoryLedger.reserve(TransferKey key, MaterialIdentity identity, long count);
void InventorySettlement.prepareReclaim(InventoryAction action) throws IOException;
void InventorySettlement.acceptReclaim(InventoryEffect effect) throws IOException;
// prepareReclaim 持久保存预先观察的回收计划；beforeAttempt 对两种方向均适用。
// acceptReclaim 以累计确认数的增量入 B，与已入账数同次保存；无效果不入 B，也不退款。
// get 只用于 DELIVERY；RECLAIM 错用该方法必须拒绝。
// reserve 仅由结算器写入；codec 还原先逐字段校验再发布整个账本。
// 同批次状态转换与 B 变化先在候选快照完成，保存成功后才发布新版本；单写者，版本递增。
```

- [ ] **步骤 1：写最小真实文件重启测试。** 测试类声明 `@Rule public TemporaryFolder folder = new TemporaryFolder();`，静态导入任务 5 的 fixture。下面显式构造已有扣款责任与空 B，验证持久责任重启；它不替代真实收费链测试。另由真实 consumeReservedSplit/prepare 驱动足额及不足额用例；补充磁盘写入、force、原子换名故障注入断言世界调用数为 0。

```java
@Test public void unknownSurvivesRestartWithoutRefund() throws Exception {
    ByteArrayOutputStream data = new ByteArrayOutputStream();
    QzbpCodec.write(fixture(), data, BlueprintDecodePolicy.defaultPolicy());
    Projection projection = new Projection(1L, "owner", "Owner", 0, 0, 64, 0,
        OrthogonalTransform.identity(), LayerOrder.DEFAULT, PlacementMode.STRICT, false,
        data.toByteArray(), 0L);
    TransferKey key = new TransferKey(1L, new UUID(0L, 1L), 1L, 1L);
    MaterialIdentity identity = new MaterialIdentity(new BlueprintContent(
        BlueprintState.content(new SchemaRef(ContentId.parse("test:item"), 0),
            ContentId.parse("test:ingot"), new ContentId[0], new StateValue[0]), new ComponentData[0]));
    projection.getInventoryLedger().reserve(key, identity, 5L);
    InventorySettlement settlement = new InventorySettlement(folder.getRoot(), projection);
    settlement.beforeAttempt(key);
    byte[] saved = Files.readAllBytes(ProjectionStore.directoryOf(folder.getRoot())
        .resolve(projection.getId() + ".qzproj"));
    Projection restored = ProjectionCodec.decode(saved);
    assertTrue(restored.getInventoryLedger().hasUnresolved());
    assertEquals(0L, restored.getInventoryLedger().get(key).takeRefundable());
}
```

- [ ] **步骤 2：运行 `*InventorySettlementTest`、`*ProjectionInventoryPersistenceTest` 确认失败。** 覆盖保存 PREPARED 前失败、ATTEMPTED 已保存而尚未调用即崩溃、世界已接收而确认保存失败、退款入账保存前后崩溃、旧回执重复送达、CLOSING 重启。故障注入沿文件存储边界，不为测试新增业务开关。
- [ ] **步骤 3：新增严格库存屏障，不借用 best-effort 普通保存语义。** 当前 ProjectionStore 的普通覆盖退化不能作为库存交付前成功凭证。库存路径写候选完整投影、FileChannel.force(true)、支持时同步目录，再原子替换；不支持必要原子能力则拒绝启用/执行库存副作用，不退化后继续。启动扫描在途临时文件/损坏记录时隔离该投影，不读旧 B 继续建造。世界与文件不是原子事务，ATTEMPTED 是保守未知记录。

```java
// 严格存储路径核心：失败必须向调用者传播，不能返回“尽力成功”。
try (FileChannel channel = FileChannel.open(temporary,
        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
    ByteBuffer buffer = ByteBuffer.wrap(encoded);
    while (buffer.hasRemaining()) channel.write(buffer);
    channel.force(true);
}
Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
```

- [ ] **步骤 4：将 B、交付责任、普通费用凭据的衔接做成一份持久快照。** consumeReservedSplit 仅作用于候选投影的 B，prepare 保存完整扣款及库存 action 的 RESERVED；保存成功前真实投影不发布候选 B，也不取得世界写许可；beforeAttempt 必须保存 ATTEMPTED 后才允许世界调用；delivered/noEffect 与 refundProven 均校验 key、单调数量和 revision。noEffect 才可退款，退款与已退款标记同次保存，已交付部分不会进入普通 UnitChargeReceipt.refundConsumed。保存失败保留责任并阻断该投影新副作用。
- [ ] **步骤 5：落实重启、取消与回收对称责任。** InventoryLedger 持久完整 InventoryAction（包含维度、世界坐标、本地槽位、方向和精确身份数量）、所属 unit 的适配契约、证据阶段及计入 B 标志；`keys()`、`get(TransferKey)` 只读快照，不能让外部领取真实退款。未知动作恢复后不自动重试、重写、返还或从当前空槽推理；只能接受对应适配器的可信动作回执。已结算动作在所属 run 退役后压缩为拒绝旧动作的代际标记，释放世界引用，禁止永久积累全局历史。
- [ ] **步骤 6：运行筛选与完整 build。** 现有 RefundObservationStore 是事后事实输出，不能冒充交付日志；保留其普通费用用途，将库存统计接入已持久事实。确认世界 chunk 保存与投影保存不同步的边界：不承诺任意掉电自动精确恢复，不确定就保留责任。
- [ ] **步骤 7：审阅并提交。** 提交信息：`功能：持久化库存交付与回收责任`。

### 任务 9：唯一有效目标、完整需求与精确库存匹配

**文件：**

- 新建：`J/blueprint/placement/PlacementDemand.java`。
- 修改：[EffectivePlacementTarget.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/placement/EffectivePlacementTarget.java)、[PlacementTargetResolver.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementTargetResolver.java)、[PlacementItemCostResolver.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/PlacementItemCostResolver.java)、[RequiredItemStack.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/RequiredItemStack.java)、[MaterialIdentities.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MaterialIdentities.java)。
- 修改：[SurvivalModeAdapter.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/SurvivalModeAdapter.java)、[VanillaMaterialRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaMaterialRules.java)、[BudgetComputation.java](../../../src/main/java/club/heiqi/qz_architect/server/BudgetComputation.java)。
- 扩展测试：[PlacementItemCostResolverTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/PlacementItemCostResolverTest.java)、[MinecraftContentRulesTest.java](../../../src/test/java/club/heiqi/qz_architect/integration/minecraft/MinecraftContentRulesTest.java)、[BudgetComputationTest.java](../../../src/test/java/club/heiqi/qz_architect/server/BudgetComputationTest.java)。

**接口：** 消费任务 1–6 的内容、来源、迁移与库存；产出 PlacementDemand：

```java
PlacementDemand(Map<MaterialRequirement, Long> installation,
    Map<ContentId, Map<MaterialIdentity, Long>> inventoryBySlot);
Map<MaterialRequirement, Long> PlacementDemand.totalRequirements();
Map<MaterialRequirement, Long> PlacementDemand.installation();
Map<ContentId, Map<MaterialIdentity, Long>> PlacementDemand.inventoryBySlot();
RequiredItemStack RequiredItemStack.exact(Item item, int damage, int count, NBTTagCompound itemTag);
// exact 无 tag 也精确匹配；沿现有 MaterialRequirement.exact，不重建需求匹配引擎。
```

- [ ] **步骤 1：写 exactTagAbsence 行为用例。** 普通方块放置需求保留既有匹配语义，库存需求使用新 exact 工厂，并验证 RequiredItemStack.matches 与 requirement().matches 结果一致。

```java
@Test public void exactTagAbsenceRejectsTaggedItem() {
    Item item = new Item();
    RequiredItemStack required = RequiredItemStack.exact(item, 0, 1, null);
    ItemStack plain = new ItemStack(item, 1, 0);
    ItemStack named = plain.copy();
    NBTTagCompound tag = new NBTTagCompound();
    tag.setString("owner", "special");
    named.setTagCompound(tag);
    assertTrue(required.matches(plain));
    assertFalse(required.matches(named));
}
```

- [ ] **步骤 2：运行 `*PlacementItemCostResolverTest`、`*MinecraftContentRulesTest`、`*BudgetComputationTest` 确认失败。** 覆盖槽位/数量/tag 任一不一致即全量替换；背包物品按完整 identity 收一件，不递归内物；同方块且库存完全匹配不收费；未知机器资源整单元跳过且不安装；不相关合法格继续。
- [ ] **步骤 3：按规范顺序构造一次目标，附着分账需求。** 先完整性、来源解释/迁移，再整体变换和关系闭合，最后模式政策。库存不能在 Survival 中随整个 BLOCK_ENTITY 丢弃，也不能回填未经解释的机器 NBT。Adventure 沿 Survival；Creative 只免材料，能力和完整性仍检查。未知必要字段、资源或残余使本单元不可执行；LOSSY 默认不执行。

```java
// exact 工厂启用 exactIdentity 字段后，matches 的精确分支：
if (exactIdentity) {
    if (stack == null || stack.getItem() != item || stack.getItemDamage() != damage) return false;
    NBTTagCompound actual = stack.getTagCompound();
    return itemTag == null ? actual == null : itemTag.equals(actual);
}
// 非精确需求继续执行既有匹配分支；requirementOf 对 exactIdentity 返回 MaterialRequirement.exact。
```

- [ ] **步骤 4：来源预算与即时需求各守职责。** totalRequirements 对 install 与精确 inventory 合并时 Math.addExact，分配器优先精确库存；总需求供供料/等待使用，分类向量供收费/结算使用。匹配结果只能消除当次安装，不改来源预算；预算固定无玩家生存规则，缓存绑定来源、规则代和环境依赖，MOVE 不重定预算/S/B。任何不可执行目标不能被当成 MaterialPrice.free。
- [ ] **步骤 5：运行筛选与完整 build，提交。** 提交信息：`功能：按完整库存目标匹配与计价`。

### 任务 10：原版容器受控回收与可确认交付

**文件：**

- 新建：`J/blueprint/placement/InventoryTransferPort.java`、`InventoryEffect.java`、`J/integration/minecraft/vanilla/VanillaInventoryTransfer.java`。
- 修改：[VanillaContentContributor.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributor.java)、[VanillaTileEntityRules.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaTileEntityRules.java)、[MinecraftPlacementWorldBridge.java](../../../src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftPlacementWorldBridge.java)。
- 新建测试：`T/integration/minecraft/vanilla/VanillaInventoryTransferTest.java`。

**接口：** 作为既有 registry 的新能力绑定到目标坐标和一代快照，核心不持 World/TileEntity。产出：

```java
interface InventoryTransferPort {
    ConversionResult<Boolean> canReplace(EffectivePlacementTarget target);
    InventoryEffect reclaim(TransferKey key, ContentId slot) throws IOException;
    InventoryEffect deliver(TransferKey key, ContentId slot, BlueprintContent item, long count)
        throws IOException;
    InventoryEffect reconcile(TransferKey key) throws IOException;
}
InventoryEffect(TransferKey key, Map<MaterialIdentity, Long> confirmed,
    Map<MaterialIdentity, Long> provenNoEffect, boolean unknown);
Map<MaterialIdentity, Long> InventoryEffect.confirmed();
Map<MaterialIdentity, Long> InventoryEffect.provenNoEffect();
// 每个 action 只绑定一个本地槽位的一种精确身份；多个槽位或身份分配不同 actionId。
// 同一 identity 可部分确认、部分无效；两者累计之和不得超过 action 的计划数量。
// 回执数量为累计值；confirmed 对 reclaim 是实际移出的资产，对 deliver 是已接受资产。
// 回执只述事实，不改 B；每个回执携带 action key，数量不得超过持久计划。
```

- [ ] **步骤 1：用容器替身验证真实副作用协议。** 测试内 `RecordingInventory` 实现 IInventory，记录 setInventorySlotContents；可在接收后立即把物品转移到另一库存，并可在指定写入后抛异常。测试内 `BreakRecorder` 在模拟 breakBlock 时统计旧槽位掉落；替身仅验证调用顺序/责任，不等同真实 MC 回调。

```java
@Test public void sameIdentityCanBePartiallyDelivered() {
    TransferKey key = new TransferKey(1L, new UUID(0L, 2L), 3L, 4L);
    MaterialIdentity item = new MaterialIdentity(new BlueprintContent(
        BlueprintState.content(new SchemaRef(ContentId.parse("test:item"), 0),
            ContentId.parse("test:ingot"), new ContentId[0], new StateValue[0]), new ComponentData[0]));
    InventoryEffect effect = new InventoryEffect(key, Collections.singletonMap(item, 3L),
        Collections.singletonMap(item, 2L), false);
    InventoryTransfer transfer = InventoryTransfer.reserved(key, 5L);
    transfer.beginAttempt();
    transfer.confirmDelivered(effect.confirmed().get(item));
    transfer.confirmNoEffect(effect.provenNoEffect().get(item));
    assertEquals(2L, transfer.takeRefundable());
    transfer.confirmNoEffect(effect.provenNoEffect().get(item));
    assertEquals(0L, transfer.takeRefundable());
    assertTrue(transfer.isResolved());
}
```

- [ ] **步骤 2：运行 `*VanillaInventoryTransferTest` 确认失败。** 增加 breakCallbackDoesNotDuplicate：旧槽位先受控移交并清除，破坏回调观察为空，方块掉落单独取得且库存仅交给核心一次；增加部分移交异常、超槽位/堆叠上限、TE 更换、markDirty 异常、双箱本地槽位与自动化移走后不撤销交付用例。
- [ ] **步骤 3：按精确原版类/身份注册能力，不把 IInventory 当恢复许可。** 初始覆盖 chest/trapped_chest、dispenser/dropper、hopper 及零剩余燃烧/加工进度的 furnace；有额外资源的 furnace/其他机器生存跳过，端点库存如 EnderChest 不属于方块本地库存。具体覆盖以 VanillaContentCatalog 绑定为准，无法证明交付事实的实现不登记生存恢复能力。

```java
// 只在原版已绑定、主线程、前置责任已保存的 action 中执行。
ItemStack before = inventory.getStackInSlot(slotIndex);
if (before != null) throw new IOException("Delivery target slot is not empty");
inventory.setInventorySlotContents(slotIndex, target.copy());
ItemStack accepted = inventory.getStackInSlot(slotIndex);
boolean exact = ItemStack.areItemStacksEqual(target, accepted);
// exact 是本次同步写入的即时证据；之后 markDirty/notify 失败不撤销该事实。
// set 或读取抛异常时由外层返回 UNKNOWN，不能用稍后空槽补判未交付。
```

- [ ] **步骤 4：受控回收不依赖散落实体。** 首副作用前检查旧内容能力；以本次同步移交的物品构造 confirmed 回执。完整库存先移交清空，原版破坏回调不再释放同一物品；方块 getDrops 只负责其可证明的方块掉落，不能冒充全部 TE 回收。异常可能影响过的槽位留 UNKNOWN，不再写回旧物品，不回滚；世界中不可归属实体不入账。
- [ ] **步骤 5：运行筛选与完整 build。** 注册范围、槽位合法域、残余资源拒绝理由与即时证据边界附着在适配代码注释。真实 breakBlock、邻居更新与专用服类加载列为待实机，不临时改 runClient/runServer。
- [ ] **步骤 6：审阅并提交。** 提交信息：`功能：受控移交原版容器库存`。

### 任务 11：BUILD 生命周期接通分账与责任收敛

**文件：**

- 修改：[ServerProjectionRegistry.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java) 的 chargeUnit、PendingUnit、advanceRemoval、acceptEffect、captureRefundDecision、rememberRefund 与终结/恢复入口。
- 修改：[ProjectionState.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/projection/ProjectionState.java)、[ProjectionCodec.java](../../../src/main/java/club/heiqi/qz_architect/blueprint/projection/ProjectionCodec.java)、`J/server/InventorySettlement.java`（任务 8 新建）。
- 扩展测试：[PlacementJobTest.java](../../../src/test/java/club/heiqi/qz_architect/server/PlacementJobTest.java)，直接复用其私有世界、player、job、drive 夹具；不额外复制一套夹具。

**接口：** 消费 PlacementDemand、consumeReservedSplit、InventoryTransferPort 和 InventorySettlement。新增私有 `void PendingUnit.refundOrdinaryInstallation(UnitChargeReceipt receipt)` 封装既有 captureRefundDecision/rememberRefund 普通退款路径，不接收库存扣款。运行时 Unit 持一次性有效目标和动作列表；新增 ProjectionState.SETTLING 表示仍欠库存事实判断，线上与持久枚举用显式编码，不能依赖 ordinal；CLOSING 保留原最终材料交付职责。

- [ ] **步骤 1：在现有 PlacementJobTest 内加入库存场景。** 使用其 world/server/player/forcedProjection/job/drive 构造真实 BuildJob；通过真实 MaterialBuffer.deposit 准备足额或不足额 B，通过 InventorySettlement 接入 TemporaryFolder；只用世界与存储故障替身控制副作用，不替换收费/生命周期政策。测试类增加 `@Rule public TemporaryFolder inventoryWorldFolder = new TemporaryFolder();`。以下用例给投影预置已尝试且未知的责任，验证实际执行器拒绝写世界及终态；新回执与重启矩阵接着扩展。

```java
@Test public void inventoryResponsibilityBlocksTerminalState() throws Exception {
    ShellWorld world = world(0, inventoryWorldFolder.getRoot());
    ShellPlayer player = player(server("tester"), world, "tester", 0);
    ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
    Projection projection = forcedProjection();
    TransferKey key = new TransferKey(projection.getId(), new UUID(0L, 3L), 2L, 1L);
    MaterialIdentity item = new MaterialIdentity(new BlueprintContent(
        BlueprintState.content(new SchemaRef(ContentId.parse("test:item"), 0),
            ContentId.parse("test:ingot"), new ContentId[0], new StateValue[0]), new ComponentData[0]));
    projection.getInventoryLedger().reserve(key, item, 4L);
    new InventorySettlement(inventoryWorldFolder.getRoot(), projection).beforeAttempt(key);
    // 已持久 ATTEMPTED 不能在新 BUILD 中自动重试或判成无效果。
    BuildJob job = job(player, world, projection, new FakeCursor(1, 1, 1, true),
        content -> new ResolvedBlockState(SHELL_BLOCK, 0), new RecordingModeAdapter());
    try {
        drive(job, 64);
        assertEquals(ProjectionState.SETTLING, projection.getState());
        assertTrue(projection.getInventoryLedger().hasUnresolved());
        assertTrue(world.blocks.isEmpty());
    } finally { job.releaseResources(); }
}
```

- [ ] **步骤 2：运行 `*PlacementJobTest` 确认失败。** 必测执行器行为：材料不足时拆除调用为 0；回收能力不支持整组跳过；普通方块成功后下一组失败不退前组；库存已交付后 FINALIZE 失败只退普通费用；confirmedDeliverySurvivesEmptySlot；未知时取消/接管/重启仍 SETTLING；回收入账一次；完全匹配零写零费；UNOBSERVED 零清理。
- [ ] **步骤 3：按现有阶段接入动作屏障。** PREFLIGHT 冻结目标并为各本地槽位生成 InventoryAction，APPLY 首副作用前再次验证权限、当前世界、能力与完整需求并一次扣足；不能先拆旧箱为自己筹款。普通安装 receipt 与库存 action 同一 unit 可追溯，费用各自结算。每次 reclaim/deliver 前持久 beforeAttempt；回执匹配 key 后更新责任与 B。

```java
// 拟加入 PendingUnit 的结算分支；ordinary 是普通安装 UnitChargeReceipt。
if (hardFailure) {
    refundOrdinaryInstallation(ordinary); // 封装既有 captureRefundDecision/rememberRefund 路径。
    inventorySettlement.refundProven();
}
if (projection.getInventoryLedger().hasUnresolved()) {
    projection.setState(ProjectionState.SETTLING);
    return; // 不发布终态，不释放该投影的持久责任。
}
// 收敛后回到既有 FINALIZE/VERIFY/NOTIFY/RELEASE 或 CLOSING，按原操作结果继续。
```

- [ ] **步骤 4：区分工作租约释放与责任存档保留。** SETTLING 停止新世界写，释放不再需要的 World/观察租约/工作队列但保存足以重建责任的标识和事实；不无限占用主线程/全服写槽。核心对 reconcile 只接受新可信回执，既无新事实又无外部事件时不忙轮询；不能把等待当 COMPLETE_WITH_SKIPS。其他投影按现有轮转继续。
- [ ] **步骤 5：保持组、取消与普通材料既有语义。** 已知组中任一必要成员不支持则整组零安装需求；不猜未知闭包，双箱不新增事务组。写入/半组硬失败普通费沿既有退款；库存只返证实无效部分。重启遇责任先恢复 SETTLING，不把 BUILDING 直接归一到 MARKED 重跑；CLOSING 等责任收敛后才交最终材料与删档。MOVE 不触发该流程。
- [ ] **步骤 6：运行筛选与完整 build。** 审核持久 key 是否贯穿成功、拒绝、异常、取消、丢玩家连接和重启分支，避免在 finally 里无条件释放未决责任。
- [ ] **步骤 7：审阅并提交。** 提交信息：`功能：在建造生命周期中收敛库存责任`。

### 任务 12：用户诊断、贯通验收与能力边界

**文件：**

- 修改：[BuildProgressText.java](../../../src/main/java/club/heiqi/qz_architect/client/BuildProgressText.java)、[BuildProgressHud.java](../../../src/main/java/club/heiqi/qz_architect/client/BuildProgressHud.java)、[ProjectionProgressState.java](../../../src/main/java/club/heiqi/qz_architect/client/ProjectionProgressState.java)、[BlueprintCaptureProtocol.java](../../../src/main/java/club/heiqi/qz_architect/network/BlueprintCaptureProtocol.java)、[ServerProjectionRegistry.java](../../../src/main/java/club/heiqi/qz_architect/server/ServerProjectionRegistry.java)。
- 新建：`J/blueprint/execution/ContentDiagnostic.java`。
- 测试：扩展 [ProjectionProgressStateTest.java](../../../src/test/java/club/heiqi/qz_architect/client/ProjectionProgressStateTest.java)、[CapturePlatformWiringTest.java](../../../src/test/java/club/heiqi/qz_architect/server/CapturePlatformWiringTest.java)、`T/server/InventoryPlacementJobTest.java`（任务 11 新建）。
- 文档：更新本计划的执行勾选与验证记录；新建 `docs/compatibility/qzbp-content-adapters.md`，供适配器接入者说明来源范围、字段所有权、证据与能力边界。实现意图仍写最近代码注释，不复制施工过程。

**接口：** ContentDiagnostic 提供 `Kind kind()`、`String reason()`、`long unitId()`、`ContentId subject()` 只读访问器；不可变构造参数为 `Kind kind, long unitId, ContentId subject, String reason`；Kind 为 SOURCE、INCOMPLETE、UNSUPPORTED、LOSSY、FAILED、SETTLEMENT_PENDING。事件来源是既有作业事件/结果，投影进度快照新增受限分组计数及有限样本，不另扫世界；Throwable 只服务端日志保留，网络消息不传堆栈/任意巨大文本。

- [ ] **步骤 1：补贯通行为用例。** 同一夹具经实际 QZBP codec 保存再读，来源为服务端、包含已知有库存容器、未知机器和缺失位置；运行真实预算/目标/执行器，验证已知容器按完整价安装，未知组跳过、缺失格无写入、来源预算保持、诊断分类与作业结果一致。增加纯客户端不完整库存蓝图不能被宣传为权威空箱的用例。

```java
@Test public void diagnosticKeepsFailureSeparateFromUnsupported() {
    ContentDiagnostic failed = new ContentDiagnostic(ContentDiagnostic.Kind.FAILED,
        1L, ContentId.parse("test:machine"), "serializer failed");
    ContentDiagnostic unsupported = new ContentDiagnostic(ContentDiagnostic.Kind.UNSUPPORTED,
        2L, ContentId.parse("test:machine"), "resource interpretation unavailable");
    assertNotEquals(failed.kind(), unsupported.kind());
    assertEquals("serializer failed", failed.reason());
}
```

- [ ] **步骤 2：运行 `*ProjectionProgressStateTest`、`*CapturePlatformWiringTest`、`*InventoryPlacementJobTest` 确认新增断言实际执行。** 覆盖迟到事件、跨 run 事件、重复事件、诊断样本限额、SETTLING 时不能显示“全部完成”。纯值测试仅作为锚点，不能替代贯通行为。
- [ ] **步骤 3：从作业事件生成用户可理解诊断。** 展示实际来源、捕获不完整数量、不能恢复/有损的理由、已跳过组及仍待结算责任；技术契约 ID 留在详细诊断，不放在用户必须选择的流程中。捕获/执行原始源文件保持不变。

```java
// 进度聚合只接受当前 run 且序号单调增加的事件。
if (!eventRun.equals(activeRun) || eventSequence <= lastSequence) return;
lastSequence = eventSequence;
// 计数用 addExact；样本超过快照上限只增加计数，不保留更多字符串/世界引用。
if (ledger.hasUnresolved()) status = ProjectionState.SETTLING;
```

- [ ] **步骤 4：执行完整 build 并检查测试汇总。** 明确列出 fail/error/skipped 与原因；验证核心无平台依赖、common/server 无客户端初始化、所有未知保留/局部失败/结算用例实际运行。原版真实注册、专用服握手、破坏回调、漏斗自动化与任意崩溃时序需要实机证据，未经授权不启动游戏。
- [ ] **步骤 5：更新接入说明与验证状态，审阅并提交。** 说明当前只交付 1.7.10 端；声明/测试迁移不代表实际跨 MC 运行端已实现；当前平台上无法证明交付或持久屏障的容器保持生存能力未启用。提交信息：`功能：呈现语义捕获与库存恢复诊断`。

## 规格覆盖与交付验收

| 规格要求 | 任务及关键证据 |
| --- | --- |
| §1–3 能力分离、核心边界、来源与完整性 | 1、2、3；UNOBSERVED 与空气区分、不可变数据、旧作业闭包 |
| §4 持久语义、局部 opaque、物品原生引用 | 3、4、5；明确属性断言、所有权冲突、数字引用拒绝、未知重存 |
| §5 全环境追溯、范围声明与失效 | 1、3、6；原始版本字符串、无关 Mod 不阻断、实际绑定失败 |
| §6 权威路由、局部观察、传输完整 | 6、7；多人许可、拒绝不降级、旧连接失效、TE 半写隔离、缺片不发布 |
| §7 转换链、关系闭合、有损默认拒绝 | 3、4、9、11；迁移分类、空间只变换一次、整组跳过 |
| §8 库存价格、精确替换、受控回收 | 2、6、9、10、11；精确无标签、双箱局部槽位、完整预付、无双掉落 |
| §9 独立交付、失败、取消、重启 | 2、8、10、11；先持久后副作用、已交付不退、UNKNOWN 不自动重写、责任阻止终态 |
| §10 存储与执行分离、可信边界 | 1、5、6、9；合法未知保留、未知结构拒绝、长度/深度/身份/数量检查 |
| §11–12 诊断与验收 | 12 与每任务行为测试；不另扫世界、不借替身声称实机 |
| §13 计划后再实施 | 本计划评审后才原生执行；未获许可不派子代理 |

**计划自审记录：** 编写者自行核对规格覆盖、任务依赖、真实文件入口和关键现存 API；新增接口在所属任务声明，完整 build 是各代码增量提交的门槛。计划阶段只改文档，不将任何实施复选框标成已完成。独立评审与实机均未执行。

**实施完成时必须满足：** 上表每项有行为证据，代码完整 build 通过；未决责任不能伪造成完成结果；未知源记录仍可保存；所有实际未运行的平台验证如实登记。若某容器的可靠交付能力未实现，该项不能标为库存恢复已完成。

**评审交接：** 请使用者审阅任务顺序、能力边界与第 8/11 项结算衔接。评审通过后沿用当前会话原生执行；不重新要求选择执行模式，不自动派发子代理，不自动合并或发布。
