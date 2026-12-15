# Qz-Architect

独立 Java 核心，承载蓝图语义解释、流式捕获与施工调度、实例与材料合同，以及通用二进制／PNG 存储。核心使用 MIT 许可，生产制品为 Java8 bytecode，构建使用 JDK25 与原有 Gradle Wrapper。

Minecraft 1.7.10／Forge 宿主与客户端位于 [Qz-Architect-Minecraft](../Qz-Architect-Minecraft/)，GTNH 内容扩展位于 [Qz-Architect-GTNH](../Qz-Architect-GTNH/)。核心的生产 classpath 仅需 Java 标准库。

## 构建与消费

自身版本统一由 Git 派生：精确数字 tag 使用 tag 名，后续提交带距离与哈希，dirty 构建附内容指纹；无数字 tag 使用 `0.0.0-dev-g<sha>`。`versionInfo` 显示实际值，`architectVersion` 与环境版本覆盖已废除。正式发布先执行 `verifyReleaseVersion -PreleaseTag=<tag>`，要求 clean、精确 annotated 数字 tag。上游依赖版本由各消费仓独立声明。

```text
./gradlew build
./gradlew versionInfo
./gradlew publishWorkspace -ParchitectPublicationRepository=<Maven URI>
```

发布坐标为 `asia.quanhuzeyu.architect:core:<版本>`，包含生产 Jar、sources Jar 与 POM；缺省发布目录为 `build/maven`。Gradle 消费方添加相同 Maven URI，并声明：

```kotlin
implementation("asia.quanhuzeyu.architect:core:<版本>")
```

## 几何节点

`core.model` 仅依赖独立核心。`ModelGraph` 保存端口、连线、图库内容身份、嵌套子图和公开参数，`ModelGroups` 负责按单一出口封装与展开。`ModelCompiler` 对一次输出按需编译，复用输入没有变化的节点；把局部路径、相对对角和可选地表快照与图分开传入。

`Geometry.at` 按范围反查格位，空结果保留现场。字段在消费它的点或格位上读取局部坐标和序号；实例共享来源。`ModelCurve` 将现场控制点解释为折线、平滑曲线或三点圆弧，预览和路面使用同一份落格路径。沿线采样在落格前量弧长，闭合时按周期整圈等分，不重复终点；水平切向用于实例四向转动。

`ModelBlueprint` 逐页发布可投影的成品。传入 `ModelRecipe` 时，卡片把节点图、相对路径、对角、地表快照与材料语义保存在正文后的 `qzMd` 附属块。`BlueprintKind` 按卡头区分常规蓝图与建模产物，旧建模卡没有源图。`ModelRecipe.open` 核对完整身份，按需读取源图，改名、封面更新不改正文身份。

引用的其他蓝图按内容身份解析，成品投影不依赖原素材。`ModelFiles` 和 `ModelArchive` 管理可独立复用的模型及其可选内嵌依赖；读取任务结束时关闭。

## 语义扩展

纯语义 Jar 实现 [ContentSemanticsProvider](src/main/java/club/heiqi/qz_architect/core/content/ContentSemanticsProvider.java)，在 `META-INF/services/club.heiqi.qz_architect.core.content.ContentSemanticsProvider` 列出实现全名。`install()` 使用 [ContentSemantics](src/main/java/club/heiqi/qz_architect/core/content/ContentSemantics.java) 的 `register/registerInput` 注册精确身份、提供者与显式替换关系；语义扩展只依赖核心，内容 Mod 的存在性由宿主能力边界判断。

首次 `snapshot()/currentRevision()` 自动发现上下文 ClassLoader 中的扩展，也可在首次快照前显式调用 `installProviders(ClassLoader)`。同一提供者类型只安装一次；装配期间先收集贡献，再按职责、精确身份与 `replaces` 前驱解析替换链，发现顺序不决定注册次序。装配过程不请求语义快照；缺失前驱、替换环及并行冲突携带提供者上下文上抛，失败禁止产生部分快照。现有快照持续消费自身的注册版本。

精确快照保留完整局部基。投影宿主统一使用 `snapshot().forPlacement()`：先做精确变换，再由内容能力的 `fitOrientation` 仅替换无法表达的姿态分量。返回 `null` 保留原结果或缺口。`partialOrientation` 只说明姿态取舍，格位和关系仍按实例变换；重新调整时从局部原值计算。

