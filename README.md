# Qz-Architect

独立 Java 核心，承载蓝图语义解释、流式捕获与施工调度、实例与材料合同，以及通用二进制／PNG 存储。核心使用 MIT 许可，生产制品为 Java8 bytecode，构建使用 JDK25 与原有 Gradle Wrapper。

Minecraft 1.7.10／Forge 宿主与客户端位于 [Qz-Architect-Minecraft](../Qz-Architect-Minecraft/)，GTNH 内容扩展位于 [Qz-Architect-GTNH](../Qz-Architect-GTNH/)。核心的生产 classpath 仅需 Java 标准库。

## 构建与消费

版本由显式 `-ParchitectVersion=<版本>` 指定，缺省取当前 Git 提交的 12 位短哈希。开发中改变制品内容时使用新的显式版本；完成提交后可使用对应提交版本。

```text
./gradlew build
./gradlew publishWorkspace -ParchitectVersion=<版本> -ParchitectPublicationRepository=<Maven URI>
```

发布坐标为 `asia.quanhuzeyu.architect:core:<版本>`，包含生产 Jar、sources Jar 与 POM；缺省发布目录为 `build/maven`。Gradle 消费方添加相同 Maven URI，并声明：

```kotlin
implementation("asia.quanhuzeyu.architect:core:<版本>")
```

## 语义扩展

纯语义 Jar 实现 [ContentSemanticsProvider](src/main/java/club/heiqi/qz_architect/core/content/ContentSemanticsProvider.java)，在 `META-INF/services/club.heiqi.qz_architect.core.content.ContentSemanticsProvider` 列出实现全名。`install()` 使用 [ContentSemantics](src/main/java/club/heiqi/qz_architect/core/content/ContentSemantics.java) 的 `register/registerInput` 注册精确身份、提供者与显式替换关系；语义扩展只依赖核心，内容 Mod 的存在性由宿主能力边界判断。

首次 `snapshot()/currentRevision()` 自动发现上下文 ClassLoader 中的扩展，也可在首次快照前显式调用 `installProviders(ClassLoader)`。同一提供者类型只安装一次；装配期间先收集贡献，再按职责、精确身份与 `replaces` 前驱解析替换链，发现顺序不决定注册次序。装配过程不请求语义快照；缺失前驱、替换环及并行冲突携带提供者上下文上抛，失败禁止产生部分快照。现有快照持续消费自身的注册版本。

通用方向与姿态使用 [SpatialState](src/main/java/club/heiqi/qz_architect/core/space/SpatialState.java)。库存施工使用 [InventoryConstruction](src/main/java/club/heiqi/qz_architect/core/construction/InventoryConstruction.java) 的 `qz:construction_inventory`；外来库存附件由适配器通过 `registerInput` 映射，值树中的 `inventory` 表达库存，施工准备按实际主体补充 `owner`。通用库存材料解算见 [InventoryMaterialDemand](src/main/java/club/heiqi/qz_architect/core/material/InventoryMaterialDemand.java)。宿主自行声明现场 `replaceable` 和来源语义缺口。

正式记录身份、字段、PNG 格式和存储布局沿用已有数据。源码入口见[维护入口](docs/README.md)，跨仓合同见[独立适配规格](docs/superpowers/specs/2026-11-04-independent-adapters-design.md)。
