# 历史报告

本目录存放 Qz-Architect 已交付或已收口的**历史材料**：规划与设计稿、实施拆分、接入点对比与待确认清单。
这里的材料只证明**当时做过什么、验证到什么程度**，**不构成现行要求**；现行行为以实时源码及其注释为准，
工程边界与协作方式见 [AGENTS.md](../../AGENTS.md)，分区与文档职责分工见 [docs/README.md](../README.md)。

## 收录件与落地状态

下表的形态与落地状态，按**归置时的实时源码**逐份核对得出；原文自述的「拟新增 / 拟改动 / 待确认」不因归档而关闭。

| 文件 | 形态 | 落地状态（对照实时源码） |
|------|------|--------------------------|
| [规划与设计/主逻辑流程.md](规划与设计/主逻辑流程.md) | 主流程架构说明（14 张 mermaid 图 + 关键类索引 + 待确认清单） | **已落地**：捕获、放置事务、Ghost 渲染、capture/placement 两条网络链路均对应 `src/main/java` 中的真实类；文末「待确认清单」是撰写时的开放问题，与落地状态无关 |
| [规划与设计/多人服务器安全设计.md](规划与设计/多人服务器安全设计.md) | 拟改动（qzbp 解码信任边界加固）+ A/B/C 实施拆分 + 待确认清单 | **已落地**：`BlueprintDecodePolicy` 九项 `STRICT_*` 与 `strictDefaults()`、`PlacementBlueprints.decodePolicy()` 已由 `permissive()` 改为严格默认、`ServerPlacementConfig` 提供 `maxQzbpBytes`/`maxNbtDepth` 与九项限额（**现行真源是 `config/qz_architect.yaml`，`-D` 覆盖已移除**）、`submit` 最前端字节闸、`QzbpBinaryCodec` 的 TE payload 上限、`MinecraftTileEntityDataAdapter` 的受限读取 + `NbtDepthScanner` 深度扫描、`submit`/`PlacementJob.step` 的 `StackOverflowError` 兜底、错误码 `BLUEPRINT_TOO_LARGE(18)`/`MALFORMED_BLUEPRINT(19)` 与 en_US/zh_CN 文案均已就位；`QzbpDecodeHardeningTest`、`NbtDepthGuardTest`、`ServerPlacementConfigTest` 在列。文中第六节「实施状态（已完成，含 A/B/C 三步骤）」即实施期回填 |
| [规划与设计/服务端配置热修改设计.md](规划与设计/服务端配置热修改设计.md) | 拟新增（Forge `Configuration` 层 + 控制台热改命令 + 提交时快照改造）+ 实施拆分与待确认清单 | **部分落地，且层选型与设计稿不同**：配置层改由 Qz-UILib 配置层承载——`QzArchitectConfigSchema`（12 个 INTEGER 键）、`QzArchitectConfigBootstrap`（`config/qz_architect.yaml`，首启落默认、坏 YAML 逐键修复与整份恢复链）、`ServerConfigMutationService`（白名单 + draft/save 事务）、`QzArchitectCommand`（原版 `CommandBase`，权限 4，`/qz_architect config list\|get\|set\|reload`）均已就位，`ServerPlacementConfig` 已删除全部 `System.getProperty`。**原设计的「提交时快照改造」不再需要**：2026-09-17 起 NBT 限额适配器改为每次调用读运行态，12 个键一律改完即生效，「需重启」这一支已从回执中删除。**2026-09-17 用户裁定：该「提交时快照改造」方向被否决**——配置的正确形态是「运行内存为权威，指令 / 游戏内操作直接改运行态并即时生效」，不以配置文件热改快照为中心；替代口径是「适配器不得在构造期固化限额」 |
| [规划与设计/蓝图命名GUI设计.md](规划与设计/蓝图命名GUI设计.md) | 拟新增（命名界面 + 命名规则 + 重命名落盘）+ 接入点 P1/P2 对比 + 待确认清单 | **已落地**（接入点采纳 P1：确认预览后先弹命名，再由回调分流）：`BlueprintNameRules`、`BlueprintNameScreen`、`AtomicBlueprintStore.rename`、`BlueprintFileLoader.Entry#getDisplayName`/`readHeaderName`、`BlueprintBrowserScreen` 的行级重命名按钮、`ClientBlueprintPlacementController.renameBlueprint` 均存在。与设计稿的差异见下节第 3 条 |
| [规划与设计/阶段B作业层协议重设计-详细实施计划-2026-09-16.md](规划与设计/阶段B作业层协议重设计-详细实施计划-2026-09-16.md) | 详细实施计划（阶段 B：自顶向下含顶层语义定稿 / 逐位 wire 规格 / 方法级任务拆分 / 测试与验收） | **已被 v2 取代**：以《详细实施计划 v2》为准；核实结论见核实报告 |
| [规划与设计/阶段B作业层协议重设计-详细实施计划-v2-2026-09-16.md](规划与设计/阶段B作业层协议重设计-详细实施计划-v2-2026-09-16.md) | 详细实施计划 v2（并入核实报告 M1–M6 / S1–S5 与新增裁定 D1–D10；含网络层接线任务、可测接缝与重算后的字节预算） | **已实施（部分）**：B1–B4 与 B6 落地，`gradlew.bat build` 通过（136 项测试）；偏差 3 处、未完成 3 项见实施说明 |
| [规划与设计/阶段B作业层协议重设计-实施说明-2026-09-16.md](规划与设计/阶段B作业层协议重设计-实施说明-2026-09-16.md) | 施工记录（落地范围对照、与 v2 的 3 处偏差、未完成项、验证证据） | **已收口**：本轮施工到此；未完成项以文件内清单为准 |
| [规划与设计/阶段B作业层协议重设计-详细实施计划-核实报告-2026-09-16.md](规划与设计/阶段B作业层协议重设计-详细实施计划-核实报告-2026-09-16.md) | 对详细实施计划的逐条源码核实（必改项 / 语义缺口 / 数值重算 / 落点漂移 / 已核实通过项） | **核实已收口**：结论为该计划可实施、需先按报告修正 M1–M6 与 S1–S5；报告中引用的行号以核实时的 HEAD `1479a9f` 为准 |
| [规划与设计/阶段B作业层协议重设计-实施计划-2026-09-16.md](规划与设计/阶段B作业层协议重设计-实施计划-2026-09-16.md) | 实施计划初版（已被详细版取代，保留为过程记录） | **未实施**：初版，以详细版为准 |
| [规划与设计/蓝图工作流演进方向-服务端权威分片多人-2026-09-16.md](规划与设计/蓝图工作流演进方向-服务端权威分片多人-2026-09-16.md) | 方向稿（按核心诉求重建；取代《生存模式蓝图工作流重评估》的「本地为主」） | **未实施**：方向性文件，非代码稿；正式实施阶段见文件内「四、分阶段演进」 |
| [规划与设计/生存创造模式适配器设计.md](规划与设计/生存创造模式适配器设计.md) | 拟改动（按 GameType 分派放置适配器）+ 容器 NBT 策略 + 实施拆分与待确认清单 | **已落地**：`PlacementModeAdapter`/`SurvivalModeAdapter`/`CreativeModeAdapter`/`AdventureModeAdapter`/`PlacementModeAdapterFactory`、`PlacementItemCostResolver`、`RequiredItemStack`、`VanillaContainerBlocks` 均在 `integration.minecraft`；`submit` 经 `PlacementModeAdapterFactory.forPlayer(player)` 分派并注入 `PlacementItemCostResolver`；错误码 `NOT_ENOUGH_ITEMS(16)`/`ADVENTURE_DENIED(17)` 与双语键就位；`CREATIVE_REQUIRED(4)` 保留枚举与文案但 `scopeFailure` 已不再产生；对应 JUnit（`PlacementItemCostResolverTest` 等）在列 |