通用方向与姿态使用 [SpatialState](src/main/java/club/heiqi/qz_architect/core/space/SpatialState.java)。库存施工使用 [InventoryConstruction](src/main/java/club/heiqi/qz_architect/core/construction/InventoryConstruction.java) 的 `qz:construction_inventory`；外来库存附件由适配器通过 `registerInput` 映射，值树中的 `inventory` 表达库存，施工准备按实际主体补充 `owner`。通用库存材料解算见 [InventoryMaterialDemand](src/main/java/club/heiqi/qz_architect/core/material/InventoryMaterialDemand.java)。宿主自行声明现场 `replaceable` 和来源语义缺口。

## 跨仓合同

| 仓库 | 职责与依赖 |
| --- | --- |
| Qz-Architect | 纯 Java 核心，独立 Maven 制品，仅依赖 Java 标准库 |
| [Qz-Architect-Minecraft](../Qz-Architect-Minecraft/) | Minecraft 1.7.10／Forge 宿主、原版内容、客户端与 UILib 工作台，主 Mod 身份 `qz_architect`，依赖核心 |
| [Qz-Architect-GTNH](../Qz-Architect-GTNH/) | GTNH 2.9.0 内容适配，Mod 身份 `qz_architect_gtnh`，依赖核心与 Minecraft 公开宿主接口 |

各仓独立 Git 与构建，经明确版本的 Maven 制品消费上游；核心和宿主保持上述单向依赖，UILib 版本由宿主选择。自有代码统一 MIT，保留第三方许可；生产制品为 Java8 bytecode，桌面入口使用 Java21。

ContentRegistry 保留职责、精确身份、provider／replaces、revision 与不可变快照。纯语义扩展独立于目标 Mod 的安装状态；宿主扩展由 Minecraft 生命周期发现，分别向捕获、宿主编码、材料、施工与外观入口贡献能力。第三方检测、版本约束及反射归 GTNH，客户端能力只在客户端阶段加载。宿主统一消费扩展结果，复用既有安装回执、批量更新、外观网格与 UILib 能力；注册冲突和非预期初始化错误携带提供者上下文上抛，目标缺席与能力不足沿所属职责反馈。

保留现有公开类型中无需更名的包名、主 Mod 身份、蓝图记录身份与字段、合同字符串、PNG 格式和存档布局。适配器负责内容身份、宿主数值编码与具体安装规则；各内容族按实际支持能力反馈覆盖范围。

按核心 → Minecraft → GTNH 顺序构建。核对核心制品依赖、纯语义在缺少 Minecraft 与目标 Mod 时的装载，以及宿主独立完成原版装配；实机结论对应当前制品和游戏组合。

## 维护入口

核心语义独立于宿主；预览、材料与施工共享目标解释；流式工作集保持有界，宿主操作遵守所属线程。

| 职责 | 源码入口 |
| --- | --- |
| 正式语义与扩展 | [ContentSemantics](src/main/java/club/heiqi/qz_architect/core/content/ContentSemantics.java)、[ContentSemanticsProvider](src/main/java/club/heiqi/qz_architect/core/content/ContentSemanticsProvider.java)、[ContentRegistry](src/main/java/club/heiqi/qz_architect/core/content/ContentRegistry.java) |
| 方向与姿态 | [SpatialState](src/main/java/club/heiqi/qz_architect/core/space/SpatialState.java)、[SpatialTransform](src/main/java/club/heiqi/qz_architect/core/space/SpatialTransform.java) |
| 材料与库存 | [MaterialDemandResolver](src/main/java/club/heiqi/qz_architect/core/material/MaterialDemandResolver.java)、[InventoryMaterialDemand](src/main/java/club/heiqi/qz_architect/core/material/InventoryMaterialDemand.java)、[InventoryConstruction](src/main/java/club/heiqi/qz_architect/core/construction/InventoryConstruction.java) |
| 静态／动态施工与进度 | [ConstructionCapability](src/main/java/club/heiqi/qz_architect/core/construction/ConstructionCapability.java)、[ConstructionExecution](src/main/java/club/heiqi/qz_architect/core/construction/ConstructionExecution.java)、[CompletionPages](src/main/java/club/heiqi/qz_architect/storage/construction/CompletionPages.java) |
| 二进制与 PNG 流式存储 | [BodyReader](src/main/java/club/heiqi/qz_architect/storage/binary/BodyReader.java)、[BodyWriter](src/main/java/club/heiqi/qz_architect/storage/binary/BodyWriter.java)、[PngCardReader](src/main/java/club/heiqi/qz_architect/storage/png/PngCardReader.java) |

协作边界见 [AGENTS.md](AGENTS.md)。
