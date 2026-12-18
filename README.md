# Qz Architect Core

用于读写蓝图、生成几何模型和计算施工材料的 Java 库。它能在没有 Minecraft 的环境里处理蓝图；访问世界、绘制投影和放置方块由游戏模组负责。

**想在游戏里用？** 按 [建筑师主模组安装说明](https://github.com/QuanhuZeYu/Qz-Architect-Minecraft#安装) 下载 `qz_architect`。主模组已内置本库，玩家不需要单独下载 Core。

## 从哪里开始

| 任务 | 入口 |
| --- | --- |
| 从 PNG 卡片读取蓝图或写入带预览图的成品 | [PngCardReader](src/main/java/club/heiqi/qz_architect/storage/png/PngCardReader.java) · [PngCardWriter](src/main/java/club/heiqi/qz_architect/storage/png/PngCardWriter.java) |
| 处理旋转、镜像和材料需求 | [SpatialTransform](src/main/java/club/heiqi/qz_architect/core/space/SpatialTransform.java) · [MaterialDemandResolver](src/main/java/club/heiqi/qz_architect/core/material/MaterialDemandResolver.java) |
| 用节点图生成蓝图 | [ModelGraph](src/main/java/club/heiqi/qz_architect/core/model/ModelGraph.java) → [ModelCompiler](src/main/java/club/heiqi/qz_architect/core/model/ModelCompiler.java) → [ModelBlueprint](src/main/java/club/heiqi/qz_architect/core/model/ModelBlueprint.java) |
| 批量替换成品中的独立建材 | [MaterialEdit](src/main/java/club/heiqi/qz_architect/core/model/MaterialEdit.java) |
| 接入其他模组的方块或设备 | [ContentSemanticsProvider](src/main/java/club/heiqi/qz_architect/core/content/ContentSemanticsProvider.java) · [ContentSemantics](src/main/java/club/heiqi/qz_architect/core/content/ContentSemantics.java) |

## 构建和引用

可从[发行页](https://github.com/QuanhuZeYu/Qz-Architect/releases) 下载 Maven ZIP，解压后使用其中的 Maven 目录。自行构建请按以下步骤操作。

使用 JDK 25 和仓库自带的 Gradle Wrapper，生成的库可以在 Java 8 上运行。生产代码只依赖 Java 标准库。

```sh
./gradlew versionInfo build publishWorkspace
```

`publishWorkspace` 默认将库、源码和 POM 写入 `build/maven`。在消费工程中把此目录添加为 Maven 仓库，把 `<版本>` 换成 `versionInfo` 输出的 `QZ_VERSION`。

```kotlin
repositories {
    maven { url = uri("<本地 Maven 仓库 URI>") }
}

dependencies {
    implementation("asia.quanhuzeyu.architect:core:<版本>")
}
```

要让多个工程使用同一份制品，发布时指定 `-ParchitectPublicationRepository=<URI>`，消费时使用相同的地址。

## 扩展蓝图内容

实现 `ContentSemanticsProvider`，把实现类全名写入 `META-INF/services/club.heiqi.qz_architect.core.content.ContentSemanticsProvider`。在 `install()` 中用 `register` 或 `registerInput` 声明内容和替换关系。首次创建快照时，Core 会自动发现这些实现。

这样，即使本机没有安装原模组，独立程序也能解释蓝图里的内容。实际捕获、安装和外观仍需要相应的宿主扩展。

[0.1.0-beta2 更新说明](.changelogs/0.1.0-beta2.md) · [构建选项](build.gradle.kts) · [维护索引](Agent.Readme.md) · [MIT](LICENSE)