## 与实时源码的偏差（不改写原稿，在此如实标注）

1. **`主逻辑流程.md` 的解码限额描述滞后**：第 8 节把 `BlueprintDecodePolicy` 写作「八项」；现行是**九项**（新增 `maxTileEntityPayloadBytes` 与 `maxDecompressedTileEntityPayloadBytes`），`PlacementBlueprints.decodePolicy()` 也已返回 `strictDefaults()`。该文亦未提及 `ServerPlacementConfig` 的 qzbp 字节闸与 `BLUEPRINT_TOO_LARGE(18)`/`MALFORMED_BLUEPRINT(19)` 两个错误码。**现行真源**：`src/main/java/club/heiqi/qz_architect/blueprint/io/BlueprintDecodePolicy.java`、`src/main/java/club/heiqi/qz_architect/blueprint/placement/PlacementBlueprints.java`、`src/main/java/club/heiqi/qz_architect/integration/ServerPlacementConfig.java`、`src/main/java/club/heiqi/qz_architect/server/ServerBlueprintPlacementManager.java` 的 `submit`。
2. **`多人服务器安全设计.md` 正文的「gzip 炸弹」假设已被否证**：第三节 3.4/3.6 与 N4.2 按「TE payload 是 gzip 压缩 NBT、可无限解压放大」描述风险面。归置时的源码事实是：QZBP wire 的 TE payload 由 `MinecraftTileEntityDataAdapter` 用 `CompressedStreamTools.write(NBTTagCompound, DataOutput)` / `read(DataInputStream)` 写出与读入，**本就是未压缩 NBT**，所谓「解压后上限」在现状下等价于 payload 字节上限；gzip 炸弹不在现状攻击面。该文第六节与 7.2 已在实施期自行补注了这一点，正文按归档约定保留原样。**现行真源**：[反馈层/踩坑记录.md](../反馈层/踩坑记录.md) 第 13、14、16 条与 `src/main/java/club/heiqi/qz_architect/integration/minecraft/MinecraftTileEntityDataAdapter.java`、`src/main/java/club/heiqi/qz_architect/integration/minecraft/NbtDepthScanner.java`。
3. **`蓝图命名GUI设计.md` 的类名与最终实现不同**：设计稿写 `BlueprintNamingScreen`，实现为 `BlueprintNameScreen`；设计稿建议独立的 `BlueprintFileRewriter`，实现把整文件原子重写并入 `AtomicBlueprintStore.rename`；设计稿第七节的三项待确认最终定为「UTF-8 ≤ 64 字节」「显式拒绝控制字符」「ESC 等价使用默认名」。
4. **`生存创造模式适配器设计.md` 的部分现状行号已漂移**：该文以 `HEAD = 779d8f7` 为基线，此后经过放置适配器、命名 GUI、解码加固等提交，文中引用 `ServerBlueprintPlacementManager`/`ClientBlueprintPlacementController` 的行号不再对应实时源码。**行为结论与现行代码一致**，仅行号需要按源码重新定位。
5. **`服务端配置热修改设计.md` 的「现状」章节同样以旧基线书写**：其 2.1/2.2 的行号与「工作树 clean」前提对应当前历史提交，之后仓库又新增了解码加固、命名 GUI、配置层与作业层协议重设计等提交。该文**目标态**中「配置层 + 控制台写入口」已落地但**层选型不同**（现行是 Qz-UILib 配置层 + YAML，而非设计稿的 `Forge Configuration`/`.cfg`），原设计的「提交时快照改造」已无必要——**该方向于 2026-09-17 被用户否决**，改以「运行态权威 + 适配器不固化限额」实现同样目标（已落地），替代口径见上表第 15 行注。
6. **`蓝图命名GUI设计.md` 的依赖接入表述已过时**：该文按撰写时的事实写「依赖 JitPack `Qz-UILib:4.6.2:dev`」，并围绕它设了三条待确认项。现行接入已改为本地件 `libs/qz_uilib-4.11.0-4-0.40+883888b20e-dirty-dev.jar`（Qz-UILib commit `883888b20e` 的本机构建，4.11.0 tag 之后 40 个提交），`@Mod` 下界为 `[4.11.0,5.0.0)`，两处改版必须同改；该文担心的 `SceneTextInput` / `SceneLwjgl3ifyTextBridge` 可直接以该件编译确认。**现行真源**：`dependencies.gradle` 的 UILib 段与 `QzArchitect` 的 `@Mod` 依赖声明。

