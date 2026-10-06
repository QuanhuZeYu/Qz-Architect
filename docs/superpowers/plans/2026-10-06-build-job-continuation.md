# 正式建造与材料结算实施计划

> **面向 agent 执行者：** 使用 subagent-driven-development 或 executing-plans；复用已在该工作树的作者，按接口依赖推进，不重复派遣。

**目标：** 从已发布扫描段到真实世界恢复、精确预扣结算、完成记录、面板建造开关及正常停机恢复，跑通现有普通完整方块能力。

**架构：** 一实例一统一作业共享扫描与建造预算。适配器计划动作，核心结算及记录分项完成，平台主线程访问与写入世界并持有区块。业务完成页、容器和实例事实同宿主时点快照，由现有原子存档保存；不新增动作日志或跨存档事务。

**技术栈：** 现有 Minecraft 1.7.10 Forge/GTNH、Jabel、Qz-UILib 构建基线，不改版本与依赖。

**开发模式：** runtime-driven-development；不写测试源码、不假造 World。游戏由用户执行，未启动游戏时只报告真实生产 CPU 探针与 build 的范围。

**Spec：** docs/superpowers/specs/2026-10-02-rebuild-construction-design.md、2026-10-02-rebuild-construction-adapter-design.md、2026-10-02-rebuild-job-recovery-design.md、2026-10-02-rebuild-job-scheduling-design.md、2026-10-02-rebuild-client-ui-design.md。用户继续实现授权覆盖历史设计阶段说明。

## Global Constraints

核心不引用 World/NBT/Forge/UI；原版与第三方同正式能力入口。
UI沿 HTML 结构与 UILib scene/Signal/Computed/PaintCommand/通用控件。
不引入全量目标或材料账本 map；完成页属于权威业务完成记录，按 long 分页位集表达，只保存已完成扫描。
不开游戏、不 push/tag/release；本地提交及指定 Prism 备份部署沿已有授权。
所有命令加载 agent-environment.mjs；禁止 PowerShell，不设置 sandbox_permissions 或请求升级。

## Review Focus

扫描中段发布及最终账本头切换不可让查询把竞态判成损坏；只消费宿主公布的完整边界与本轮身份。
预扣后结果不明关闭扫描/建造，保已扣状态，清在途，不退款重放；不能把 false 返回直接判未写。
完成项不因世界后来变化重建，直到重新扫描；需求/扫描问题查询必须使用相同完成版本。
正常运行标记仅成功最终保存后标 clean，不能复用更早运行 clean 自动恢复。

### 任务 1：核心扫描—建造—结算闭环

**开发模式：** runtime-driven-development。
**文件：** core/construction/ConstructionCapability.java、BuildJob.java、RoundProgress.java；core/instance/InstanceFacts.java、InstanceDirectory.java；content/vanilla/VanillaConstruction.java；storage/construction/ScanLedger.java、MaterialSummaryReader.java、ScanResultReader.java。
**接口：** ConstructionCapability extends ScanJob.Capability，Action(target,identity,metadata,expected,force,materials)，Outcome(disposition,completed,used,returned,reason)，Source extends ScanJob.Source，prepare(Target)、execute(Action)、release()；仅平台 Source 提供真实世界访问。按后台解释后的独立段发布，统一作业按段执行再扫描。
- [x] 注册普通完整方块动作；创造零扣料及明确覆盖配置，复杂内容保持 unsupported。
- [x] 核心精确检查材料、预扣，按明确用量和返还结算；unknown停止，完成位集更新。
- [x] 扫描运行中发布部分需求与进度；方向/切片统一遍历，剩余冲突轮转，缺料等待关闭补料重开。
- [x] 用真实 ContentRecord/Body/ledger 与标准适配器、容器、完成页执行 CPU 探针；读取原始输出，不用模拟世界证明恢复。

### 任务 2：平台世界与持久恢复

**开发模式：** runtime-driven-development。
**文件：** platform/forge/construction/ForgeConstructionWorld.java、ForgeConstructionFactory.java；QzArchitect.java；ForgeInstanceService.java、InstanceFileStore.java、ForgeMaterialsService.java、ServerRuntime.java。
**接口：** 平台实现正式 ConstructionCapability.Source；实例保存不可变 facts/container/completion/config，同一原子文件 CRC；runUUID 与最终成功保存绑定 clean marker。
- [x] 主线程按固定变换取得现场；动作必需区块持有 Forge 占用，释放不再访问资源，启动不恢复旧占用。
- [x] 世界写入前再核 expected，写入后核真正后置条件并给明确/未知结果；异常由核心关闭。
- [x] 建造开启/收尾始终锁容器，取消先统一收尾再判空或掉落；不因扫描完成忽略在途建造。
- [x] 正常存档只保存完成轮业务记录，停机记住开关、完成结算，最终成功后 clean；异常恢复关闭，不追材料历史。
- [x] 真实磁盘恢复、损坏与运行标记探针；提供游戏小石头蓝图、部分材料/冲突清理/强制覆盖/重启/取消验证步骤，游戏行为本轮不运行。

### 任务 3：面板、协议与交付

**开发模式：** runtime-driven-development。
**文件：** InstanceWireCodec.java、InstanceNetwork.java、InstanceClient.java；ArchitectPanel.java、InstancePanelController.java；README.md、实机验证说明。
**接口：** 后端先落准确 build toggle/config API 与事实 DTO，再接 GUI，不猜字段/临时 stub。建造查询与动作沿现权限、请求身份和 scope/generation。
- [x] 概览独立显示扫描、建造、锁定与原因，提供开启/关闭确认；未完成扫描不假最终百分比。关闭窗口不撤接管。
- [x] 停扫描确认同时关建造并丢本轮进度；配置需双方停止收尾完毕，不 UI 连发绕服务端。
- [x] 保留结果未知只查询、显式结束等待不重发，实际进度及原因日志不逐格/tick输出。
- [ ] 当前源码完整 build/Checkstyle，集中评审，局部修复复验；本地提交，精确 HEAD build，备份部署唯一 Architect 包，核 SHA256，不开游戏。
