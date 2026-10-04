# Qz-Architect 文档导航

本文件是 Qz-Architect 文档的顶层索引与职责声明。

## 从零重构入口

当前重构设计见[通用语义与作业逻辑网络规格](superpowers/specs/2026-10-02-rebuild-semantic-logic-network-design.md)，已通过用户评审，作为重构的高层设计基线。采用运行时驱动开发，优先实现清晰主流程，通过日志、快速报错与真实端到端反馈持续改进。新开发阶段禁用单元测试，架构正式稳定前不编写任何测试代码。

内容存储专题见[内容存储逻辑设计规格](superpowers/specs/2026-10-02-rebuild-content-storage-design.md)，各节已认可，整理稿待用户书面评审。[内容承载、放置与捕获设计记录](superpowers/specs/2026-10-02-rebuild-content-roles-decisions.md)保留分节裁定及捕获、放置边界。

内容捕获专题见[内容捕获逻辑设计规格](superpowers/specs/2026-10-02-rebuild-content-capture-design.md)，各节已认可，整理稿待用户书面评审。覆盖分类快照、部分组合与放置源、实体采集、按批流转和作业收尾；已知资料无法取得标为 corner case。

蓝图实体与同步专题见[蓝图实体与内容同步逻辑设计](superpowers/specs/2026-10-02-rebuild-blueprint-entity-content-sync-design.md)，整理稿待书面评审。覆盖多实例实体、宿主接缝、双向内容传输、同步与自动重试。

实体调整专题见[蓝图实体调整逻辑设计](superpowers/specs/2026-10-02-rebuild-blueprint-entity-adjustment-design.md)，各节已认可，整理稿待书面评审。覆盖方格对齐变换、固定局部锚点、内容语义转换、操作期间互斥及首次需求扫描的交接；预览继续延后，建造内部流程另立专题。

建造专题见[建造需求清单](superpowers/specs/2026-10-02-rebuild-construction-requirements.md)与[建造逻辑设计](superpowers/specs/2026-10-02-rebuild-construction-design.md)。需求及设计各节已在对话中确认，设计整理稿待书面评审。覆盖异步扫描、分批恢复、创造／生存执行、材料结算、顺序与切片、停止取消、持久化及统一反馈；调整阶段交接及完成后行为已同步到关联规格。

建造适配能力专题见[需求清单](superpowers/specs/2026-10-02-rebuild-construction-adapter-requirements.md)与[逻辑设计](superpowers/specs/2026-10-02-rebuild-construction-adapter-design.md)。需求及设计各节已确认，设计整理稿待书面评审。覆盖适配职责、扫描目标与执行动作、连接恢复、实体已使用标识集合、多种供料与工具结算，以及统一结果反馈。

下文为 main 基线的旧版文档导航与实现记录，供重构参考。

## 分区

| 分区 | 面向 | 入口 |
|------|------|------|
| 根 README | 使用者与整合者：定位、运行依赖、按键、构建与运行入口 | [../README.md](../README.md) |
| 使用文档 | 使用者与整合者：安装、依赖、操作与限制 | [使用文档/功能现状.md](使用文档/功能现状.md)（按提交快照的能力清单）；安装、按键与操作仍见[根 README](../README.md) |
| 开发者文档 | 后续维护者：架构、契约与兼容边界 | 尚无独立目录；现行架构与契约写在最近的代码注释与类 Javadoc 处，[历史报告](历史报告/README.md) 中的架构说明只是历史件 |
| 反馈层 | 排查同类故障 | 存量合集 [反馈层/踩坑记录.md](反馈层/踩坑记录.md)；新增的跨模块踩坑按 [AGENTS.md](../AGENTS.md) 口径落 `docs/反馈层/errors/` |
| 历史报告 | 已交付或已收口的设计稿与过程材料 | [历史报告/README.md](历史报告/README.md) |
| 规划 | **现行规划**（后续实施的依据，会随裁定更新） | [规划/放置系统-规划蓝图-2026-09-18.md](规划/放置系统-规划蓝图-2026-09-18.md)；同分区另有 [规划/创建与放置原语接口-设计-2026-09-22.md](规划/创建与放置原语接口-设计-2026-09-22.md)（现行重构设计，已按其实施顺序施工；落地契约以最近源码注释为准） |
| 原版适配器设计与实施依据 | 原版贡献者、内容族与恢复诊断已接入；现行接入边界见下文和源码注释，使用与兼容说明见根 README | [设计规格](superpowers/specs/2026-09-26-qz-architect-vanilla-adapters-design.md)；[实施计划](superpowers/plans/2026-09-26-qz-architect-vanilla-adapters.md) |
| HUD、源流体与动态全息设计与实施计划 | 任务卡片与操作提示、UILib 编辑、仅源流体捕获与生存供料、持久投影动态匹配；核心能力已按统一计划原生落地；运行态与编辑态复用 UILib，观察与结算只消费服务端事实；游戏内视觉、流动与 Mod 容器回调仍待实机验证 | [设计规格](superpowers/specs/2026-09-27-hud-source-fluids-live-holograms-design.md)；[统一实施计划](superpowers/plans/2026-09-27-hud-source-fluids-live-holograms.md) |
| 目的纲领 | 后续一切功能改进的目的驱动参考基准（长期纲领，现行要求） | [历史报告/规划与设计/核心诉求-目的驱动纲领-2026-09-16.md](历史报告/规划与设计/核心诉求-目的驱动纲领-2026-09-16.md) |

