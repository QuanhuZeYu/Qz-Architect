# Qz-Architect

Minecraft 1.7.10 Forge／GTNH 单人蓝图工具，提供捕获、PNG 蓝图库、投影实例、材料管理、生存建造与创造复原。工具业务面向未开放局域网的本地单人世界。

## 使用

从创造物品栏 **Qz Architect** 标签取得三种工具，当前没有合成配方：

- **捕获（CAPTURE）**：右键选择两个角点，在面板确认名称和坐标后开始；保存完成回执表示蓝图可用。关闭面板保留草稿，重新选区重置草稿。
- **浏览（LIBRARY）**：右键固定放置基准后打开蓝图库，选择蓝图放置预览。详情支持重命名和删除；当前世界有实例引用时保留蓝图，其他世界的引用在删除后失去内容来源。
- **交互（INTERACT）**：右键点选可见实例，进入建造、材料、变换、显示和管理工作台；未命中时打开全部已放实例，隐藏实例也可在此管理。移动、旋转和镜像调整实例目标，显示开关、透明度和世界 Y 分层控制预览范围。

放置实例生成预览，确认施工后才写入世界。创造复原覆盖目标区域（含空气）并新增可恢复实体，重复执行可能再次新增实体。生存建造消耗实例材料，在宿主允许的位置安装；单项缺料、冲突、能力缺口与安装异常分别反馈，后续项目持续推进。静态系统依据自身执行记录续建，动态系统按当前现场选择动作；显示分层独立于材料总需和服务端施工范围。关闭页面保留作业，停止或退出保留已执行部分。

材料页支持搜索、筛选、补料和取回。统计期间显示已确认下界，需求补料等待本轮计算完成并由服务端复核；未解算内容单独提示。补料按玩家模式从背包转入或在创造模式生成，全量补料覆盖所有分页与筛选之外的材料。移除实例前停止作业并确认，库存按精确物品种类释放到移除发起者位置。

辅助放置在工作台显式开启：右键可见目标，从背包选择材料并发起单次原版玩家交互，实际结果由游戏服务端裁决；特殊安装能力缺口单独提示。

## 数据与配置

蓝图库位于游戏根 `qz-architect/cards/`，PNG 卡片跨世界共享。实例保存在 `<save>/qz-architect/singleplayer-instances.dat`，材料保存在 `<save>/data/qz-architect-instance-materials.dat`，执行记录随世界保存。原地演进保持协议版本和已有资料；旧 `instances.dat` 及库存资料继续保留，读取失败保留原资料并报告原因。

主菜单 **Qz Architect → Config** 与游戏内配置共用设置页，保存后写入 `config/qz-architect.properties` 生效。取消或 Esc 丢弃未提交草稿。`debugProbes` 控制开发诊断，`buildEfficiencyProbe` 控制新施工作业的效率采集，默认关闭。

## 构建与维护

使用 JDK 25 与仓库 Gradle Wrapper，Mod 产物为 Java 8 bytecode。GTNH 与 UILib 版本见[构建属性](gradle.properties)，宿主运行链见[依赖配置](dependencies.gradle)；适配器保持反射边界。版本由 GTNH GitVersion 和 Git 标签确定。

未发布的 UILib 组件从同源本地 Maven 消费：

```text
./gradlew build -PuilibRepository=<Maven URI>
./gradlew desktopCheck
```

IDEA 可在已忽略的 `addon.local.gradle` 中配置 `ext.uilibRepository = "file:///path/to/maven"`；独立宿主仓使用 `uilibHostRepository`，显式项目属性优先。

`build` 检查并打包 Mod；`desktopCheck` 使用 Java 21 编译和检查桌面预览，`desktopGallery` 打开示例。代码职责与契约见[维护入口](docs/README.md)，协作约束见[AGENTS.md](AGENTS.md)。游戏行为与性能在目标实例单独验收，游戏启动、部署及发布沿独立授权执行。