7. **`主逻辑流程.md` 的捕获信封描述已退役**：该文第 5/8 节与流程图仍把 `LimitedOutputStream`（限 1GB 信封）写作捕获回包的现行形态。S7 传输分片（批次 122–137）起，捕获回包改为**逐片 request/response**：服务端按片落临时件、按 `requestId + 片号` 回包，客户端逐片落盘组装；`LimitedOutputStream` 已删除，`STREAM_API_MAX_BYTES` 也不再是捕获信封。**现行真源**：`blueprint/transfer/`（`ShardPlan` / `ShardHeader` / `ShardStore`）、`client/capture/CaptureReception` 与 `ShardReceptionDriver`、规划蓝图 §10.3。

## 使用约定

- **归档不改写原文**：本次归置只做目录移动与链接修正——原稿内指向 `docs/` 顶层旧位置的文档路径，已按归置后位置改写为 [规划与设计/主逻辑流程.md](规划与设计/主逻辑流程.md) 与 [../反馈层/踩坑记录.md](../反馈层/踩坑记录.md)（源文件内写作 `docs/历史报告/规划与设计/主逻辑流程.md`、`docs/反馈层/踩坑记录.md`）；正文其余内容（含未落地的设计、未关闭的待确认项、与源码不符的旧表述）一律保持原样。
- **归档件不构成现行施工依据**：需要引用时直接引其真实路径，只作为「当时做过什么、验证到什么程度」的证据，不作为当前规范或施工口径。
- **未收口的批次不随归档关闭**：原文自述「待确认 / 未实施 / 待验」的条目，后续要启动时按该文件自述取用，并重新确认现行口径；本目录不另行维护进度。