## 文档职责分工

文档之间不建立「上位压过下位」的效力排序：**实际行为与构建状态以当前源码、配置与运行结果为准**；工程边界与协作方式以 [AGENTS.md](../AGENTS.md) 为准；历史记录（规划与设计稿、实施拆分、接入点对比、待确认清单、踩坑）只证明当时做过什么、验证到什么程度，**不构成现行要求**。实现与文档不一致时应指出偏差，不能仅因代码已如此实现而视为规范已变更，也不能仅因历史文档如此写就视为现行要求。

- 实时源码及其注释：设计意图、契约边界、失败语义与踩坑根因写在最近的代码处。
- [使用文档/功能现状.md](使用文档/功能现状.md)：按提交快照记录当时**已具备 / 受限 / 未具备**的能力，供交付与整合评估使用；它是快照而非规范，功能变更时同步更新或删除失效条目，真源仍是实时源码。
- [AGENTS.md](../AGENTS.md)：项目边界、依赖方向、Side 与类加载约束、命令与验证分层、Git 与交付规则。
- [反馈层/踩坑记录.md](反馈层/踩坑记录.md)：跨模块、需要读代码之外的上下文才看得懂的已知坑与合同差异。
- [历史报告/README.md](历史报告/README.md)：归档件清单、逐份落地状态，以及「与实时源码的偏差」标注。

施工过程与一次性结论不进长期文档，需要跨轮恢复时写短任务笔记；独立文档只保留跨模块设计原则，以及有独立读者的使用、接入、兼容与发布说明。

## 内容适配器接入

原版是普通的 indexed 贡献者，通过现有 `ContributionRegistry`、bundle 和 `RuleSnapshot` 发布能力。一次世界观察先保存方块、metadata 与即时序列化的持久组件，再进入纯状态处理；蓝图核心不持有 Minecraft/Forge 对象。每个原版身份必须绑定唯一且完整的 `VanillaContentDefinition`，缺少定义或注册对象不匹配会使整次绑定失败，不发布空目录。注册名使用固定标识与可重混淆的直接字段引用；注册观察及可信服务在每代绑定中重建，不缓存未初始化结果。

模组适配器沿用同一套能力入口：捕获与解析、状态/组件变换、有限成员关系、材料数量与真实物品根 NBT、容器分类。安全校验、整体变换、模式有效目标依次完成，匹配、预算与安装消费相同目标。成对成员只表达本内容族的有限闭包，不递归引入支撑或邻接依赖。`TrustedComponentServices` 是所有消费者共用的可信组件服务；模式省略不得绕过原始 NBT 的安全检查。

有 indexed 候选时，其不支持结论不能回退到宿主 opaque 规则；原版保留身份及对象不会被非原版宿主贡献者再次认领。旧原版状态 schema 不升级猜测，明确要求重新捕获；状态不可表达、数据无法可靠恢复、可信解码/规则执行失败分别保留诊断和失败分类。扩展规则后应覆盖非空目录、合法 metadata、可逆空间变换、组件安全、模式有效目标及安装组成本，测试替身不得填入生产注册表。

接入入口：[原版贡献者](../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentContributor.java)、[内容定义](../src/main/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaContentDefinition.java)、[可信服务](../src/main/java/club/heiqi/qz_architect/integration/minecraft/TrustedComponentServices.java)、[覆盖守卫](../src/test/java/club/heiqi/qz_architect/integration/minecraft/vanilla/VanillaCoverageTest.java)。

## 构建与验证

- 完整构建（代码改动的交付门槛）：`gradlew.bat build`（Windows）/ `./gradlew build`（Unix），经仓库自带 wrapper 执行，不使用系统 Gradle。
- 单测入口：`gradlew.bat test`（JUnit 4，测试类位于 `src/test/java`）；代码改动以完整 `build` 作为交付门槛（见 [AGENTS.md](../AGENTS.md)「工作方式与验证」）。实机运行（`runClient`/`runServer`）与发布仍交用户或 CI。
- **本仓没有配置 git remote，也没有 Actions 运行史：`.github/workflows/` 下的工作流未在本仓实跑**——分支构建（`branch-ci.yml`）与发布（`release-tags.yml`）共用 `.github/actions/verify` 这一份验证定义（`setupCIWorkspace` → `test` → `check` → `build`，外加注入版本的源码与主 JAR 校验）；发布 workflow 保持手动触发，并以守卫步骤明确「发布渠道与仓库所有权未确认，本 run 不代表已发布」。**构建与 CI 结论一律以本机 `gradlew.bat build` 为准**，未执行的工作流不得写成通过。
- 运行依赖：Qz-UILib 经 `libs/qz_uilib-4.11.0-4-0.40+883888b20e-dirty-dev.jar` 本地文件以 `devOnlyNonPublishable` 消费（该件是 Qz-UILib commit `883888b20e` 的本机构建，4.11.0 tag 之后 40 个提交），不 shadow、不 relocate、不内嵌进产物；运行期由整合包提供。`@Mod` 依赖下界与本件同源，版本区间见[根 README](../README.md)。
- 实机运行（`runClient`/`runServer`）与发布动作交用户或 CI，agent 不自动执行。
