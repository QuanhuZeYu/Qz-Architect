# Qz-Architect

Minecraft 1.7.10 Forge／GTNH 的蓝图捕获与建造 Mod。当前实现采用平台无关的通用语义核心，蓝图保存为 PNG 单文件卡片；服务端裁决实例、材料与世界操作，单人沿用内置服务器通路。

日常开发统一进入 `main`。分叉集成以重构实现为底座；旧实现保留在 Git 来源历史，不能把旧 QZBP、投影账本或控制器直接接回当前生产入口。功能和边界见[功能现状](docs/使用文档/功能现状.md)，设计从[高层规格](docs/superpowers/specs/2026-10-02-rebuild-semantic-logic-network-design.md)进入。

## 使用入口

从创造物品栏 **Qz Architect** 标签取得选区工具、蓝图放置工具、蓝图库和管理员管理器；当前没有工具合成配方。

- 选区工具右键选取两个角点，在面板确认名称、坐标并明确开始捕获；服务端接管后在后台推进。
- 放置工具命中实例时打开操作面板；未命中时固定本次目标与视线，打开蓝图库，选卡后明确创建。实例类型默认为生存，创造玩家可显式选择创造类型。
- 蓝图库提供本地导入、导出、上传、下载、改名和确认删除；单独浏览不会创建实例。管理员管理器由服务端复核权限。
- 实例调整、扫描、材料、建造和显示复用 UILib 正式控件。关闭页面解绑页面用途；已受理的服务端任务依其生命周期继续。

服务端共享卡片位于游戏根 `qz-architect/cards/`；客户端受管卡片位于 `qz-architect-client/content/cards/`。实例、库存和作业资料随各世界保存。PNG 卡片是当前唯一蓝图存储通路，不自动迁移旧 QZBP 或旧投影存档；既有用户文件不由分支整理改写。

## 构建与运行依赖

开发使用 JDK 25 与仓库 Gradle Wrapper，Minecraft／GTNH 基线以[依赖配置](dependencies.gradle)为准，产物保持 Java 8 bytecode。版本由 GTNH GitVersion 与 Git 标签确定，不手写发行版本。

Qz-UILib 同版消费 Core、Minecraft 宿主、GL renderer 和 font adapter，不内嵌旧单体。当前工作站开发组合由 `uilibVersion` 指定；未发布件须显式传入本地 Maven：

```text
./gradlew build -PuilibRepository=<Maven URI>
```

运行实例也须装配同源组件，宿主依赖范围与构建配置同步。完整 build 验证编译、检查与打包，不替代游戏中的输入、绘制、建造和恢复验证。游戏启动、部署与发布由用户决定。

[人工验证步骤](docs/实机验证-实例预览与扫描.md)覆盖工具、材料、建造和恢复；[贡献者接入](docs/使用文档/内容贡献者接入.md)说明当前职责入口；其余专题见[文档导航](docs/README.md)。
