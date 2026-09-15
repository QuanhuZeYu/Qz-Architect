# Qz-Architect 文档导航

本文件是 Qz-Architect 文档的顶层索引与职责声明。

## 分区

| 分区 | 面向 | 入口 |
|------|------|------|
| 根 README | 使用者与整合者：定位、运行依赖、按键、构建与运行入口 | [../README.md](../README.md) |
| 使用文档 | 使用者与整合者：安装、依赖、操作与限制 | 尚无独立目录，内容暂由[根 README](../README.md)承担 |
| 开发者文档 | 后续维护者：架构、契约与兼容边界 | 尚无独立目录；现行架构与契约写在最近的代码注释与类 Javadoc 处，[历史报告](历史报告/README.md) 中的架构说明只是历史件 |
| 反馈层 | 排查同类故障 | 存量合集 [反馈层/踩坑记录.md](反馈层/踩坑记录.md)；新增的跨模块踩坑按 [AGENTS.md](../AGENTS.md) 口径落 `docs/反馈层/errors/` |
| 历史报告 | 已交付或已收口的设计稿与过程材料 | [历史报告/README.md](历史报告/README.md) |

## 文档职责分工

文档之间不建立「上位压过下位」的效力排序：**实际行为与构建状态以当前源码、配置与运行结果为准**；工程边界与协作方式以 [AGENTS.md](../AGENTS.md) 为准；历史记录（规划与设计稿、实施拆分、接入点对比、待确认清单、踩坑）只证明当时做过什么、验证到什么程度，**不构成现行要求**。实现与文档不一致时应指出偏差，不能仅因代码已如此实现而视为规范已变更，也不能仅因历史文档如此写就视为现行要求。

- 实时源码及其注释：设计意图、契约边界、失败语义与踩坑根因写在最近的代码处。
- [AGENTS.md](../AGENTS.md)：项目边界、依赖方向、Side 与类加载约束、命令与验证分层、Git 与交付规则。
- [反馈层/踩坑记录.md](反馈层/踩坑记录.md)：跨模块、需要读代码之外的上下文才看得懂的已知坑与合同差异。
- [历史报告/README.md](历史报告/README.md)：归档件清单、逐份落地状态，以及「与实时源码的偏差」标注。

施工过程与一次性结论不进长期文档，需要跨轮恢复时写短任务笔记；独立文档只保留跨模块设计原则，以及有独立读者的使用、接入、兼容与发布说明。

## 构建与验证

- 完整构建（代码改动的交付门槛）：`gradlew.bat build`（Windows）/ `./gradlew build`（Unix），经仓库自带 wrapper 执行，不使用系统 Gradle。
- 单测入口：`gradlew.bat test`（JUnit 4，测试类位于 `src/test/java`）；代码改动以完整 `build` 作为交付门槛（见 [AGENTS.md](../AGENTS.md)「工作方式与验证」）。实机运行（`runClient`/`runServer`）与发布仍交用户或 CI。
- **本仓没有配置 git remote，也没有 Actions 运行史：`.github/workflows/` 下的工作流未在本仓实跑**——分支构建（`branch-ci.yml`）与发布（`release-tags.yml`）共用 `.github/actions/verify` 这一份验证定义（`setupCIWorkspace` → `test` → `check` → `build`，外加注入版本的源码与主 JAR 校验）；发布 workflow 保持手动触发，并以守卫步骤明确「发布渠道与仓库所有权未确认，本 run 不代表已发布」。**构建与 CI 结论一律以本机 `gradlew.bat build` 为准**，未执行的工作流不得写成通过。
- 运行依赖：Qz-UILib 经 `libs/qz_uilib-4.10.0-dev.jar` 本地文件以 `devOnlyNonPublishable` 消费（该件是 Qz-UILib 4.10.0 正式 Release 资产），不 shadow、不 relocate、不内嵌进产物；运行期由整合包提供。`@Mod` 依赖下界与本件同源，版本区间见[根 README](../README.md)。
- 实机运行（`runClient`/`runServer`）与发布动作交用户或 CI，agent 不自动执行。
