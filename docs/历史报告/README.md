# 历史报告

本目录存放 Qz-Architect 已交付或已收口的**历史材料**：规划与设计稿、实施拆分、接入点对比与待确认清单。
这里的材料只证明**当时做过什么、验证到什么程度**，**不构成现行要求**；现行行为以实时源码及其注释为准，
工程边界与协作方式见 [AGENTS.md](../../AGENTS.md)，分区与文档职责分工见 [docs/README.md](../README.md)。

## 收录件与落地状态

下表的形态与落地状态，按**归置时的实时源码**逐份核对得出；原文自述的「拟新增 / 拟改动 / 待确认」不因归档而关闭。

| 文件 | 形态 | 落地状态（对照实时源码） |
|------|------|--------------------------|
| [规划与设计/主逻辑流程.md](规划与设计/主逻辑流程.md) | 主流程架构说明（14 张 mermaid 图 + 关键类索引 + 待确认清单） | **已落地**：捕获、放置事务、Ghost 渲染、capture/placement 两条网络链路均对应 `src/main/java` 中的真实类；文末「待确认清单」是撰写时的开放问题，与落地状态无关 |
| [规划与设计/多人服务器安全设计.md](规划与设计/多人服务器安全设计.md) | 拟改动（qzbp 解码信任边界加固）+ A/B/C 实施拆分 + 待确认清单 | **已落地**：`BlueprintDecodePolicy` 九项 `STRICT_*` 与 `strictDefaults()`、`PlacementBlueprints.decodePolicy()` 已由 `permissive()` 改为严格默认、`ServerPlacementConfig` 提供 `maxQzbpBytes`/`maxNbtDepth` 与九项限额的 `-D` 覆盖、`submit` 最前端字节闸、`QzbpBinaryCodec` 的 TE payload 上限、`MinecraftTileEntityDataAdapter` 的受限读取 + `NbtDepthScanner` 深度扫描、`submit`/`PlacementJob.step` 的 `StackOverflowError` 兜底、错误码 `BLUEPRINT_TOO_LARGE(18)`/`MALFORMED_BLUEPRINT(19)` 与 en_US/zh_CN 文案均已就位；`QzbpDecodeHardeningTest`、`NbtDepthGuardTest`、`ServerPlacementConfigTest` 在列。文中第六节「实施状态（已完成，含 A/B/C 三步骤）」即实施期回填 |
| [规划与设计/服务端配置热修改设计.md](规划与设计/服务端配置热修改设计.md) | 拟新增（Forge `Configuration` 层 + 控制台热改命令 + 提交时快照改造）+ 实施拆分与待确认清单 | **未实现**：`src/main` 内 `registerCommand`/`ICommand`/`CommandBase` 零命中，`CommonProxy.serverStarting` 仍是空方法；`ServerPlacementConfig` 仍是纯 static 类，只有 `-Dqz_architect.<key>` 系统属性与 `reload()`，没有 `Configuration` 实例、`config/qz_architect.cfg` 层、键注册表、`applyOverride`/`resetOverride`；第八节的步骤 1-4 均未开工。文档中的 12 键默认值表与「现状」「读取点」分析是对既有 `ServerPlacementConfig` 的**只读描述**，同批设计的热改能力本身不存在 |
| [规划与设计/蓝图命名GUI设计.md](规划与设计/蓝图命名GUI设计.md) | 拟新增（命名界面 + 命名规则 + 重命名落盘）+ 接入点 P1/P2 对比 + 待确认清单 | **已落地**（接入点采纳 P1：确认预览后先弹命名，再由回调分流）：`BlueprintNameRules`、`BlueprintNameScreen`、`AtomicBlueprintStore.rename`、`BlueprintFileLoader.Entry#getDisplayName`/`readHeaderName`、`BlueprintBrowserScreen` 的行级重命名按钮、`ClientBlueprintPlacementController.renameBlueprint` 均存在。与设计稿的差异见下节第 3 条 |
| [规划与设计/生存创造模式适配器设计.md](规划与设计/生存创造模式适配器设计.md) | 拟改动（按 GameType 分派放置适配器）+ 容器 NBT 策略 + 实施拆分与待确认清单 | **已落地**：`PlacementModeAdapter`/`SurvivalModeAdapter`/`CreativeModeAdapter`/`AdventureModeAdapter`/`PlacementModeAdapterFactory`、`PlacementItemCostResolver`、`RequiredItemStack`、`VanillaContainerBlocks` 均在 `integration.minecraft`；`submit` 经 `PlacementModeAdapterFactory.forPlayer(player)` 分派并注入 `PlacementItemCostResolver`；错误码 `NOT_ENOUGH_ITEMS(16)`/`ADVENTURE_DENIED(17)` 与双语键就位；`CREATIVE_REQUIRED(4)` 保留枚举与文案但 `scopeFailure` 已不再产生；对应 JUnit（`PlacementItemCostResolverTest` 等）在列 |

