# Qz Architect 协作规范

回答、审查结论和交付说明优先使用中文；代码标识符、命令、路径、协议字段及行业术语保留原文。

## 项目边界

- 本仓库是独立的 Minecraft 1.7.10 Forge/GTNH Mod 工程，根目录为 `D:\Code\MC\Qz-Architect`。
- 依赖方向固定为 `Qz-Architect -> Qz-UILib`：通用 UI、scene、信号驱动、渲染管线与通用控件归 Qz-UILib；本仓承载蓝图捕获、QZBP 存储与解码、放置事务、Ghost 预览渲染、网络协议与接入胶水，不建立反向依赖。
- 基线：Minecraft 1.7.10、Forge 10.13.4.1614、MCP `stable_12`、GTNH `2.9.0-beta-3`——GTNH 基线的唯一真源是 `dependencies.gradle` 的 `elytraModpackVersion { setGtnhVersion(...) }` 单值声明，不在 `gradle.properties` 重复，也不用 `-Pelytra.manifest.version` 覆盖；开发 JDK 25，`enableModernJavaSyntax = jabel`，产物保持 Java 8 bytecode。
- Qz-UILib 开发坐标只通过 `libs/qz_uilib-<版本>-dev.jar`（Qz-UILib 正式 Release 资产）以本地文件消费，不 shadow、relocate 或打进包内；`@Mod` 的 `required-after:qz_uilib@[下界,5.0.0)` 必须与依赖件同源，改一侧必须同刀改另一侧。
- 版本真值：GTNH GitVersion（`gtnh.modules.gitVersion` 默认开启，本仓不写手工 `version`/`modVersion`）。无 tag 时 GitVersion 记 error 并把版本置为 `NO-GIT-TAG-SET`，因此 CI 显式注入 `VERSION=0.0.0-ci+<sha>`（`.github/actions/verify` 会校验注入值是否真的进了生成源码与主 jar 常量池）；发布真值是 git tag。
- 开始改动前先读本文件。实际行为与构建状态以当前源码、配置与验证结果为准；对外契约以源码注释与标记为现行规范的文档为准，实现与契约不一致时应指出偏差，而不是默认契约已变。

## 实验阶段声明（2026-09-16 用户口径；正式发布时覆盖本条）

当前项目处于**实验快速迭代阶段**：使用者只有实验人自己，没有第三方用户；正式发布时以发布口径覆盖本声明。

本声明有效期内：

- **不背兼容包袱**：破坏性变更、wire 协议重设计、资源与接口改名都可以直接做，不为「可能存在的旧用户」保留过渡层、弃用期或双轨实现；能简化就简化。
- 上一条**只放宽「兼容 / 迁移 / 弃用」类约束**；以下保留权力与安全边界不受影响：不得自动执行 push、tag、release、生产操作、密钥与认证；不得修改历史、删除分支或丢弃提交。
- **数据安全边界不因实验阶段放宽**：服务器信任边界、QZBP 解码限额、放置事务顺序、容器 NBT 门控照旧——实验阶段最容易改坏的是自己的存档，这些边界正是防这个的。

## 高影响安全边界

