# Qz-Architect

Minecraft 1.7.10 Forge／GTNH 的单人蓝图工具。当前闭环为捕获、保存、浏览与放置蓝图实例；放置只显示预览，不写世界方块，建造暂缓。工具业务以[单人工具规格](docs/superpowers/specs/2026-10-26-singleplayer-tools-design.md)为唯一合同。

## 使用入口

从创造物品栏 **Qz Architect** 标签取得捕获工具和蓝图浏览工具（CAPTURE／LIBRARY）；当前没有合成配方。

- 捕获工具右键选两个角点，在面板编辑名称和坐标后明确开始。关闭面板保留草稿，重新选区清空草稿；页面显示捕获进度与结果。
- 浏览工具右键先固定目标格与视线，再打开蓝图库。命中方块取其正上方一格，空气取视线前五格；搜索、选择、查看尺寸后明确放置，浏览期间移动或转头不改变目标。
- 浏览工具分“蓝图库”与“已放实例”；选择条目后在详情区放置或确认移除。窄窗可在列表与详情间返回，搜索草稿不随选择重建。移除只删除实例记录与预览，保留蓝图和世界方块；退出世界释放页面、草稿和预览，重进从实例记录恢复。

同一游戏目录只使用游戏根 `qz-architect/cards/` 的 PNG 蓝图库，跨世界共享；预览直接持有只读租约，不生成物理副本。实例保存到 `<save>/qz-architect/singleplayer-instances.dat`，不读取或覆写旧 `instances.dat` 与库存，不自动搬迁或删除既有用户文件。

当前没有改名、导入导出、卡片删除、上传下载、封面编辑、管理员管理、调整、扫描、材料与建造入口；远程服务器与开放局域网不提供本轮工具业务。功能边界见[功能现状](docs/使用文档/功能现状.md)。

## 构建与运行依赖

开发使用 JDK 25 与仓库 Gradle Wrapper，Minecraft／GTNH 基线以[依赖配置](dependencies.gradle)为准，产物保持 Java 8 bytecode。版本由 GTNH GitVersion 与 Git 标签确定，不手写发行版本。

Qz-UILib 同版消费 Core、Minecraft 宿主、GL renderer 和 font adapter。当前开发组合由 `uilibVersion` 指定；未发布件须显式传入本地 Maven：

```text
./gradlew build -PuilibRepository=<Maven URI>
```

运行实例须装配同源组件，宿主依赖范围与构建配置同步。本轮单人重做已通过完整 build（生产编译、Checkstyle 与打包）；游戏闭环尚未实机验证，游戏启动、部署与发布由用户决定。

[人工验证步骤](docs/实机验证-实例预览与扫描.md)仅覆盖当前闭环；[贡献者接入](docs/使用文档/内容贡献者接入.md)说明能力职责，其余原则见[文档导航](docs/README.md)。