## 与实时源码的偏差（不改写原稿，在此如实标注）

1. **`主逻辑流程.md` 的解码限额描述滞后**：第 8 节把 `BlueprintDecodePolicy` 写作「八项」；现行是**九项**（新增 `maxTileEntityPayloadBytes` 与 `maxDecompressedTileEntityPayloadBytes`），`PlacementBlueprints.decodePolicy()` 也已返回 `strictDefaults()`。该文亦未提及 `ServerPlacementConfig` 的 qzbp 字节闸与 `BLUEPRINT_TOO_LARGE(18)`/`MALFORMED_BLUEPRINT(19)` 两个错误码。**现行真源**：`src/main/java/club/heiqi/qz_architect/blueprint/io/BlueprintDecodePolicy.java`、`src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementBlueprints.java`、`src/main/java/club/heiqi/qz_architect/integration/ServerPlacementConfig.java`、`src/main/java/club/heiqi/qz_architect/server/ServerBlueprintPlacementManager.java` 的 `submit`。
2. **`多人服务器安全设计.md` 正文的「gzip 炸弹」假设已被否证**：第三节 3.4/3.6 与 N4.2 按「TE payload 是 gzip 压缩 NBT、可无限解压放大」描述风险面。归置时的源码事实是：QZBP wire 的 TE payload 由 `MinecraftTileEntityDataAdapter` 用 `CompressedStreamTools.write(NBTTagCompound, DataOutput)` / `read(DataInputStream)` 写出与读入，**本就是未压缩 NBT**，所谓「解压后上限」在现状下等价于 payload 字节上限；gzip 炸弹不在现状攻击面。该文第六节与 7.2 已在实施期自行补注了这一点，正文按归档约定保留原样。**现行真源**：[反馈层/踩坑记录.md](../反馈层/踩坑记录.md) 第 13、14、16 条与 `src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftTileEntityDataAdapter.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/NbtDepthScanner.java`。
3. **`蓝图命名GUI设计.md` 的类名与最终实现不同**：设计稿写 `BlueprintNamingScreen`，实现为 `BlueprintNameScreen`；设计稿建议独立的 `BlueprintFileRewriter`，实现把整文件原子重写并入 `AtomicBlueprintStore.rename`；设计稿第七节的三项待确认最终定为「UTF-8 ≤ 64 字节」「显式拒绝控制字符」「ESC 等价使用默认名」。
4. **`生存创造模式适配器设计.md` 的部分现状行号已漂移**：该文以 `HEAD = 779d8f7` 为基线，此后经过放置适配器、命名 GUI、解码加固等提交，文中引用 `ServerBlueprintPlacementManager`/`ClientBlueprintPlacementController` 的行号不再对应实时源码。**行为结论与现行代码一致**，仅行号需要按源码重新定位。
5. **`服务端配置热修改设计.md` 的「现状」章节同样以旧基线书写**：其 2.1/2.2 的行号与「工作树 clean」前提对应当前历史提交，之后仓库新增了解码加固与命名 GUI 提交。该文描述**目标态**的部分仍未实施（见上表）。
6. **`蓝图命名GUI设计.md` 的依赖接入表述已过时**：该文按撰写时的事实写「依赖 JitPack `Qz-UILib:4.6.2:dev`」，并围绕它设了三条待确认项。现行接入已改为本地件 `libs/qz_uilib-4.10.0-dev.jar`（Qz-UILib 4.10.0 正式 Release 资产），`@Mod` 下界为 `[4.10.0,5.0.0)`，两处改版必须同改；该文担心的 `SceneTextInput` / `SceneLwjgl3ifyTextBridge` 可直接以该件编译确认。**现行真源**：`dependencies.gradle` 的 UILib 段与 `QzArchitect` 的 `@Mod` 依赖声明。

## 使用约定

- **归档不改写原文**：本次归置只做目录移动与链接修正——原稿内指向 `docs/` 顶层旧位置的文档路径，已按归置后位置改写为 [规划与设计/主逻辑流程.md](规划与设计/主逻辑流程.md) 与 [../反馈层/踩坑记录.md](../反馈层/踩坑记录.md)（源文件内写作 `docs/历史报告/规划与设计/主逻辑流程.md`、`docs/反馈层/踩坑记录.md`）；正文其余内容（含未落地的设计、未关闭的待确认项、与源码不符的旧表述）一律保持原样。
- **归档件不构成现行施工依据**：需要引用时直接引其真实路径，只作为「当时做过什么、验证到什么程度」的证据，不作为当前规范或施工口径。
- **未收口的批次不随归档关闭**：原文自述「待确认 / 未实施 / 待验」的条目，后续要启动时按该文件自述取用，并重新确认现行口径；本目录不另行维护进度。