- **Side 与类加载**：`CommonProxy` 及 common/server 公共 API 不得导入 `net.minecraft.client`、`org.lwjgl`、GL 或 UILib 类型；客户端专属实现只能从 `ClientProxy` 或 client-only 边界（`@SideOnly(Side.CLIENT)`）进入；dedicated server 类加载路径不得触发客户端初始化。
- **Mixin 与注入关闭**：本仓保持 `usesMixins = false`；AT、Coremod、ASM 与渲染注入关闭，需要时另立任务并重新评估。
- **服务器信任边界**：网络入包与 QZBP 解码只经 `BlueprintDecodePolicy` 的限额与 `NbtDepthScanner` 的深度扫描放行；不得依赖原版 NBT 解析器的深度检查（原版异常会被包成 `ReportedException` 而丢失类型）。解码失败必须按类型分类拒绝，不得把异常吞成空蓝图。限额的现行真源是服务端 `config/qz_architect.yaml`（UILib 配置层，键声明见 `QzArchitectConfigSchema`，读取语义见 `ServerPlacementConfig`）；运维写入口是原版指令 `/qz_architect config`（权限等级 4），**不再有 JVM 系统属性覆盖**。
- **放置事务顺序**：世界写入只在服务端主线程推进，且只有一个在途放置事务；`setBlock(flags=0)` 仍会运行 `onBlockAdded`，因此先 APPLY 安装全部方块，再 FINALIZE 统一恢复精确 metadata 与 TileEntity NBT，之后才进入只读 VERIFY。
- **容器 NBT 门控**：生存/冒险模式的容器类方块在需求侧丢弃 TileEntity NBT、写入侧跳过 NBT 恢复，避免同一份"装着物品的箱子"蓝图被反复放置复制物品；创造模式维持 NBT 克隆。
- **绘制**：UI 一律走 Qz-UILib 自有抽象（scene 树与布局、`Signal` 状态驱动、PaintCommand 管线、通用控件），渲染提交走本仓自有 backend；严禁绕过自有抽象直连原版 GUI/渲染包装类（`Tessellator` 等，在 Angelica/lwjgl3ify 下行为不可控），或复制、移植原版实现。
- **需用户确认（先说明明确后果再动手）**：修改本文件、核心架构边界、网络协议 wire 版本与错误码语义、`@Mod` 依赖区间等公共兼容承诺、依赖坐标与 GTNH 基线、版本与发布策略。
- **不得自动执行，交 CI 或用户**：push、tag、release、生产操作、密钥与认证；`runClient*` / `runServer*` 实机运行（须用户明确要求）。
- **不得自动执行**：修改历史、删除分支、丢弃提交或改动，以及任何会让现有内容从最终工作目录消失的操作（先说明影响并取得用户确认；纯增量 merge 出现冲突或无法证明完整保留时停止询问）。
- **可自动执行**：任务文件的本地增量 commit；无冲突、保留双方完整历史与内容且不删除来源分支的本地纯增量 merge。

## 设计取向（继承工作站 `用户偏好-工程取向.md`，冲突时以该文件为准）

- **冲突裁决顺序**：框架正确（拒绝缝补，临时实现必须写明删除条件与时机） > 动态化 > 运行效率 > 内存占用。
- **动态化**：不假定静态量（分辨率/缩放/字号/主题/语言/服务端配置/资源包）；静态快照必须有失效通道，静态量应有变更信号而不是每帧重算。
- **缓存纪律**：新增缓存必须答得出「让哪一层跳过什么重算」，并且有界、可失效、可释放。
- **测试从简（懒汉标准）**：默认不写。先判断这条测试是否提供别处拿不到的证据——能否替代一次实机验证、能否防住一次真实回归；两者都不满足就不写。字面快照式断言必须删除；生产代码不为测试让路，不加接缝、依赖注入、Mock 或测试专用分支。
- **优先复用 Qz-UILib 能力（最高优先级）**：实现任何 UI、输入、渲染或通用控件需求前，必须先评估 UILib 的 scene 树与布局、`Signal`/`Computed` 状态驱动、PaintCommand、`Scene*` 通用控件、字体度量与动画。仅当 UILib 确实缺失某能力且无法低成本扩展时，才允许在本仓做最小补充，并写明缺失理由与取舍。「与原版对齐/还原」只作行为规格参照，实现必须落在自有抽象内。

## 工作方式与验证

- 文件读取、搜索和编辑优先使用专用工具；其他终端命令先写成 Python 脚本文件，统一放在工作站根 `temp\` 目录，在本仓工作目录下以 `python D:\Code\MC\Qz工作站\temp\<脚本> <args...>` 执行。禁止命令行内联长命令、复杂管道、多层引号或内嵌脚本，禁止命令字符串拼接与 `shell=True`。
- 代码改动通过完整 build 后才作为可交付增量自动提交（本地 commit）；失败时继续定位、修复并重跑。纯文档改动可跳过 build；未执行的测试、制品或运行态不得写成通过。
- 交付前检查相关 diff、status 与近期提交风格，只暂存任务文件并自动创建本地 commit；push、tag 与 release 仍须用户明确要求。
- 提交信息与交付说明遵循工作站 `AGENTS.md` 口径：修复、回归与功能提交引用对应 issue 编号，本仓尚无远端与 issue 体系，编号可用时即生效。

## 文档与踩坑

- **文档保留判据（三仓统一）**：设计意图、契约边界与失败语义写在最近的代码注释处；施工过程与一次性结论不进长期文档，需要跨轮恢复的写短任务笔记；独立文档只保留跨模块设计原则，以及有独立读者的使用、接入、兼容与发布说明。
- 重要踩坑优先写在缺陷所在的源码或测试注释里（与代码同处、随改随读）；仅当结论跨模块、需要读代码之外的上下文才看得懂时，才落 `docs/反馈层/errors/`。存量记录不批量搬，下次碰到该处代码时顺手搬。
- 文档分区与入口见 `docs/README.md`。
